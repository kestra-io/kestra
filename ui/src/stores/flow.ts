import {computed, h, ref, watch} from "vue"
import {escapeHtml, KsMarkdown, KsMessageBox} from "@kestra-io/design-system"
import {routeQueryToQueryFilters} from "../utils/queryFilters"
import resource from "../models/resource"
import action from "../models/action"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
import {useExecutionsStore} from "./executions"
import {useCoreStore} from "./core"
import {useUnsavedChangesStore} from "./unsavedChanges"
import {defineStore} from "pinia"
import type {FlowGraph} from "@kestra-io/topology/vue-flow-utils"
import {handled, handledIf} from "../utils/kestraHttp"
import {makeToast} from "../utils/toast"
import {InputType} from "../utils/inputs"
import {globalI18n} from "../translations/i18n"
import {transformResponse} from "../components/dependencies/utils/transform"
import {useAuthStore} from "override/stores/auth"
import {useRoute, type Router} from "vue-router"
import type {
    AbstractTrigger,
    Flow as SdkFlow,
    FlowWithSource,
    PagedResultsFlow,
    SourceSearchResult,
    SourceSearchScope,
    Task as SdkTask,
} from "@kestra-io/kestra-sdk"
import {asProblem, isProblemType, ProblemTypes, type ExecutionControllerLastExecutionResponse} from "@kestra-io/kestra-sdk"
import * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import * as MetricsAPI from "@kestra-io/kestra-sdk/metrics"
import {defaultNamespace} from "../composables/useNamespaces"
import {toFlowGraph} from "../utils/flowGraph"
import {useApiStore} from "./api"
import {flowTaskStats, isExampleFlow, primaryTriggerType} from "../utils/analytics/activation"
import type {KestraHttpError} from "../utils/kestraHttp"
import {validationErrorLines, type ValidationError} from "../utils/validationErrors"
import {confirmOutdatedSave} from "../utils/confirmOutdatedSave"
import {latestRequest} from "../utils/latestRequest"

const textYamlHeader = {
    headers: {
        "Content-Type": "application/x-yaml",
    },
}

export type Trigger = AbstractTrigger & {
    backfill?: {
        start?: string;
    };
    key?: string;
}

export type Task = SdkTask & {
    tasks?: Task[]
}

export interface Input {
    id: string;
    type: InputType;
    required?: boolean;
    defaults?: unknown;
}

export interface FlowValidations {
    outdated?: boolean;
    infos?: string[];
    warnings?: string[];
    deprecationPaths?: string[];
    errors?: ValidationError[];
}

export type Flow = Omit<FlowWithSource, "disabled" | "draft" | "deleted" | "tasks"> & {
    source: string;
    disabled?: boolean;
    draft?: boolean;
    deleted?: boolean;
    triggers?: Trigger[];
    inputs?: Input[];
    errors?: Task[];
    tasks?: Task[];
}

/** A flow as parsed from YAML the user is editing, so any key may be missing or extra. */
export type ParsedFlow = Partial<Flow> & Record<string, unknown>

/**
 * A route query only whose `filters[...]` keys reach the backend as filters, plus the paging and
 * commit options `findFlows` reads off the same bag.
 */
type FlowSearchOptions = Record<string, unknown> & {
    page?: number;
    size?: number;
    sort?: string;
    /** `false` returns the page without replacing the store's `flows`/`total`. */
    commit?: boolean;
    onlyTotal?: boolean;
    includeLatestExecutions?: boolean;
}

/**
 * The source-code search query, with `sort` as the single key the store wraps into an array.
 * Spelled out rather than derived from `typeof FlowsAPI.searchFlowsBySourceCode`: deriving it puts
 * this module's own `@kestra-io/kestra-sdk/flows` instance into the store's exported types, and EE
 * — which imports this store and has its own SDK build — then resolves its SDK to OSS's copy and
 * loses every EE-only endpoint.
 */
type SourceSearchOptions = {
    page?: number;
    size?: number;
    sort?: string;
    q?: string | null;
    namespace?: string | null;
    caseSensitive?: boolean;
    wholeWord?: boolean;
    regex?: boolean;
    scope?: SourceSearchScope;
    tenant?: string;
}

/**
 * A flow revision as `listFlowRevisions` returns it: same shape as any flow, except that `revision`
 * is always filled - it is what the list is keyed on - where `FlowWithSource` leaves it optional.
 */
export type FlowRevision = FlowWithSource & {revision: number}

export interface FlowPreviewBanner {
    message: string
    actionLabel: string
    onAction: () => void
}

/** `subflows` lists the subflow paths whose own graph is expanded inline. */
type GraphSubflows = {params?: {subflows?: string | string[]}}

export type FlowSaveOutcome =
    | "saved"
    | "redirect_to_update"
    | "blocked"
    | "no_op";

export function isSuccessfulFlowSaveOutcome(
    outcome: FlowSaveOutcome | null | undefined,
): outcome is "saved" | "redirect_to_update" {
    return outcome === "saved" || outcome === "redirect_to_update"
}

export const useFlowStore = defineStore("flow", () => {
    /** A search result row: unlike the open `flow`, it carries no `source`. */
    const flows = ref<SdkFlow[]>()
    const flowsLatestExecutions = ref<ExecutionControllerLastExecutionResponse[]>([])
    const flow = ref<Flow>()
    const search = ref<SourceSearchResult[]>()
    const total = ref<number>(0)
    const flowGraph = ref<FlowGraph>()
    const invalidGraph = ref<boolean>(false)
    const revisions = ref<FlowRevision[]>()
    const revisionsCount = ref<number>()
    const dependenciesCount = ref<number>()
    const filesSaveAll = ref<(() => Promise<void>) | null>(null)
    const hasDirtyEditorFiles = ref<boolean>(false)
    const flowValidation = ref<FlowValidations>()
    const taskErrors = ref<ValidationError[]>()
    const metrics = ref<string[]>()
    const tasksWithMetrics = ref<string[]>()
    const executeFlow = ref<boolean | "publish">(false)
    const isCreating = ref<boolean>(false)
    const readonlyToastShown = ref(false)
    const flowYaml = ref<string>("")
    const flowYamlOrigin = ref<string>("")
    const previewSource = ref<string | undefined>(undefined)
    /** Registered by `CopilotChat.vue` (mirrors `filesSaveAll`'s pattern) so `FlowFileEditorTab.vue`'s
     *  read-only-preview banner can decline the active `previewSource` without depending on the AI
     *  dock's internal state directly. */
    const declinePreview = ref<(() => void) | null>(null)
    /** Set with `previewSource` by a preview that is not a Copilot draft; unset, the banner falls back to Copilot's. */
    const previewBanner = ref<FlowPreviewBanner>()
    /** Registered by `FlowFileEditorTab.vue` (mirrors `filesSaveAll`'s pattern) so the toolbar's
     *  error status can step through the violations the editor underlines without reaching into Monaco. */
    const errorNavigation = ref<{count: number; revealNext: () => void} | null>(null)
    const expandedSubflows = ref<string[]>([])
    const creationId = ref<string>()

    const coreStore = useCoreStore()
    const unsavedChangesStore = useUnsavedChangesStore()
    const ksEditorWarnings = ref<string[]>([])

    const t = (key: string, values?: Record<string, unknown>) => {
        if (!globalI18n.value) {
            return key
        }
        return (values ? globalI18n.value?.t(key, values) : globalI18n.value?.t(key)) ?? key
    }

    const haveChange = computed(() => flowYamlOrigin.value !== flowYaml.value)

    const saveAttempted = ref(false)
    watch(flowYamlOrigin, () => {
        if (!haveChange.value) saveAttempted.value = false
    })

    watch(() => haveChange.value || hasDirtyEditorFiles.value, (newValue) => {
        unsavedChangesStore.unsavedChange = newValue
    })

    // Publishing a draft is a save even when the source is unchanged; a draft of an unchanged flow keeps nothing.
    function hasPendingSave(source: string, draft: boolean) {
        return isCreating.value || source !== flowYamlOrigin.value || (!draft && (flow.value?.draft ?? false))
    }

    async function saveAll(draft?: boolean): Promise<FlowSaveOutcome> {
        saveAttempted.value = true
        const source = flowYaml.value
        const isDraft = draft ?? flow.value?.draft ?? false

        if (!pendingSave && !hasPendingSave(source, isDraft)) {
            return "no_op"
        }

        if (!flow.value) return "blocked"
        return queueSave(draft)
    }

    async function confirmFlowOutdatedSave(generation: number): Promise<boolean> {
        if (flow.value) {
            const deleted = await loadFlow({namespace: flow.value.namespace, id: flow.value.id, store: false})
                .then(() => false, (error: unknown) => {
                    if (handledIf(error, [404])) return true
                    throw error
                })
            if (generation !== saveGeneration) return false
            if (deleted) {
                return true
            }
        }
        const key = "outdated revision save confirmation.update"
        return confirmOutdatedSave(t, `${t(`${key}.description`)} ${t(`${key}.details`)}`)
    }

    async function saveAsDraft(): Promise<FlowSaveOutcome> {
        return saveAll(true)
    }

    const route = useRoute()
    watch(() => route?.path, () => executeFlow.value = false)

    const getNamespace = () => {
        return route?.query?.namespace || defaultNamespace()
    }

    async function save(draft: boolean = false): Promise<FlowSaveOutcome> {
        saveAttempted.value = true
        return flowYaml.value ? queueSave(draft) : "no_op"
    }

    async function publishDraft(target?: Flow): Promise<FlowSaveOutcome> {
        if (target) {
            const data = await loadFlow({namespace: target.namespace, id: target.id, store: false})
            if (!data?.source) return "blocked"
            notifySaved(await saveFlow({flow: data.source, draft: false}), false)
            return "saved"
        }
        if (!flowYaml.value && flow.value?.source) {
            flowYaml.value = flow.value.source
        }
        return save(false)
    }

    function correctFlowMetadata(metadataGuarded?: boolean) {
        const current = flow.value
        const parsed = flowParsed.value
        if (isCreating.value || !current || !parsed ||
            (parsed.id === current.id && parsed.namespace === current.namespace)) return

        if (!metadataGuarded && !readonlyToastShown.value) {
            readonlyToastShown.value = true
            coreStore.message = {
                variant: "warning",
                title: t("readonly property"),
                content: t("namespace and id readonly"),
            }
        }
        try {
            flowYaml.value = YAML_UTILS.replaceIdAndNamespace(flowYaml.value, current.id, current.namespace)
        } catch {
        }
    }

    async function validateSource(source: string) {
        if (!source.trim()) {
            if (flowYaml.value === source) flowValidation.value = {errors: [{detail: t("flow must not be empty")}]}
            return
        }
        const yaml = isCreating.value ? source : `revision: ${nextRevision.value}\n${source}`
        return validateFlow({flow: yaml}, source)
    }

    async function onEdit({source, topologyVisible, metadataGuarded}: {
        source: string,
        editorViewType?: string,
        topologyVisible?: boolean,
        /**
         * Set by an editor that already prevents id/namespace from being edited.
         * There the warning would explain a change the user was never able to
         * make; every other caller still needs it.
         */
        metadataGuarded?: boolean
    }): Promise<FlowValidations | undefined> {
        const flowBeforeEdit = flow.value

        if (source !== flowYaml.value) return
        correctFlowMetadata(metadataGuarded)
        return validateSource(flowYaml.value)
            .then(value => {
                if (
                    value && topologyVisible &&
                    flowHaveTasks.value &&
                    flowBeforeEdit && (!flowBeforeEdit.errors || flowBeforeEdit.errors.every(e => typeof e.id === "string"))
                ) {
                    if (!value.errors?.length) fetchGraph()
                }

                return value
            })
    }

    const toast = makeToast(t)

    function notifySaved(saved: Flow, draft: boolean) {
        if (draft) {
            toast.success(
                t("saved as draft done", {name: saved.id}),
                t("saved as draft"),
            )
        } else {
            toast.success(
                t("flow_publish.done", {name: saved.id, revision: saved.revision}),
                t("flow_publish.done_title"),
            )
        }
    }

    type SaveRequest = {
        source: string
        draft?: boolean
        writingDraft?: boolean
        result: Promise<FlowSaveOutcome>
    }
    let pendingSave: SaveRequest | undefined
    let saveQueueTail: Promise<unknown> = Promise.resolve()
    let saveGeneration = 0

    function resetPendingSave() {
        saveGeneration++
        pendingSave = undefined
    }

    watch(flow, (next, prev) => {
        if (!prev) return
        if (!next || (!isCreating.value && (next.id !== prev.id || next.namespace !== prev.namespace))) {
            resetPendingSave()
        }
    }, {flush: "sync"})

    watch(isCreating, (creating, wasCreating) => {
        if (creating && !wasCreating) {
            resetPendingSave()
        }
    }, {flush: "sync"})

    function canJoinPendingSave(pending: SaveRequest, source: string, draft?: boolean): boolean {
        return pending.source === source && (
            pending.writingDraft === undefined ||
            draft === undefined ||
            pending.writingDraft === draft ||
            pending.draft === false
        )
    }

    function queueSave(draft?: boolean): Promise<FlowSaveOutcome> {
        correctFlowMetadata()
        const source = flowYaml.value
        if (pendingSave && canJoinPendingSave(pendingSave, source, draft)) {
            if (pendingSave.draft !== false) pendingSave.draft = draft ?? pendingSave.draft
            return pendingSave.result
        }

        const generation = saveGeneration
        const request: SaveRequest = {
            source,
            draft,
            result: saveQueueTail.then(run),
        }
        saveQueueTail = request.result.catch(() => undefined)
        pendingSave = request
        return request.result

        async function run(): Promise<FlowSaveOutcome> {
            let outcome: FlowSaveOutcome
            let hasQueuedSave = false
            try {
                if (generation !== saveGeneration) return "no_op"

                const currentDraft = flow.value?.draft ?? false
                if (!hasPendingSave(source, request.draft ?? currentDraft)) {
                    return "no_op"
                }

                const validation = await validateSource(source)
                if (generation !== saveGeneration) return "no_op"
                if (validation?.outdated && !isCreating.value) {
                    const confirmed = await confirmFlowOutdatedSave(generation)
                    if (generation !== saveGeneration || !confirmed) return "no_op"
                }

                request.writingDraft = request.draft ?? currentDraft
                outcome = await performSave(source, request.writingDraft, generation, validation)
                hasQueuedSave = pendingSave !== request
            } finally {
                if (pendingSave === request) pendingSave = undefined
            }

            if (outcome === "saved" && !hasQueuedSave && generation === saveGeneration) {
                await validateSource(flowYaml.value).catch(() => undefined)
            }
            return outcome
        }
    }

    async function performSave(flowSource: string, draft: boolean, generation: number, validation?: FlowValidations): Promise<FlowSaveOutcome> {
        const parsedFlow = YAML_UTILS.parse<ParsedFlow>(flowSource, false)
        if (parsedFlow === undefined && !draft) {
            coreStore.message = {
                variant: "error",
                title: t("invalid flow"),
                content: t("invalid yaml"),
            }

            return "blocked"
        }

        let overrideFlow = false
        if (validation?.outdated && isCreating.value) {
            overrideFlow = await KsMessageBox({
                title: t("override.title"),
                message: () => {
                    return h("div", null, [
                        h("p", null, t("override.details")),
                    ])
                },
                showCancelButton: true,
                confirmButtonText: t("ok"),
                cancelButtonText: t("cancel"),
                center: false,
                showClose: false,
            })
                .then(() => true, () => false)
            if (generation !== saveGeneration || !overrideFlow) return "no_op"
        }

        const creating = isCreating.value
        let response: Flow
        if (creating && !overrideFlow) {
            try {
                response = await createFlow({flow: flowSource, draft})
            } catch (error: unknown) {
                // Branch on the problem type alone. The status is deliberately not checked, so this keeps
                // working if the type's status is ever revised.
                if (isProblemType(error, ProblemTypes.ENTITY_ALREADY_EXISTS)) {
                    handled(error)
                    if (generation !== saveGeneration) return "no_op"
                    const confirmed = await KsMessageBox({
                        title: t("confirmation"),
                        message: () => h(KsMarkdown, {content: t("flow already exists message", {id: parsedFlow?.id ?? "", namespace: parsedFlow?.namespace ?? ""})}),
                        type: "warning",
                        showCancelButton: true,
                    }).then(() => true, () => false)
                    if (generation !== saveGeneration) return "no_op"
                    if (!confirmed) return "blocked"
                    response = await saveFlow({flow: flowSource, draft})
                } else {
                    const problem = asProblem(error)
                    if (problem) {
                        coreStore.message = {variant: "error", problem, status: problem.status}
                    }

                    throw error
                }
            }
        } else {
            try {
                response = await saveFlow({flow: flowSource, draft})
            } catch (error: unknown) {
                if (!handledIf(error, [404])) throw error
                if (generation !== saveGeneration) return "no_op"
                const recreate = await KsMessageBox({
                    title: t("deleted flow save confirmation.title"),
                    message: () => h("p", null, t("deleted flow save confirmation.description")),
                    type: "warning",
                    showCancelButton: true,
                    confirmButtonText: t("deleted flow save confirmation.recreate"),
                    cancelButtonText: t("cancel"),
                    center: false,
                    showClose: false,
                }).then(() => true, () => false)
                if (generation !== saveGeneration) return "no_op"
                if (!recreate) return "blocked"
                try {
                    response = await createFlow({flow: flowSource, draft, restore: true})
                } catch (createError: unknown) {
                    const problem = asProblem(createError)
                    if (problem) {
                        coreStore.message = {variant: "error", problem, status: problem.status}
                    }
                    throw createError
                }
            }
        }

        notifySaved(response, draft)
        if (generation !== saveGeneration) return "no_op"

        flowYamlOrigin.value = flowSource
        if (!haveChange.value) saveAttempted.value = false
        if (creating) {
            isCreating.value = false
            return "redirect_to_update"
        }

        return "saved"
    }

    function fetchGraph() {
        return loadGraphFromSource({
            flow: flowYaml.value ?? "",
            config: {
                params: {
                    subflows: expandedSubflows.value.join(","),
                },
            },
        })
    }

    async function initYamlSource() {
        if (!flow.value) return
        resetPendingSave()
        const {source} = flow.value
        flowYaml.value = source
        flowYamlOrigin.value = source
        if (flowHaveTasks.value) {
            fetchGraph()
        }

        return validateFlow({flow: isCreating.value ? source : yamlWithNextRevision.value})
    }

    function toFlowSearchParams(options: FlowSearchOptions) {
        return {
            page: options.page,
            size: options.size,
            sort: options.sort ? [options.sort] : undefined,
            filters: routeQueryToQueryFilters(options),
        }
    }

    /** Sequence number for committing searches: a response that is no longer the newest may
     * resolve after it and must not overwrite the list (same rule as `stores/logs.ts`). */
    const startFlowSearch = latestRequest()

    /** With `onlyTotal`, resolves to the number of matches instead of the page of results. */
    function findFlows(options: FlowSearchOptions & { onlyTotal: true }): Promise<number>
    function findFlows(options: FlowSearchOptions): Promise<PagedResultsFlow>
    function findFlows(options: FlowSearchOptions): Promise<PagedResultsFlow | number> {
        const isLatestSearch = options.commit === false || options.onlyTotal ? undefined : startFlowSearch()
        return FlowsAPI.searchFlows(toFlowSearchParams(options)).then(response => {
            if (options.onlyTotal) {
                return response.total
            }

            else {
                if (isLatestSearch?.()) {
                    flows.value = response.results
                    total.value = response.total ?? 0
                    if (options.includeLatestExecutions && response.results.length) {
                        const flowFilters = response.results.map(({id, namespace}) => ({id, namespace}))
                        useExecutionsStore().loadLatestExecutions({flowFilters}).then(
                            executions => {
                                if (isLatestSearch()) flowsLatestExecutions.value = executions
                            },
                            () => {
                                if (isLatestSearch()) flowsLatestExecutions.value = []
                            },
                        )
                    } else {
                        flowsLatestExecutions.value = []
                    }
                }

                return response
            }
        })
    }
    function searchFlows(options: SourceSearchOptions) {
        const {sort, ...rest} = options
        return FlowsAPI.searchFlowsBySourceCode({...rest, sort: sort ? [sort] : undefined}).then(response => {
            search.value = response.results
            total.value = response.total ?? 0

            return response
        })
    }

    function flowsByNamespace(namespace: string) {
        return FlowsAPI.listFlowsByNamespace({namespace}).then(response => {
            return response
        })
    }

    // Tracks the flow the user is currently navigating to, so a load for a flow they have since
    // moved away from can be dropped without an unrelated caller's own load for the *same* flow
    // (e.g. Topology.vue re-syncing in the background) being able to drop it too (#10722).
    let latestFlowLoadKey: string | undefined

    async function loadFlow(
        options: { namespace: string, id: string, revision?: string, allowDeleted?: boolean, source?: boolean, store?: boolean, deleted?: boolean, optional?: boolean },
    ) {
        const key = `${options.namespace}/${options.id}`
        if (options.store !== false) {
            latestFlowLoadKey = key
        }
        let data: Flow & {exception?: string}
        try {
            data = await FlowsAPI.flow({
                namespace: options.namespace,
                id: options.id,
                revision: options.revision ? Number(options.revision) : undefined,
                allowDeleted: options.allowDeleted,
                source: true,
            }) as Flow & {exception?: string}
        } catch (e) {
            // A deleted flow answers 404 with a problem document rather than the flow, and the one
            // caller (subflow-input autocompletion) only reads `inputs`, so an empty flow stands in.
            if (options.deleted && (e as KestraHttpError).status === 404) {
                return {} as Flow & {exception?: string}
            }
            // A caller that only enriches its own view with the flow (the execution topology) does without it when forbidden.
            if (options.optional && handledIf(e, [403])) {
                return {} as Flow & {exception?: string}
            }
            throw e
        }

        // A load for a flow the user has navigated away from must not become the flow on screen,
        // the same way a superseded search is dropped in `stores/logs.ts`.
        if (options.store === false || key !== latestFlowLoadKey) {
            return data
        }

        resetPendingSave()

        // The previous flow's pointers would resolve against this source, squiggling the wrong lines.
        flowValidation.value = undefined

        if (data.exception) {
            coreStore.message = {
                title: t("invalid_source_code"),
                content: data.exception,
                variant: "error",
            }

            flowValidation.value = {
                errors: [{detail: data.exception}],
                outdated: false,
                infos: [],
            }
            delete data.exception
        }

        validateFlow({
            flow: `revision: ${(data.revision ?? 0) + 1}\n${data.source}`,
        })

        flow.value = data
        flowYaml.value = data.source
        flowYamlOrigin.value = data.source
        previewSource.value = undefined
        previewBanner.value = undefined
        readonlyToastShown.value = false

        return data
    }
    function loadTask(options: { namespace: string, id: string, taskId: string, revision?: string }) {
        return FlowsAPI.taskFromFlow({
            namespace: options.namespace,
            id: options.id,
            taskId: options.taskId,
            revision: options.revision ? Number(options.revision) : undefined,
        })
            .then(data => {
                return data
            })
            .catch((e: KestraHttpError) => {
                if (e.status === 404) return null
                throw e
            })
    }
    function saveFlow(options: { flow: string, draft?: boolean, message?: string }) {
        const generation = saveGeneration
        let namespace: string
        let id: string
        try {
            const flowData = YAML_UTILS.parse<ParsedFlow>(options.flow)
            namespace = flowData?.namespace ?? flow.value?.namespace ?? ""
            id = flowData?.id ?? flow.value?.id ?? ""
        } catch {
            namespace = flow.value?.namespace ?? ""
            id = flow.value?.id ?? ""
        }
        return FlowsAPI.updateFlow({
            namespace,
            id,
            body: options.flow,
            draft: options.draft ?? false,
            message: options.message,
        }).then(data => {
            const saved = data as Flow
            if (generation === saveGeneration) {
                flow.value = saved
            }

            return saved
        })
    }

    function createFlow(options: { flow: string, draft?: boolean, restore?: boolean }) {
        const generation = saveGeneration
        return FlowsAPI.createFlow({
            body: options.flow,
            draft: options.draft ?? false,
        }).then(data => {
            const created = data as Flow
            if (generation === saveGeneration) {
                const creationPanels = localStorage.getItem(`el-fl-creation-${creationId.value}`) ?? YAML_UTILS.stringify([])
                localStorage.setItem(`el-fl-${flow.value!.namespace}-${flow.value!.id}`, creationPanels)

                flow.value = created

                localStorage.removeItem(`el-fl-creation-${creationId.value}`)
                creationId.value = undefined
            }

            trackFlowCreated(created, options.restore === true, options.draft === true)

            return created
        }).catch(error => {
            handledIf(error, [409, 422])
            throw error
        })
    }

    // Only on creation: saveFlow() fires on every editor save, which would drown the signal.
    // restoreFlow() also goes through createFlow(), on a flow_id that already reported a creation -
    // flagged rather than dropped so activation can exclude it downstream.
    function trackFlowCreated(created: Flow, isRestore: boolean, isDraft: boolean) {
        const {taskCount, pluginCount} = flowTaskStats(created.tasks)

        useApiStore().posthogEvents({
            type: "FLOW_CREATED",
            namespace: created.namespace,
            flow_id: created.id,
            task_count: taskCount,
            plugin_count: pluginCount,
            trigger_type: primaryTriggerType(created.triggers),
            is_example: isExampleFlow(created.namespace),
            is_restore: isRestore,
            is_draft: isDraft,
        })
    }

    // The editor wants this count twice - tab badge and toolbar stat - so they share one request.
    const inFlightDependencyCounts = new Map<string, ReturnType<typeof requestDependencies>>()

    function requestDependencies(options: { namespace: string, id: string, subtype: "FLOW" | "EXECUTION" }, onlyCount: boolean) {
        return FlowsAPI.flowDependencies({namespace: options.namespace, id: options.id, expandAll: !onlyCount}).then(data => {
            const totalNodes = data.nodes ? new Set(data.nodes.map((r:{uid:string}) => r.uid)).size : 0
            const count = Math.max(0, totalNodes - 1)
            dependenciesCount.value = count
            return {
                ...(!onlyCount ? {data: transformResponse(data, options.subtype)} : {}),
                count,
            }
        })
    }

    function loadDependencies(options: { namespace: string, id: string, subtype: "FLOW" | "EXECUTION" }, onlyCount = false) {
        if (!onlyCount) {
            return requestDependencies(options, onlyCount)
        }

        const key = `${options.namespace}/${options.id}`
        const inFlight = inFlightDependencyCounts.get(key)
        if (inFlight) {
            return inFlight
        }

        // A count only feeds a badge, so a user who cannot read the dependencies sees none rather than an error.
        const request = requestDependencies(options, onlyCount).catch((e: unknown): Awaited<ReturnType<typeof requestDependencies>> => {
            if (!handledIf(e, [403])) throw e
            return {count: 0}
        })
        inFlightDependencyCounts.set(key, request)
        // Both handlers, so this derived promise never becomes an unhandled rejection.
        const settle = () => {
            if (inFlightDependencyCounts.get(key) === request) {
                inFlightDependencyCounts.delete(key)
            }
        }
        request.then(settle, settle)

        return request
    }

function deleteFlowAndDependencies(router: Router) {
    const metadataForDelete = flowYamlMetadata.value

    return FlowsAPI.flowDependencies({namespace: metadataForDelete.namespace ?? "", id: metadataForDelete.id ?? "", destinationOnly: true})
        .then((data) => {
            let warning = ""
            if (data && data.nodes) {
                const deps = data.nodes
                    .filter(
                        (n) =>
                            !(
                                n.namespace === metadataForDelete.namespace &&
                                n.id === metadataForDelete.id
                            ),
                    )
                    .map((n) => {
                        const {href} = router.resolve({
                            name: "flows/update/overview",
                            params: {
                                tenant: router.currentRoute.value.params.tenant,
                                namespace: n.namespace,
                                id: n.id,
                            },
                        })
                        return `<li><a href="${escapeHtml(href)}" target="_blank" rel="noopener noreferrer">${escapeHtml(n.namespace)}.<code>${escapeHtml(n.id)}</code></a></li>`
                    })
                    .join("\n")

                if (deps.length) {
                    warning =
                        "\n\n<div style=\"margin-top: var(--ks-spacing-3); padding: var(--ks-spacing-2) var(--ks-spacing-4); border-radius: var(--ks-radius-base); background: var(--ks-bg-warning); border: 1px solid var(--ks-border-warning); color: var(--ks-text-warning);\" role=\"alert\">\n\n" +
                        t("dependencies delete flow") +
                        "\n\n<ul>\n" +
                        deps +
                        "\n</ul>\n\n" +
                        "</div>"
                }
            }
            return t("delete confirm", {name: metadataForDelete.id}) + warning
        })
        .then((message) => {
            return new Promise((resolve, reject) => {
                toast.confirm(message, () => {
                    return deleteFlow({namespace: metadataForDelete.namespace ?? "", id: metadataForDelete.id ?? ""}).then(resolve).catch(reject)
                }, "warning")
            })
        })
        .catch(error => {
            return Promise.reject(error)
        })
}

    function deleteFlow(options: { namespace: string, id: string }) {
        return FlowsAPI.deleteFlow(options).then(() => {
            flow.value = undefined
        })
    }

    function loadGraph(options: { flow: Flow, params?: { subflows?: string[] } }): Promise<FlowGraph | undefined> {
        const flowVar = options.flow
        return FlowsAPI.generateFlowGraph({
            namespace: flowVar.namespace,
            id: flowVar.id,
            revision: flowVar.revision,
            subflows: options.params?.subflows,
        }).then(data => {
            invalidGraph.value = false
            flowGraph.value = toFlowGraph(data)
            return flowGraph.value
        }).catch(() => {
            invalidGraph.value = true
            return undefined
        })
    }
    function loadGraphFromSource(options: { flow: string, config?: GraphSubflows }) {
        const subflows: string[] | undefined = options.config?.params?.subflows
            ? String(options.config.params.subflows).split(",").filter(Boolean)
            : undefined
        const flowParsed = YAML_UTILS.parse<ParsedFlow>(options.flow)
        let flowSource = options.flow
        if (!flowParsed?.id || !flowParsed.namespace) {
            flowSource = YAML_UTILS.updateMetadata(flowSource, {id: "default", namespace: "default"})
        }
        return FlowsAPI.generateFlowGraphFromSource(
            {subflows, body: flowSource},
        )
            .then(data => {
                invalidGraph.value = false
                flowGraph.value = toFlowGraph(data)

                const flowVar = YAML_UTILS.parse<Flow>(options.flow)
                if (flowVar) {
                    flowVar.id = flow.value?.id ?? flowVar.id
                    flowVar.namespace = flow.value?.namespace ?? flowVar.namespace
                    flowVar.source = options.flow
                    flowVar.revision = flow.value?.revision
                    flowVar.draft = flow.value?.draft
                    flow.value = flowVar
                }

                return data
            }).catch(error => {
                const status = error?.status || error?.response?.status
                handledIf(error, [404, 422])
                if (status === 422 && (!subflows || subflows.length === 0)) {
                    // flowGraph is deliberately left on the last good layout rather than cleared,
                    // so invalidGraph is what tells the canvas it is showing stale nodes.
                    invalidGraph.value = true
                    return Promise.resolve(error.response)
                }

                if ([404, 422].includes(status) && subflows && subflows.length > 0) {
                    coreStore.message = {
                        title: t("topology-graph.expand_subflow_error"),
                        content: asProblem(error)?.detail,
                        variant: "error",
                    }
                }

                return Promise.reject(error)
            })
    }

    function getGraphFromSourceResponse(options: { flow: string, config?: GraphSubflows }) {
        const subflows: string[] | undefined = options.config?.params?.subflows
            ? String(options.config.params.subflows).split(",").filter(Boolean)
            : undefined
        const flowParsed = YAML_UTILS.parse<ParsedFlow>(options.flow)
        let flowSource = options.flow
        if (!flowParsed?.id || !flowParsed.namespace) {
            flowSource = YAML_UTILS.updateMetadata(flowSource, {id: "default", namespace: "default"})
        }
        return FlowsAPI.generateFlowGraphFromSource({subflows, body: flowSource}).then(toFlowGraph)
    }

    function loadRevisions(options: { namespace: string, id: string, store?: boolean, allowDeleted?: boolean }): Promise<FlowRevision[]> {
        return FlowsAPI.listFlowRevisions({namespace: options.namespace, id: options.id}).then(data => {
            const flowRevisions = data as FlowRevision[]
            if (options.store !== false) {
                revisions.value = flowRevisions
            }
            revisionsCount.value = Array.isArray(data) ? data.length : 0
            return flowRevisions
        })
    }

    const hasPublishedRevision = ref<boolean>()
    const publishedRevision = ref<number>()
    const publishedRevisionFlowKey = ref<string>()
    const isPublishedRevisionKnown = computed(() =>
        hasPublishedRevision.value !== undefined && publishedRevisionFlowKey.value === `${flow.value?.namespace}/${flow.value?.id}`,
    )
    const isDraftOnly = computed(() => Boolean(flow.value?.draft) && isPublishedRevisionKnown.value && hasPublishedRevision.value === false)
    const startPublishedRevisionCheck = latestRequest()

    async function loadHasPublishedRevision(target: Flow) {
        const isLatest = startPublishedRevisionCheck()
        const key = `${target.namespace}/${target.id}`
        const setHasPublishedRevision = (value: boolean | undefined, revision?: number) => {
            hasPublishedRevision.value = value
            publishedRevision.value = revision
            publishedRevisionFlowKey.value = key
        }
        if (!target.draft) {
            setHasPublishedRevision(true, target.revision)
            return
        }
        // a new draft of the same flow keeps the published revision under it, so there is nothing to refetch
        if (publishedRevisionFlowKey.value === key && hasPublishedRevision.value !== undefined) return
        if (target.revision === 1) {
            setHasPublishedRevision(false)
            return
        }
        setHasPublishedRevision(undefined)
        const flowRevisions = await loadRevisions({namespace: target.namespace, id: target.id, store: false})
        if (isLatest()) {
            const published = flowRevisions
                .filter(revision => !revision.draft)
                .map(revision => revision.revision)
                .filter((revision): revision is number => revision !== undefined)
            setHasPublishedRevision(published.length > 0, published.length > 0 ? Math.max(...published) : undefined)
        }
    }

    function loadFlowStats(options: { namespace: string, id: string }) {
        return Promise.allSettled([
            loadRevisions({namespace: options.namespace, id: options.id, store: false}),
            loadDependencies({namespace: options.namespace, id: options.id, subtype: "FLOW"}, true),
        ])
    }

    function clearFlowStats() {
        revisionsCount.value = undefined
        dependenciesCount.value = undefined
    }

    const startValidation = latestRequest()

    function validateFlow(options: { flow: string }, source?: string) {
        const isLatestValidation = source === undefined || source === flowYaml.value ? startValidation() : undefined
        let creationDenied: string | undefined
        if(isCreating.value) {
            const {namespace} = YAML_UTILS.getMetadata<ParsedFlow>(options.flow)
            if(authStore.user && !authStore.user?.isAllowed(
                resource.FLOW,
                action.CREATE,
                namespace,
            )) {
                creationDenied = t("flow creation denied in namespace", {namespace})
            }
        }

        return FlowsAPI.validateFlows({body: options.flow}, {withCredentials: true})
            .then(results => {
                const validResults: FlowValidations = results[0] ?? {}
                if (creationDenied) {
                    validResults.errors = [...(validResults.errors ?? []), {detail: creationDenied}]
                }

                // A response overtaken by a newer validation describes a source the editor no longer holds.
                if (isLatestValidation?.() && (source === undefined || source === flowYaml.value)) {
                    flowValidation.value = validResults
                }
                return validResults
            })
    }

    function validateTask(options: { task: string, section: string }) {
        return FlowsAPI.validateTask(
            {
                section: options.section as Parameters<typeof FlowsAPI.validateTask>[0]["section"],
                // The endpoint takes the task as YAML (see the header below), which the generated
                // body type - an object schema - cannot express.
                body: options.task as unknown as Parameters<typeof FlowsAPI.validateTask>[0]["body"],
            },
            {withCredentials: true, headers: textYamlHeader.headers},
        ).then(result => {
            taskErrors.value = result.errors
            return result
        })
    }
    function loadFlowMetrics(options: { namespace: string, id: string }) {
        return MetricsAPI.listFlowMetrics({namespace: options.namespace, flowId: options.id})
            .then(data => {
                metrics.value = data
                return data
            })
    }
    function loadTaskMetrics(options: { namespace: string, id: string, taskId: string }) {
        return MetricsAPI.listTaskMetrics({namespace: options.namespace, flowId: options.id, taskId: options.taskId})
            .then(data => {
                metrics.value = data
                return data
            })
    }
    function loadTasksWithMetrics(options: { namespace: string, id: string }) {
        return MetricsAPI.listTasksWithMetrics({namespace: options.namespace, flowId: options.id})
            .then(data => {
                tasksWithMetrics.value = data
                return data
            })
    }
    function loadFlowAggregatedMetrics(options: { namespace: string, id: string, metric: string, aggregation?: string, startDate?: string, endDate?: string }) {
        return MetricsAPI.aggregateMetricsFromFlow({namespace: options.namespace, flowId: options.id, metric: options.metric, aggregation: options.aggregation, startDate: options.startDate, endDate: options.endDate})
            .then(data => {
                return data
            })
    }
    function loadTaskAggregatedMetrics(options: { namespace: string, id: string, taskId: string, metric: string, aggregation?: string, startDate?: string, endDate?: string }) {
        return MetricsAPI.aggregateMetricsFromTask({namespace: options.namespace, flowId: options.id, taskId: options.taskId, metric: options.metric, aggregation: options.aggregation, startDate: options.startDate, endDate: options.endDate})
            .then(data => {
                return data
            })
    }

    function setTrigger({index, trigger}: { index: number, trigger: Trigger }) {
        const flowVar = flow.value ?? {} as Flow

        if (flowVar.triggers === undefined) {
            flowVar.triggers = []
        }

        flowVar.triggers[index] = trigger

        flow.value = {...flowVar}
    }

    function removeTrigger(index: number) {
        const flowVar = flow.value ?? {} as Flow
        flowVar.triggers?.splice(index, 1)

        flow.value = {...flowVar}
    }

    function setExecuteFlow(value: boolean) {
        executeFlow.value = value
    }

    function addTrigger(trigger: Trigger) {
        const flowVar = flow.value ?? {} as Flow

        if (trigger.backfill === undefined) {
            trigger.backfill = {
                start: undefined,
            }
        }

        if (flowVar.triggers === undefined) {
            flowVar.triggers = []
        }

        flowVar.triggers.push(trigger)

        flow.value = {...flowVar}
    }

    function deleteRevision(options: { namespace: string, id: string, revision: string }) {
        return FlowsAPI.deleteRevisions({namespace: options.namespace, id: options.id, revisions: [Number(options.revision)]})
    }

    const authStore = useAuthStore()
    const userIdentity = computed(() => {
        const user = authStore.user
        return user && "id" in user ? user.id : user
    })

    watch([() => route?.params?.tenant, userIdentity], () => {
        startFlowSearch()
        flows.value = undefined
        flowsLatestExecutions.value = []
        total.value = 0
    }, {flush: "sync"})

    watch(() => authStore.user, () => {
        if (isCreating.value && flowYaml.value) {
            validateFlow({flow: flowYaml.value})
        }
    })

    const isAllowedEdit = computed((): boolean => {
        if (!flow.value || !authStore.user) {
            return false
        }

        return (isCreating.value && authStore.user?.hasAnyAction(resource.FLOW, action.UPDATE))
         || authStore.user?.isAllowed(
            resource.FLOW,
            action.UPDATE,
            flow.value?.namespace,
        )
    })

    const readOnlySystemLabel = computed(() => {
        if (!flow.value?.labels) {
            return false
        }

        const labelsArray = Array.isArray(flow.value.labels) ? flow.value.labels : Object.entries(flow.value.labels).map(([key, value]) => ({key, value}))

        return labelsArray.some(label => label.key === "system.readOnly" && label.value === "true")
    })

    const isAllowedExecute = computed((): boolean =>
        Boolean(authStore.user?.isAllowed(resource.FLOW, action.EXECUTE, flow.value?.namespace)),
    )

    const isReadOnly = computed(() => {
        return flow.value?.deleted || !isAllowedEdit.value || readOnlySystemLabel.value
    })

    const baseOutdatedTranslationKey = computed(() => {
        const createOrUpdateKey = isCreating.value ? "create" : "update"
        return "outdated revision save confirmation." + createOrUpdateKey
    })

    const flowErrors = computed((): string[] | undefined => {
        const key = baseOutdatedTranslationKey.value
        const flowExistsError =
            flowValidation.value?.outdated && isCreating.value
                ? [`${t(key + ".description")} ${t(key + ".details")}`]
                : []

        const constraintsError = validationErrorLines(flowValidation.value?.errors)

        const errors = [...flowExistsError, ...constraintsError]

        return errors.length === 0 ? undefined : errors
    })

    const flowInfos = computed(() => {
        const infos = flowValidation.value?.infos ?? []

        return infos.length === 0 ? undefined : infos
    })

    const flowHaveTasks = computed((): boolean => {
        const flowVar = isCreating.value ? flow.value?.source : flowYaml.value
        return flowVar ? YAML_UTILS.flowHaveTasks(flowVar) : false
    })

    const nextRevision = computed((): number => {
        return (flow.value?.revision ?? 0) + 1
    })

    const yamlWithNextRevision = computed((): string => {
        if (!flowYaml.value) return ""
        return `revision: ${nextRevision.value}\n${flowYaml.value}`
    })

    const flowParsed = computed(() => YAML_UTILS.parse<ParsedFlow>(flowYaml.value, false))
    const flowYamlMetadata = computed(() => {
        return YAML_UTILS.getMetadata<ParsedFlow>(flowYaml.value ?? "")
    })

    return {
        flowsLatestExecutions,
        creationId,
        isAllowedEdit,
        isAllowedExecute,
        readOnlySystemLabel,
        isReadOnly,
        baseOutdatedTranslationKey,
        flowErrors,
        flowInfos,
        flowHaveTasks,
        nextRevision,
        yamlWithNextRevision,
        flowParsed,
        flowYamlMetadata,
        flows,
        flow,
        search,
        total,
        flowGraph,
        invalidGraph,
        revisions,
        revisionsCount,
        hasPublishedRevision,
        isPublishedRevisionKnown,
        publishedRevision,
        isDraftOnly,
        dependenciesCount,
        filesSaveAll,
        hasDirtyEditorFiles,
        flowValidation,
        taskErrors,
        metrics,
        tasksWithMetrics,
        executeFlow,
        isCreating,
        flowYaml,
        flowYamlOrigin,
        saveAttempted,
        previewSource,
        declinePreview,
        previewBanner,
        errorNavigation,
        haveChange,
        expandedSubflows,
        addTrigger,
        setTrigger,
        removeTrigger,
        setExecuteFlow,
        saveAll,
        saveAsDraft,
        save,
        publishDraft,
        onEdit,
        initYamlSource,
        findFlows,
        searchFlows,
        flowsByNamespace,
        loadFlow,
        loadTask,
        saveFlow,
        createFlow,
        loadDependencies,
        deleteFlowAndDependencies,
        deleteFlow,
        loadGraph,
        loadGraphFromSource,
        fetchGraph,
        getGraphFromSourceResponse,
        loadRevisions,
        loadHasPublishedRevision,
        loadFlowStats,
        clearFlowStats,
        validateFlow,
        validateTask,
        loadFlowMetrics,
        loadTaskMetrics,
        loadFlowAggregatedMetrics,
        loadTaskAggregatedMetrics,
        loadTasksWithMetrics,
        getNamespace,
        deleteRevision,
        ksEditorWarnings,
    }
})
