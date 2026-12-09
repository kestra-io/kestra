import {computed, ref, watch, type Ref} from "vue"
import {defineStore} from "pinia"
import type {FlowGraph} from "@kestra-io/topology/vue-flow-utils"
import {Execution, useExecutionsStore} from "./executions"
import {normalize} from "../utils/inputs"
import {useRoute, useRouter} from "vue-router"
import {State, isDeepEqual} from "@kestra-io/design-system"
import {Flow, isSuccessfulFlowSaveOutcome, useFlowStore} from "./flow"
import type {FlowForExecution} from "@kestra-io/kestra-sdk"
import {useFileExplorerStore} from "./fileExplorer"
import {useProductTourStore} from "./productTour"
import type {KestraHttpError} from "../utils/kestraHttp"

import {storageKeys} from "../utils/constants"
import {routeQueryToQueryFilters} from "../utils/queryFilters"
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

    const route = useRoute()
    const router = useRouter()

    function navigateToEdit(runUntilTaskId?: string, runDownstreamTasks?: boolean) {
        const flowParsed = flowStore.flow
        return router.push({
            name: "flows/update/edit",
            params: {
                id: flowParsed?.id,
                namespace: flowParsed?.namespace,
                tenant: route.params.tenant,
            },
            query: {
                runUntilTaskId,
                runDownstreamTasks: runDownstreamTasks ? "true" : undefined,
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
        executionsStore.execution = undefined
        executionsStore.clearReusedTaskRuns()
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

    const taskIdToTaskRunIdMap: Map<string, string>  = new Map()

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

    async function checkCanReplay(taskId?: string, graph?: FlowGraph) {
        const lastExecution = executions.value.length ? executions.value[0] : undefined

        // A run made before the draft was renamed belongs to a flow that no longer exists.
        if (lastExecution && (lastExecution.namespace !== flowStore.flow?.namespace || lastExecution.flowId !== flowStore.flow?.id)) {
            return false
        }

        if(lastExecution && lastExecution.flowRevision && flowStore.flow?.revision
            && lastExecution.flowRevision < flowStore.flow.revision){
            const lastExecutionFlow = await flowStore.loadFlow({
                namespace: flowStore.flow.namespace || "",
                id: flowStore.flow.id || "",
                revision: lastExecution.flowRevision.toString(),
                store: false,
            })

            if(!isDeepEqual(lastExecutionFlow.inputs, flowStore.flow.inputs)
                || !isDeepEqual(lastExecutionFlow.labels, flowStore.flow.labels)
                || !isDeepEqual(lastExecutionFlow.variables, flowStore.flow.variables)){
                return false
            };
        }

        if (lastExecution && taskId && graph
            && lastExecution.graph
            && (await graphUtils()).areTasksIdenticalInGraphUntilTask(lastExecution.graph, graph, taskId)
            && taskIdToTaskRunIdMap.has(taskId)) {
            return true
        }

        return false
    }

    async function replayOrTriggerExecution(taskId?: string, breakpoints?: string[], graph?: FlowGraph, customFormData?: Record<string, unknown>) {
        const canReplay = await checkCanReplay(taskId, graph)
        const lastExecution = executions.value.length ? executions.value[0] : undefined

        if (canReplay && lastExecution && taskId) {
            return await executionsStore.replayExecution({
                executionId: lastExecution.id,
                taskRunId: taskIdToTaskRunIdMap.get(taskId),
                revision: flowStore.flow?.revision,
                breakpoints,
            })
        }

        if(!flowStore.flow) {
            console.warn("Flow is not defined, cannot trigger execution")
            return
        }

        return await triggerExecution(flowStore.flow, breakpoints, customFormData)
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

    function runFromQuery(){
        if(route.query.runUntilTaskId && available.value) {
            const {runUntilTaskId, runDownstreamTasks} = route.query
            runUntilTask(runUntilTaskId.toString(), Boolean(runDownstreamTasks))

            // remove the query parameters to avoid running the same task again
            router.replace({
                name: route.name,
                params: route.params,
                query: {
                    ...route.query,
                    runUntilTaskId: undefined,
                    runDownstreamTasks: undefined,  // remove the query parameter
                },
            })
        }
    }

    async function runUntilTask(taskId?: string, runDownstreamTasks = false, customFormData?: Record<string, unknown>) {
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
            await startRun(taskId, runDownstreamTasks, customFormData)
        } finally {
            starting.value = false
        }
    }

    async function startRun(taskId?: string, runDownstreamTasks = false, customFormData?: Record<string, unknown>) {
        await flowStore.saveAsDraft()
        // get the next task id to break on. If current task is provided to breakpoint,
        // the task specified by the user will not be executed.
        const {nextTasksIds, graph} = await getNextTaskIds(runDownstreamTasks ? undefined : taskId) ?? {}

        const willReplay = await checkCanReplay(taskId, graph)
        if (!willReplay && !customFormData && flowStore.flow) {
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

        const previousExecution = latestExecution.value
        let execution: Execution | undefined = undefined
        try {
            execution = await replayOrTriggerExecution(taskId, runDownstreamTasks ? undefined : nextTasksIds, graph, customFormData)
        } catch (error: unknown) {
            if ((error as KestraHttpError | undefined)?.response?.status === 422) {
                if (!customFormData && flowStore.flow && flowStore.flow.inputs?.length) {
                    actionOptions.value = {taskId, runDownstreamTasks}
                    executionsStore.flow = forExecution(flowStore.flow)
                    showInputPrompt.value = true
                    return
                }
            }

            throw error
        }

        // don't keep taskRunIds from previous executions
        // because of https://github.com/kestra-io/kestra/issues/10462
        taskIdToTaskRunIdMap.clear()

        executionsStore.execution = execution

        if(execution)
            addExecution(execution, graph)

        if (willReplay && previousExecution && execution) {
            await carryOverReusedTaskRuns(previousExecution, execution)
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
        executionsStore.setReusedTaskRuns(replay.id, [...sourceToReused.values()], [...executionsStore.reusedLogsOf(previous.id), ...ownLogs].flatMap(log => {
            const taskRunId = log.taskRunId ? sourceToReused.get(log.taskRunId) : undefined
            return taskRunId ? [{...log, executionId: replay.id, taskRunId}] : []
        }))
    }

    function updateExecution(execution: ExecutionWithGraph) {
        const index = executions.value.findIndex(e => e.id === execution.id)
        if(execution.taskRunList){
            for(const taskRun of execution.taskRunList) {
                // map taskId to taskRunId for later use in replayExecution()
                taskIdToTaskRunIdMap.set(taskRun.taskId, taskRun.id)
            }
        }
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
        dropdownOpened,
        showInputPrompt,
        actionOptions,
        readyToStart,
        executions,
        latestExecution,
        clearExecutions,
        restoreExecutions,
        runUntilTask,
        runFromQuery,
        executionState,
    }
})
