import {computed, ref, watch, type Ref} from "vue"
import {defineStore} from "pinia"
import type {FlowGraph} from "@kestra-io/topology/vue-flow-utils"
import {Execution, useExecutionsStore} from "./executions"
import {normalize} from "../utils/inputs"
import {useRoute, useRouter} from "vue-router"
import {State} from "@kestra-io/design-system"
import {Flow, isSuccessfulFlowSaveOutcome, useFlowStore} from "./flow"
import type {FlowForExecution} from "@kestra-io/kestra-sdk"
import {useFileExplorerStore} from "./fileExplorer"
import {useProductTourStore} from "./productTour"
import type {KestraHttpError} from "../utils/kestraHttp"
import * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import {toFlowGraph} from "../utils/flowGraph"

import {storageKeys} from "../utils/constants"
import {routeQueryToQueryFilters} from "../utils/queryFilters"
import {checkReuse, checkSource, ReuseBlocker, ReuseMode, type ReuseCheck, type ReusePlan} from "./playgroundReuse"
// Loaded on demand: this store is reachable from the top nav bar, and statically
// its graph helpers put Vue Flow and dagre in the bundle every page loads.
const graphUtils = () => import("@kestra-io/topology/vue-flow-utils")

const DRAFT_ID_LABEL = "system.draftId"
const RESTORED_EXECUTIONS = 10

export interface ExecutionWithGraph extends Execution {
    graph?: FlowGraph;
}

/** The execution store's flow requires the flags and tasks that the flow store leaves optional. */
const forExecution = (flow: Flow): FlowForExecution => ({
    ...flow,
    disabled: flow.disabled ?? false,
    draft: flow.draft ?? false,
    deleted: flow.deleted ?? false,
    tasks: flow.tasks ?? [],
})

interface PendingRun {
    namespace?: string;
    id?: string;
    taskId?: string;
    runDownstreamTasks: boolean;
}

type TaskRun = NonNullable<Execution["taskRunList"]>[number]

function taskRunsByPosition(execution: Execution): Map<string, TaskRun> {
    const taskRuns = execution.taskRunList ?? []
    const byId = new Map(taskRuns.map(taskRun => [taskRun.id, taskRun]))
    const position = (taskRun: TaskRun): string => {
        const parent = taskRun.parentTaskRunId ? byId.get(taskRun.parentTaskRunId) : undefined
        return `${parent ? `${position(parent)}/` : ""}${taskRun.taskId}[${taskRun.value ?? ""}#${taskRun.iteration ?? ""}]`
    }
    return new Map(taskRuns.map(taskRun => [position(taskRun), taskRun]))
}

/** Maps each source task run id to its copy in the replay; a copy keeps its source's state, a restarted run does not. */
function reusedTaskRunIds(previous: Execution, replay: Execution): Map<string, string> {
    const previousByPosition = taskRunsByPosition(previous)
    const pairs = new Map<string, string>()
    for (const [position, taskRun] of taskRunsByPosition(replay)) {
        const source = previousByPosition.get(position)
        if (source && source.state.current === taskRun.state.current) {
            pairs.set(source.id, taskRun.id)
        }
    }
    return pairs
}

export const usePlaygroundStore = defineStore("playground", () => {

    const flowStore = useFlowStore()
    const tourStore = useProductTourStore()
    const available = computed(() => localStorage.getItem(storageKeys.EDITOR_PLAYGROUND) !== "false"
        && !tourStore.isGuidedActive
        && flowStore.isAllowedEdit
        && !flowStore.flow?.deleted)
    /** Bumped on every run so the flow editor opens or focuses the Playground tab. */
    const openTabRequest = ref(0)
    /** Whether the Playground panel is mounted, since the latest run is only followed while it is. */
    const panelOpen = ref(false)

    const reuseMode = ref<ReuseMode>(storedReuseMode())
    watch(reuseMode, (mode) => {
        try {
            localStorage.setItem(storageKeys.PLAYGROUND_REUSE_MODE, mode)
        } catch {
            // the choice only lasts for this page then
        }
    })
    /** The execution picked in the "Reuse data from" selector, loaded whole for its task runs. */
    const reuseExecution = ref<Execution>()
    /** Inputs the user edited for the next run; earlier results cannot be reused with them. */
    const inputsOverride = ref<Record<string, unknown>>()
    /** Why the last task clicked was not run, rather than running every task instead. */
    const reuseBlocked = ref<{taskId: string; runDownstreamTasks: boolean; blocker: ReuseBlocker; sourceId?: string}>()
    /** The last task a run was asked for, which the execution picker checks each execution against. */
    const lastTaskId = ref<string>()

    const route = useRoute()
    const router = useRouter()

    let pendingRun: PendingRun | undefined

    function navigateToEdit(taskId?: string, runDownstreamTasks = false) {
        const flowParsed = flowStore.flow
        pendingRun = {namespace: flowParsed?.namespace, id: flowParsed?.id, taskId, runDownstreamTasks}
        return router.push({
            name: "flows/update/edit",
            params: {
                id: flowParsed?.id,
                namespace: flowParsed?.namespace,
                tenant: route.params.tenant,
            },
        })
    }

    const executions = ref([]) as Ref<ExecutionWithGraph[]>
    function addExecution(execution: ExecutionWithGraph, graph?: FlowGraph) {
        execution.graph = graph
        executions.value.unshift(execution)
    }

    function clearExecutions() {
        executions.value = []
        reuseBlocked.value = undefined
        executionsStore.execution = undefined
        executionsStore.clearReusedTaskRuns()
    }

    /** Forgets everything tied to the flow being edited, so the next flow's editor starts clean. */
    function reset() {
        clearExecutions()
        reuseChoice++
        reuseExecution.value = undefined
        inputsOverride.value = undefined
        lastTaskId.value = undefined
        if (reuseMode.value === ReuseMode.EXECUTION) reuseMode.value = ReuseMode.LAST_RUN
    }

    const executionsStore = useExecutionsStore()

    /** Brings back a draft's playground runs, found by its draft id since a rename changes the flow they ran under. */
    async function restoreExecutions() {
        const draftId = flowStore.flow?.draftId
        if (!draftId || executions.value.length) return
        const page = await executionsStore.findExecutions({
            [`filters[labels][EQUALS][${DRAFT_ID_LABEL}]`]: draftId,
            "filters[kind][EQUALS]": "PLAYGROUND",
            sort: "state.startDate:desc",
            size: RESTORED_EXECUTIONS,
            commit: false,
        })
        const restored = await Promise.all((page.results ?? []).map(({id}) => executionsStore.loadExecution({id, store: false})))
        if (!executions.value.length && flowStore.flow?.draftId === draftId) {
            executions.value = restored
        }
    }


    async function triggerExecution(flow: Flow, breakpoints?: string[], customFormData?: Record<string, unknown>) {
        let formData = customFormData
        if (!formData) {
            formData = {}
            const lastExecution = executions.value.length ? executions.value[0] : undefined
            const lastInputs = lastExecution?.inputs || {}

            for (const input of (flow.inputs || [])) {
                const {type, defaults, id} = input
                const valueToUse = lastInputs[id] !== undefined ? lastInputs[id] : defaults

                // for dates and times, no need to normalize the value
                // https://github.com/kestra-io/kestra/issues/10576
                const safeDef = (type === "DATE" || type === "TIME")
                    ? valueToUse
                    : normalize(type, valueToUse)

                if(safeDef !== undefined) {
                    formData[id] = safeDef
                }
            }
        }

        return executionsStore.triggerExecution({
            id: flow.id,
            namespace: flow.namespace,
            formData,
            kind: "PLAYGROUND",
            breakpoints,
            // Explicit revision so drafts run too - the backend otherwise resolves the latest published one.
            revision: flow.revision,
        })
    }

    /** A run made before the draft was renamed belongs to a flow that no longer exists, so it cannot be replayed. */
    function lastRunOfThisFlow(): Execution | undefined {
        const last = executions.value[0]
        return last?.namespace === flowStore.flow?.namespace && last?.flowId === flowStore.flow?.id ? last : undefined
    }

    const reuseSource = computed<Execution | undefined>(() => {
        if (reuseMode.value === ReuseMode.LAST_RUN) return lastRunOfThisFlow()
        if (reuseMode.value === ReuseMode.EXECUTION) return reuseExecution.value
        return undefined
    })

    let reuseChoice = 0
    /** Resolves to whether the execution became the reuse source: a load that failed or was superseded does not. */
    async function chooseReuseExecution(executionId: string): Promise<boolean> {
        const choice = ++reuseChoice
        let execution: Execution
        try {
            execution = await executionsStore.loadExecution({id: executionId, store: false})
        } catch (error) {
            console.error(error)
            return false
        }
        if (choice !== reuseChoice) return false
        reuseExecution.value = execution
        reuseMode.value = ReuseMode.EXECUTION
        reuseBlocked.value = undefined
        return true
    }

    /** Published revisions never change, so their flow and graph are fetched once; a draft one is fetched each time. */
    const revisionCache = new Map<string, Promise<{flow?: Flow, graph?: FlowGraph}>>()
    /** Rejects when the revision cannot be loaded; a failed load is not kept, so the next check tries again. */
    function sourceRevision(revision: number, published: boolean) {
        const namespace = flowStore.flow?.namespace ?? ""
        const id = flowStore.flow?.id ?? ""
        const key = `${namespace}/${id}/${revision}`
        const load = () => Promise.all([
            flowStore.loadFlow({namespace, id, revision: String(revision), store: false}),
            FlowsAPI.generateFlowGraph({namespace, id, revision}).then(toFlowGraph),
        ]).then(([sourceFlow, graph]) => ({flow: sourceFlow, graph}))
        if (!published) return load()
        if (!revisionCache.has(key)) {
            const loading = load()
            loading.catch(() => revisionCache.delete(key))
            revisionCache.set(key, loading)
        }
        return revisionCache.get(key)!
    }

    /** Undefined when the revision the source ran on could not be loaded, so nothing can be said about it. */
    async function sourceDefinitions(source: Execution | undefined) {
        const sameRevision = !source?.flowRevision || source.flowRevision === flowStore.flow?.revision
        const ownGraph = (source as ExecutionWithGraph | undefined)?.graph
        if (!source || sameRevision && ownGraph) return {sourceFlow: flowStore.flow, sourceGraph: ownGraph}
        try {
            const {flow: sourceFlow, graph} = await sourceRevision(source.flowRevision, source.kind !== "PLAYGROUND")
            return {sourceFlow, sourceGraph: ownGraph ?? graph}
        } catch (error) {
            console.error(error)
            return undefined
        }
    }

    /** Checks `source` for a run up to `taskId`, or only what holds for every task without one. */
    async function checkExecution(source: Execution, taskId: string | undefined, graph?: FlowGraph): Promise<ReuseBlocker | undefined> {
        const definitions = await sourceDefinitions(source)
        if (!definitions) return ReuseBlocker.SOURCE_UNAVAILABLE
        const {sourceFlow, sourceGraph} = definitions
        if (!taskId) return checkSource({source, sourceFlow, currentFlow: flowStore.flow})
        const check = checkReuse({source, sourceFlow, sourceGraph, currentFlow: flowStore.flow, currentGraph: graph, taskId, utils: await graphUtils()})
        return "blocker" in check ? check.blocker : undefined
    }

    /** Checks the selected reuse source for a run up to `taskId`; undefined means every task runs. */
    async function checkReuseFor(taskId: string, graph?: FlowGraph): Promise<ReuseCheck | undefined> {
        const source = reuseSource.value
        if (reuseMode.value === ReuseMode.NONE || inputsOverride.value) return undefined
        // Nothing ran yet in this playground, so there is nothing to reuse and nothing is lost by running it all.
        if (reuseMode.value === ReuseMode.LAST_RUN && !source) return undefined

        const definitions = await sourceDefinitions(source)
        if (!definitions) return {blocker: ReuseBlocker.SOURCE_UNAVAILABLE}
        const {sourceFlow, sourceGraph} = definitions
        return checkReuse({source, sourceFlow, sourceGraph, currentFlow: flowStore.flow, currentGraph: graph, taskId, utils: await graphUtils()})
    }

    async function getNextTaskIds(taskId?: string) {
        if(!flowStore.flow) {
            console.warn("Flow is not defined, cannot get next task IDs")
            return {nextTasksIds: [], graph: undefined}
        }

        const graph = await flowStore.loadGraph({flow: flowStore.flow})

        if (!taskId || !graph) {
            return {nextTasksIds: [], graph}
        }

        // find the node uid of the task with the given taskId
        const taskNode = graph.nodes.find((node) => node.task?.id === taskId)

        if (!taskNode) {
            return {nextTasksIds: [], graph}
        }

        const nextTasksNodes = (await graphUtils()).getNextTaskNodes(graph, taskNode)

        const nextTasksIds = nextTasksNodes
            .map((node) => node.task?.id)
            .filter((id): id is string => id !== undefined)

        return {nextTasksIds, graph}
    }

    const latestExecution = computed(() => executions.value[0])

    const nonFinalStates: string[] = [
        State.KILLING,
        State.RUNNING,
        State.RESTARTED,
        State.CREATED,
    ]

    const executionState = computed(() => {
        return latestExecution.value?.state.current
    })

    const readyToStartPure = computed(()=>{
        const executionReady = !latestExecution.value || !nonFinalStates.includes(executionState.value)
        const flowValid = !(flowStore.haveChange && flowStore.flowErrors)
        return executionReady && flowValid
    })

    const executionSettled = ref(readyToStartPure.value)
    watch(readyToStartPure, (newValue) => {
        if(newValue) {
            setTimeout(() => {
                executionSettled.value = newValue
            }, 1000)
        } else {
            executionSettled.value = newValue
        }
    })

    const starting = ref(false)
    const readyToStart = computed(() => !starting.value && readyToStartPure.value && executionSettled.value)

    const showInputPrompt = ref(false)
    const actionOptions = ref<{taskId?: string, runDownstreamTasks?: boolean}>()

    // Ensure Files panel reflects changes after Playground executions (e.g., Namespace/Tenant sync tasks)
    // When an execution transitions from a non-final state to a final state, refresh the files tree
    // @see https://github.com/kestra-io/plugin-git/issues/188
    const fileExplorerStore = useFileExplorerStore()
    watch(() => executionState.value, (newState, oldState) => {
        if (!latestExecution.value) return

        const wasRunning = oldState ? nonFinalStates.includes(oldState) : false
        const isFinalNow = newState ? !nonFinalStates.includes(newState) : false

        if (wasRunning && isFinalNow) {
            // Trigger a refresh of the namespace files tree in the file explorer
            fileExplorerStore.loadNodes()
        }
    })

    function runPendingRun() {
        const run = pendingRun
        pendingRun = undefined
        if (!run || !available.value || flowStore.isCreating
            || run.namespace !== flowStore.flow?.namespace || run.id !== flowStore.flow?.id) {
            return
        }
        runUntilTask(run.taskId, run.runDownstreamTasks)
    }

    /** With `reuse: false`, runs every task once whatever the "Reuse data from" selector says. */
    async function runUntilTask(taskId?: string, runDownstreamTasks = false, customFormData?: Record<string, unknown>, {reuse = true} = {}) {
        openTabRequest.value++
        if(readyToStart.value === false) {
            console.warn("Playground is not ready to start, latest execution is still in progress")
            return
        }
        if (flowStore.haveChange && flowStore.flowErrors) {
            return
        }
        if (flowStore.isCreating) {
            starting.value = true
            let outcome
            try {
                outcome = await flowStore.saveAsDraft()
            } finally {
                starting.value = false
            }
            if (isSuccessfulFlowSaveOutcome(outcome)) {
                await navigateToEdit(taskId, runDownstreamTasks)
            }
            return
        }
        starting.value = true
        try {
            await startRun(taskId, runDownstreamTasks, customFormData, reuse)
        } finally {
            starting.value = false
        }
    }

    async function startRun(taskId?: string, runDownstreamTasks = false, customFormData?: Record<string, unknown>, reuseResults = true) {
        reuseBlocked.value = undefined
        lastTaskId.value = taskId ?? lastTaskId.value
        await flowStore.saveAsDraft()
        // get the next task id to break on. If current task is provided to breakpoint,
        // the task specified by the user will not be executed.
        const {nextTasksIds, graph} = await getNextTaskIds(runDownstreamTasks ? undefined : taskId) ?? {}

        const reuse = taskId && reuseResults ? await checkReuseFor(taskId, graph) : undefined
        if (taskId && reuse && "blocker" in reuse) {
            reuseBlocked.value = {taskId, runDownstreamTasks, blocker: reuse.blocker, sourceId: reuseSource.value?.id}
            return
        }
        const plan: ReusePlan | undefined = reuse && "plan" in reuse ? reuse.plan : undefined
        const formData = customFormData ?? inputsOverride.value

        if (!plan && !formData && flowStore.flow) {
            // Check if we need to prompt for inputs
            let hasMissing = false
            for (const input of (flowStore.flow.inputs || [])) {
                if (input.required && input.defaults === undefined) {
                    const lastExecution = executions.value.length ? executions.value[0] : undefined
                    if (!lastExecution || lastExecution.inputs?.[input.id] === undefined) {
                        hasMissing = true
                        break
                    }
                }
            }
            if (hasMissing) {
                actionOptions.value = {taskId, runDownstreamTasks}
                executionsStore.flow = forExecution(flowStore.flow)
                showInputPrompt.value = true
                return
            }
        }

        const breakpoints = runDownstreamTasks ? undefined : nextTasksIds
        let execution: Execution | undefined = undefined
        try {
            if (plan) {
                execution = await executionsStore.replayExecution({
                    executionId: plan.source.id,
                    taskRunId: plan.taskRunId,
                    revision: flowStore.flow?.revision,
                    breakpoints,
                    kind: "PLAYGROUND",
                })
            } else if (flowStore.flow) {
                execution = await triggerExecution(flowStore.flow, breakpoints, formData)
            }
        } catch (error: unknown) {
            if ((error as KestraHttpError | undefined)?.response?.status === 422) {
                if (!plan && !customFormData && flowStore.flow && flowStore.flow.inputs?.length) {
                    actionOptions.value = {taskId, runDownstreamTasks}
                    executionsStore.flow = forExecution(flowStore.flow)
                    showInputPrompt.value = true
                    return
                }
            }

            throw error
        }

        executionsStore.execution = execution

        if(execution)
            addExecution(execution, graph)

        if (plan && execution) {
            await carryOverReusedTaskRuns(plan.source, execution)
        }
    }

    /** A replay copies the task runs before the replayed one under new ids, but their logs stay with the run that recorded them. */
    async function carryOverReusedTaskRuns(previous: Execution, replay: Execution) {
        const sourceToReused = reusedTaskRunIds(previous, replay)
        if (!sourceToReused.size) return

        const kind = previous.kind && previous.kind !== "NORMAL" ? {"filters[kind][IN]": previous.kind} : {}
        // The replay is already running, so a failed fetch only costs the carried-over logs, not the run.
        const ownLogs = await executionsStore.loadLogs({executionId: previous.id, filters: routeQueryToQueryFilters(kind), store: false})
            .catch(() => [])
        const logs = [...executionsStore.reusedLogsOf(previous.id), ...ownLogs].flatMap(log => {
            const taskRunId = log.taskRunId ? sourceToReused.get(log.taskRunId) : undefined
            return taskRunId ? [{...log, executionId: replay.id, taskRunId}] : []
        })
        executionsStore.setReusedTaskRuns(replay.id, [...sourceToReused.values()], logs, {id: previous.id, state: previous.state.current})
    }

    function updateExecution(execution: ExecutionWithGraph) {
        const index = executions.value.findIndex(e => e.id === execution.id)
        if (index !== -1) {
            const graph = executions.value[index].graph
            execution.graph = graph // keep the graph reference
            executions.value[index] = execution
        }
    }

    // when following an execution, the status changes after creation
    watch(() => executionsStore.execution, (newValue) => {
        if (newValue) {
            updateExecution(newValue)
        }
    })

    const dropdownOpened = ref<boolean>(false)

    return {
        available,
        openTabRequest,
        panelOpen,
        dropdownOpened,
        showInputPrompt,
        actionOptions,
        readyToStart,
        executions,
        latestExecution,
        clearExecutions,
        restoreExecutions,
        reset,
        runUntilTask,
        runPendingRun,
        executionState,
        reuseMode,
        reuseSource,
        reuseExecution,
        chooseReuseExecution,
        reuseBlocked,
        inputsOverride,
        lastTaskId,
        checkExecution,
    }
})

function storedReuseMode(): ReuseMode {
    try {
        const stored = localStorage.getItem(storageKeys.PLAYGROUND_REUSE_MODE)
        // The chosen execution is not stored, so its mode cannot be restored without it.
        return [ReuseMode.NONE, ReuseMode.LAST_RUN].find(mode => mode === stored) ?? ReuseMode.LAST_RUN
    } catch {
        return ReuseMode.LAST_RUN
    }
}
