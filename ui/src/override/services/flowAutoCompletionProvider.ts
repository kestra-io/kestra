import {ComputedRef} from "vue"
import type {Range} from "yaml"
import type {JSONSchema} from "../../components/plugins/schema/utils/schemaUtils"
import type {YamlElement} from "@kestra-io/topology/flow-yaml-utils"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
import {QUOTE, YamlAutoCompletion, functionToSnippet, type RootCompletionContext} from "../../services/autoCompletionProvider"
import RegexProvider from "../../utils/regex"
import {isPlainObject, State} from "@kestra-io/design-system"
import {usePluginsStore} from "../../stores/plugins"
import {useFlowStore} from "../../stores/flow"
import {useMcpStore} from "../../stores/mcp"
import {useDashboardStore} from "../../stores/dashboard"
import {isExportableChart} from "../../components/dashboard/composables/useDashboards"
import {useNamespacesStore} from "override/stores/namespaces"

function distinct<T>(val: T[] | undefined): T[] {
    return Array.from(new Set(val ?? []))
}

interface FlowLabel {
    key?: unknown;
    value?: unknown;
}

interface ParsedFlow {
    id?: string;
    namespace?: string;
    inputs?: {id?: string; type?: string; inputs?: {id?: string}[]}[];
    variables?: Record<string, unknown>;
    labels?: Record<string, unknown> | (FlowLabel | null)[];
    triggers?: {type: string}[];
}

function labelKeys(labels: ParsedFlow["labels"]): string[] {
    if (Array.isArray(labels)) {
        return labels.flatMap(label => typeof label?.key === "string" ? [label.key] : [])
    }
    if (isPlainObject(labels)) {
        return Object.keys(labels)
    }
    return []
}

// Pebble functions only valid inside a flow-root input's `values`/`expression` (rendered on the
// webserver). Suggested only in that context; the backend rejects them anywhere else.
const INPUT_ONLY_FUNCTIONS = ["subflow"]

// Root keys holding tasks, in execution order; `triggers` types are registered plugins too, so they are filtered by key.
const TASK_ROOT_KEYS = ["tasks", "errors", "finally", "afterExecution"]

interface FlowTask {
    id: string;
    type: string;
    section: number;
    range: Range;
}

// Pebble renders with strict variables, so an output that is not there yet fails the task.
function runsBefore(candidate: FlowTask, current: FlowTask): boolean {
    if (candidate.section !== current.section) {
        return candidate.section < current.section
    }
    return candidate.range[2] <= current.range[0]
}

/**
 * Only the namespaces-store members the completion reads. Typing the dependency this way keeps the
 * Enterprise store, which is a superset by content, assignable: the full Pinia `Store` types are
 * mutually incompatible through `$onAction` alone, even when every member lines up.
 */
export type NamespacesStoreLike = Pick<
    ReturnType<typeof useNamespacesStore>,
    "autocomplete" | "loadAutocomplete" | "usableSecrets" | "kvsList" | "loadInheritedSecrets" | "listSecrets"
>

export class FlowAutoCompletion extends YamlAutoCompletion {
    flowsInputsCache: Record<string, string[]> = {}
    pluginsStore: ReturnType<typeof usePluginsStore>
    flowStore: ReturnType<typeof useFlowStore>
    namespacesStore: NamespacesStoreLike
    mcpStore: ReturnType<typeof useMcpStore>
    dashboardStore: ReturnType<typeof useDashboardStore>
    private mcpServerIdsCache: string[] | undefined
    private readonly completionSource: ComputedRef<string | undefined> | undefined

    constructor(
        flowStore: ReturnType<typeof useFlowStore>,
        pluginsStore: ReturnType<typeof usePluginsStore>,
        namespacesStore: NamespacesStoreLike,
        mcpStore: ReturnType<typeof useMcpStore>,
        dashboardStore: ReturnType<typeof useDashboardStore>,
        completionSource?: ComputedRef<string | undefined>,
    ) {
        super()
        this.flowStore = flowStore
        this.pluginsStore = pluginsStore
        this.namespacesStore = namespacesStore
        this.mcpStore = mcpStore
        this.dashboardStore = dashboardStore
        this.completionSource = completionSource
    }

    async rootFieldAutoCompletion(context?: RootCompletionContext): Promise<string[]> {
        const variables = [
            "outputs",
            "inputs",
            "vars",
            "flow",
            "execution",
            "trigger",
            "task",
            "taskrun",
            "labels",
            "envs",
            "globals",
            "parent",
            "parents",
            "item",
            "error",
            "kestra",
        ]

        const functions = await this.functionsWithDefaults()
        // subflow() blocks until the subflow terminates, so the backend only allows it at flow-input
        // render time; only suggest it inside a flow-root input's `values`/`expression`.
        const allowInputOnly = this.isInputValuesContext(context)
        const functionSnippets = functions
            .filter(fn => allowInputOnly || !INPUT_ONLY_FUNCTIONS.includes(fn.name))
            .map(fn => functionToSnippet(fn))

        return [...variables, ...functionSnippets]
    }

    private isInputValuesContext(context?: RootCompletionContext): boolean {
        if (context === undefined) {
            return false
        }

        try {
            const localized = YAML_UTILS.localizeElementAtIndex(context.source, context.offset)
            if (localized === undefined || (localized.key !== "values" && localized.key !== "expression")) {
                return false
            }

            const parents = localized.parents ?? []
            const root = parents[0] as {inputs?: {id?: string}[]} | undefined
            const inputDefinition = parents[parents.length - 1] as {id?: string} | undefined
            const rootInputs = root?.inputs
            if (!Array.isArray(rootInputs)) {
                return false
            }

            // confirm the enclosing map is one of the flow-root input definitions (excludes task
            // properties named `values` and trigger `inputs`, which are key/value, not definitions)
            return rootInputs.some((input: {id?: string}) => input?.id != null && input.id === inputDefinition?.id)
        } catch {
            return false
        }
    }

    // Matching on the plugin registry keeps input definitions such as `Pause.onResume` out.
    private tasks(source: string): FlowTask[] {
        const pluginTypes = new Set(this.pluginsStore.allTypes)
        return YAML_UTILS.extractTypedBlocks(source)
            .flatMap(({path, type, value: {id}, range}) => {
                const section = TASK_ROOT_KEYS.indexOf(path.split(".")[0])
                return section !== -1 && typeof id === "string" && pluginTypes.has(type) ? [{id, type, section, range}] : []
            })
    }

    private cursorProbeIndexes(source: string, cursorIndex: number): number[] {
        const safeCursorIndex = Math.max(0, Math.min(cursorIndex - 1, source.length - 1))
        const probeIndexes = [safeCursorIndex]
        let previousNonWhitespace = safeCursorIndex
        while (previousNonWhitespace > 0 && /\s/.test(source.charAt(previousNonWhitespace))) {
            previousNonWhitespace--
        }
        if (previousNonWhitespace !== safeCursorIndex) {
            probeIndexes.push(previousNonWhitespace)
        }

        return probeIndexes
    }

    private taskIdFromCandidates(candidates: (Record<string, unknown> | undefined)[]): string | undefined {
        for (let i = candidates.length - 1; i >= 0; i--) {
            const candidate = candidates[i]
            if (
                candidate && typeof candidate === "object"
                && typeof candidate.id === "string"
                && typeof candidate.type === "string"
            ) {
                return candidate.id
            }
        }

        return undefined
    }

    private currentTaskIdAtCursor(source: string, cursorIndex?: number): string | undefined {
        if (cursorIndex === undefined || source.length === 0) {
            return undefined
        }

        const probeIndexes = this.cursorProbeIndexes(source, cursorIndex)

        try {
            for (const probeIndex of probeIndexes) {
                const localized = YAML_UTILS.localizeElementAtIndex(source, probeIndex)
                // `value` is whatever the YAML node held, so only a map can carry a task id.
                const value = localized?.value
                const candidates = [...(localized?.parents ?? []), isPlainObject(value) ? value : undefined]

                const taskId = this.taskIdFromCandidates(candidates)
                if (taskId) {
                    return taskId
                }
            }
        } catch {
            return undefined
        }

        return undefined
    }

    private async outputsFor(taskId: string, source: string): Promise<string[]> {
        const taskType = this.tasks(this.completionSource?.value ?? source).find(task => task.id === taskId)?.type

        if (!taskType) {
            return []
        }

        // the flow may reference a catalog type that isn't installed yet — its doc 404s
        const pluginDoc = await this.pluginsStore.load({cls: taskType, commit: false})
            .catch(() => undefined)

        return Object.keys(pluginDoc?.schema?.outputs?.properties ?? {})
    }

    private async triggerVars(flowAsJs?: {triggers?: {type: string}[]}): Promise<string[]> {
        if (flowAsJs === undefined) {
            return Promise.resolve([])
        }

        const fetchTriggerVarsByType = await Promise.all(
            distinct(flowAsJs?.triggers?.map(trigger => trigger.type))
                .map(async triggerType => {
                    const triggerDoc: {schema: JSONSchema} | undefined = await this.pluginsStore.load({
                        cls: triggerType,
                        commit: false,
                    }).catch(() => undefined)
                    return Object.keys(triggerDoc?.schema?.outputs?.properties ?? {})
                }),
        )
        return distinct(fetchTriggerVarsByType.flat())
    }

    async nestedFieldAutoCompletion(source: string, parsed: ParsedFlow | undefined, parentField: string, cursorIndex?: number): Promise<string[]> {
        switch (parentField) {
            case "inputs":
                return Promise.resolve(parsed?.inputs?.map(input => input.id).filter((id): id is string => id !== undefined) ?? [])
            case "outputs": {
                const tasks = this.tasks(this.completionSource?.value ?? source)
                const currentTaskId = this.currentTaskIdAtCursor(source, cursorIndex)
                const currentTask = tasks.find(task => task.id === currentTaskId)
                const reachable = currentTask === undefined ? tasks : tasks.filter(task => runsBefore(task, currentTask))
                return distinct(reachable.map(task => task.id)).filter(taskId => taskId !== currentTaskId)
            }
            case "labels":
                return Promise.resolve(distinct(labelKeys(parsed?.labels)))
            case "flow":
                return Promise.resolve(["id", "namespace", "revision", "tenantId"])
            case "execution":
                return Promise.resolve(["id", "startDate", "state", "originalId", "outputs"])
            case "vars":
                return Promise.resolve(Object.keys(parsed?.variables ?? {}))
            case "trigger":
                return await this.triggerVars(parsed)
            case "task":
                return Promise.resolve(["id", "type"])
            case "taskrun":
                return Promise.resolve(["id", "startDate", "attemptsCount", "parentId", "value", "iteration"])
            case "parent":
                return Promise.resolve(["task", "taskrun"])
            case "parent.task":
                return Promise.resolve(["id"])
            case "parent.taskrun":
                return Promise.resolve(["value"])
            case "item":
                return Promise.resolve(["value", "key", "index", "parent", "parents"])
            case "item.parent":
                return Promise.resolve(["value", "key", "index"])
            case "error":
                return Promise.resolve(["taskId", "message", "stackTrace"])
            case "kestra":
                return Promise.resolve(["environment", "url"])
            default: {
                const match = parentField.match(/^outputs\.([^.]+)$/)
                if (match) {
                    return await this.outputsFor(match[1], source)
                }

                // progressive autocomplete into a FORM group: `inputs.environment.` -> region, data_center
                const formMatch = parentField.match(/^inputs\.([^.]+)$/)
                if (formMatch) {
                    const form = parsed?.inputs?.find(
                        input => input.id === formMatch[1] && input.type === "FORM",
                    )
                    return Promise.resolve(form?.inputs?.map(child => child.id).filter((id): id is string => id !== undefined) ?? [])
                }

                return Promise.resolve([])
            }
        }
    }

    private async subflowInputsAutoCompletion(namespace: string, flowId: string, revision: string | undefined, alreadyFilledInputs: string[]): Promise<string[]> {
        const subflowUid = namespace + "." + flowId + (revision === undefined ? "" : `:${revision}`) 
        if (this.flowsInputsCache?.[subflowUid] === undefined) {
            try {
                const {inputs} = (await this.flowStore.loadFlow(
                    {
                        namespace,
                        id: flowId,
                        revision,
                        source: false,
                        store: false,
                        deleted: true,
                    },
                ))
                this.flowsInputsCache[subflowUid] = inputs?.map((input: {id:string}) => `${input.id}`) ?? []
            } catch {
                return []
            }
        }

        return this.flowsInputsCache[subflowUid].filter(input => !alreadyFilledInputs.includes(input))
            .map(input => `${input}:`)
    }

    async valueAutoCompletion(_: string, parsed: ParsedFlow | undefined, yamlElement: YamlElement | undefined): Promise<string[]> {
        if (yamlElement === undefined) {
            return Promise.resolve([])
        }

        const parentTask = yamlElement.parents?.[yamlElement.parents.length - 1]

        switch(yamlElement.key) {
            case "namespace": {
                const availableNamespaces = this.namespacesStore.autocomplete
                return availableNamespaces === undefined
                    ? await this.namespacesStore.loadAutocomplete()
                    : Promise.resolve(availableNamespaces)
            }
            case "flowId": {
                if (typeof parentTask?.namespace === "string") {
                    let flowIds: string[] = (await this.flowStore.flowsByNamespace(parentTask.namespace))
                        .map((flow: {id: string}) => flow.id)
                    if (parsed?.id !== undefined && parsed?.namespace === parentTask.namespace) {
                        flowIds = flowIds.filter(flowId => flowId !== parsed?.id)
                    }
                    return Promise.resolve(flowIds)
                }

                break
            }
            case "inputs": {
                if (typeof parentTask?.namespace === "string" && typeof parentTask.flowId === "string") {
                    const revision = parentTask.revision == null ? undefined : String(parentTask.revision)
                    return await this.subflowInputsAutoCompletion(parentTask.namespace, parentTask.flowId, revision, Object.keys(yamlElement.value ?? {}))
                }
                break
            }
            case "mcpServer": {
                if (this.mcpServerIdsCache === undefined) {
                    try {
                        const {results} = await this.mcpStore.list()
                        this.mcpServerIdsCache = results.map(s => s.id)
                    } catch {
                        return []
                    }
                }
                return this.mcpServerIdsCache
            }
            case "dashboardId": {
                // "_default" is a backend/task-only sentinel, never a real saved dashboard: excluded here.
                const dashboards = await this.dashboardStore.searchIds()
                return dashboards.map(dashboard => dashboard.id)
            }
            case "chartId": {
                // stays live even when dashboardId is empty: falls back to the "_default" sentinel dashboard.
                const dashboardId = typeof parentTask?.dashboardId === "string" ? parentTask.dashboardId : "_default"
                const charts = await this.dashboardStore.chartsById(dashboardId)
                return charts.filter(chart => isExportableChart(chart.type)).map(chart => chart.id)
            }
        }

        return Promise.resolve([])
    }

    private extractArgValue(arg: string | undefined) {
        if (arg === undefined) {
            return undefined
        }

        const captureValue = new RegExp("^" + RegexProvider.captureStringValue + "$").exec(arg)
        if (!captureValue) {
            return undefined
        }

        return captureValue?.[1]
    }

    async functionAutoCompletion(parsed: ParsedFlow | undefined, functionName: string, args: Record<string, string>): Promise<string[]> {
        let namespaceArg = args.namespace
        if (namespaceArg === undefined || namespaceArg === "flow.namespace") {
           namespaceArg = parsed?.namespace === undefined ? "" : QUOTE + parsed.namespace + QUOTE
        }
        switch (functionName) {
            case "secret": {
                const namespace = this.extractArgValue(namespaceArg)
                if (namespace === undefined) {
                    return Promise.resolve([])
                }
                return Array.from(new Set<string>((await this.namespacesStore.usableSecrets(namespace)).map((secret: string) => QUOTE + secret + QUOTE)))
            }
            case "kv": {
                const namespace = this.extractArgValue(namespaceArg)
                if (namespace === undefined) {
                    return Promise.resolve([])
                }
                return (await this.namespacesStore.kvsList({id: namespace})).map((kv: {key?: string}) => QUOTE + kv.key + QUOTE)
            }
            case "tasksWithState": {
                return State.arrayAllStates().map(({name}) => QUOTE + name + QUOTE)
            }
            case "subflow": {
                // subflow(namespace='...', id='...'): the arg under the cursor is the last one parsed
                const argNames = Object.keys(args)
                const currentArg = argNames[argNames.length - 1]
                if (currentArg === "namespace") {
                    const availableNamespaces = this.namespacesStore.autocomplete
                        ?? await this.namespacesStore.loadAutocomplete()
                    return availableNamespaces.map((namespace: string) => QUOTE + namespace + QUOTE)
                }
                if (currentArg === "id") {
                    const namespace = this.extractArgValue(namespaceArg)
                    if (namespace === undefined) {
                        return Promise.resolve([])
                    }
                    let flowIds: string[] = (await this.flowStore.flowsByNamespace(namespace))
                        .map((flow: {id: string}) => flow.id)
                    // avoid suggesting the flow itself: subflow() on its own id recurses (depth-capped)
                    if (parsed?.id !== undefined && parsed?.namespace === namespace) {
                        flowIds = flowIds.filter(flowId => flowId !== parsed?.id)
                    }
                    return flowIds.map(flowId => QUOTE + flowId + QUOTE)
                }
                break
            }
        }
        return Promise.resolve([])
    }
}
