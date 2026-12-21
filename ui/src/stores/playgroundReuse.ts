import type {FlowGraph} from "@kestra-io/topology/vue-flow-utils"
import {State, isDeepEqual} from "@kestra-io/design-system"
import type {Execution} from "./executions"
import type {Flow} from "./flow"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

type GraphUtils = Pick<typeof import("@kestra-io/topology/vue-flow-utils"), "areTasksIdenticalInGraphUntilTask" | "getNextTaskNodes">
type TaskRun = NonNullable<Execution["taskRunList"]>[number]

export enum ReuseMode {
    NONE = "none",
    LAST_RUN = "lastRun",
    EXECUTION = "execution",
}

export enum ReuseBlocker {
    NO_SOURCE = "noSource",
    STILL_RUNNING = "stillRunning",
    DEFINITIONS_CHANGED = "definitionsChanged",
    TASKS_CHANGED = "tasksChanged",
    TASK_DID_NOT_RUN = "taskDidNotRun",
    SOURCE_UNAVAILABLE = "sourceUnavailable",
}

export interface ReusePlan {
    source: Execution
    /** The task the replay restarts from: the clicked one, or the failure it never got past. */
    fromTaskId: string
    taskRunId: string
}

export type ReuseCheck = {plan: ReusePlan} | {blocker: ReuseBlocker}

export interface ReuseContext {
    source?: Execution
    sourceFlow?: Pick<Flow, "inputs" | "labels" | "variables" | "source">
    sourceGraph?: FlowGraph
    currentFlow?: Pick<Flow, "inputs" | "labels" | "variables" | "source">
    currentGraph?: FlowGraph
    taskId: string
    utils: GraphUtils
}

/** The playground replays its own run suspended on a breakpoint; any other source has to be over. */
export function isReplayable(source: Pick<Execution, "kind" | "state">): boolean {
    const state = source.state.current
    return State.isTerminated(state) || (source.kind === "PLAYGROUND" && (state === State.BREAKPOINT || state === State.PAUSED))
}

/** The API returns inputs with their defaults filled in and labels as a list, while the edited flow is parsed from YAML, so both sides are compared as written. */
function asWritten(flow: ReuseContext["sourceFlow"]): ReuseContext["sourceFlow"] {
    return flow?.source ? YAML_UTILS.parse<Flow>(flow.source) ?? flow : flow
}

export function definitionsChanged(source: ReuseContext["sourceFlow"], current: ReuseContext["currentFlow"]): boolean {
    const sourceFlow = asWritten(source)
    const currentFlow = asWritten(current)
    return !isDeepEqual(sourceFlow?.inputs, currentFlow?.inputs)
        || !isDeepEqual(sourceFlow?.labels, currentFlow?.labels)
        || !isDeepEqual(sourceFlow?.variables, currentFlow?.variables)
}

/** Runs that failed themselves, rather than through a failed child, in the order they started. */
export function failedLeaves(execution: Pick<Execution, "taskRunList">): TaskRun[] {
    const taskRuns = execution.taskRunList ?? []
    // The design system counts SKIPPED as failed; a task its runIf skipped did not fail.
    const failed = taskRuns.filter(taskRun => State.isFailed(taskRun.state.current) && State.SKIPPED !== taskRun.state.current)
    const failedParents = new Set(failed.map(taskRun => taskRun.parentTaskRunId).filter(Boolean))
    return failed
        .filter(taskRun => !failedParents.has(taskRun.id))
        .sort((a, b) => (a.state.startDate ?? "").localeCompare(b.state.startDate ?? ""))
}

function isUpstream(graph: FlowGraph, utils: GraphUtils, fromTaskId: string, toTaskId: string): boolean {
    let frontier = graph.nodes.filter(node => node.task?.id === fromTaskId)
    const seen = new Set<string>()
    while (frontier.length) {
        const next = frontier.flatMap(node => utils.getNextTaskNodes(graph, node))
            .filter(node => !seen.has(node.uid))
        if (next.some(node => node.task?.id === toTaskId)) return true
        next.forEach(node => seen.add(node.uid))
        frontier = next
    }
    return false
}

function replayStart(source: Execution, taskId: string, graph: FlowGraph | undefined, utils: GraphUtils): {fromTaskId: string, taskRunId: string} | undefined {
    const own = (source.taskRunList ?? []).findLast(taskRun => taskRun.taskId === taskId)
    if (own) return {fromTaskId: taskId, taskRunId: own.id}

    const failure = failedLeaves(source)[0]
    if (failure && graph && isUpstream(graph, utils, failure.taskId, taskId)) {
        return {fromTaskId: failure.taskId, taskRunId: failure.id}
    }
    return undefined
}

/** What keeps any task of `source` from being reused, whichever task is run. */
export function checkSource({source, sourceFlow, currentFlow}: Pick<ReuseContext, "source" | "sourceFlow" | "currentFlow">): ReuseBlocker | undefined {
    if (!source) return ReuseBlocker.NO_SOURCE
    if (!isReplayable(source)) return ReuseBlocker.STILL_RUNNING
    if (sourceFlow && definitionsChanged(sourceFlow, currentFlow)) return ReuseBlocker.DEFINITIONS_CHANGED
    return undefined
}

/** Whether the tasks before `taskId` can come from `source`, and where its replay starts. */
export function checkReuse({source, sourceFlow, sourceGraph, currentFlow, currentGraph, taskId, utils}: ReuseContext): ReuseCheck {
    const blocker = checkSource({source, sourceFlow, currentFlow})
    if (blocker || !source) return {blocker: blocker ?? ReuseBlocker.NO_SOURCE}

    const start = replayStart(source, taskId, currentGraph, utils)
    if (!start) return {blocker: ReuseBlocker.TASK_DID_NOT_RUN}

    if (!sourceGraph || !currentGraph || !utils.areTasksIdenticalInGraphUntilTask(sourceGraph, currentGraph, start.fromTaskId)) {
        return {blocker: ReuseBlocker.TASKS_CHANGED}
    }
    return {plan: {source, ...start}}
}

export enum TaskMark {
    REUSED = "reused",
    RAN = "ran",
    RUNNING = "running",
    FAILED = "failed",
    SKIPPED = "skipped",
}

const NOT_RUN: string[] = [State.CREATED, State.BREAKPOINT]

/** When the runs of a task disagree, the mark listed last wins. */
const MARK_RANK = [TaskMark.SKIPPED, TaskMark.REUSED, TaskMark.RAN, TaskMark.RUNNING, TaskMark.FAILED]

function markOf(state: string, reused: boolean): TaskMark | undefined {
    if (reused) return TaskMark.REUSED
    if (State.FAILED === state) return TaskMark.FAILED
    if (State.RUNNING === state) return TaskMark.RUNNING
    if (State.SKIPPED === state) return TaskMark.SKIPPED
    return NOT_RUN.includes(state) ? undefined : TaskMark.RAN
}

/** How each task of a playground run got its result. */
export function taskMarks(execution: Pick<Execution, "taskRunList"> | undefined, reusedTaskRunIds: string[]): Map<string, TaskMark> {
    const marks = new Map<string, TaskMark>()
    for (const taskRun of execution?.taskRunList ?? []) {
        const mark = markOf(taskRun.state.current, reusedTaskRunIds.includes(taskRun.id))
        const current = marks.get(taskRun.taskId)
        if (mark && (!current || MARK_RANK.indexOf(mark) > MARK_RANK.indexOf(current))) marks.set(taskRun.taskId, mark)
    }
    return marks
}

export enum RunPosition {
    RUNNING = "running",
    BREAKPOINT = "breakpoint",
    PAUSED = "paused",
}

const POSITION_OF_STATE: Record<string, RunPosition | undefined> = {
    [State.RUNNING]: RunPosition.RUNNING,
    [State.BREAKPOINT]: RunPosition.BREAKPOINT,
    [State.PAUSED]: RunPosition.PAUSED,
}

/** The tasks a run that is not over is on: the ones running now and the ones it is suspended on, without the flowable tasks around them. */
export function runPositions(execution: Pick<Execution, "taskRunList" | "state"> | undefined): Map<string, RunPosition> {
    const positions = new Map<string, RunPosition>()
    if (!execution || State.isTerminated(execution.state.current)) return positions

    const taskRuns = execution.taskRunList ?? []
    const parents = new Set(taskRuns.map(taskRun => taskRun.parentTaskRunId))
    for (const taskRun of taskRuns) {
        const position = POSITION_OF_STATE[taskRun.state.current]
        if (position && !parents.has(taskRun.id)) positions.set(taskRun.taskId, position)
    }
    return positions
}

export interface RunSummary {
    state: string
    /** The task a run suspended on a breakpoint ended with, or the one a failed run failed at. */
    taskId?: string
    ran: number
    reused: number
}

export function runSummary(execution: Pick<Execution, "taskRunList" | "state">, reusedTaskRunIds: string[]): RunSummary {
    const marks = taskMarks(execution, reusedTaskRunIds)
    const counted = [...marks.values()]
    const state = execution.state.current
    let taskId: string | undefined
    if (state === State.BREAKPOINT) {
        taskId = (execution.taskRunList ?? [])
            .filter(taskRun => !reusedTaskRunIds.includes(taskRun.id) && State.isTerminated(taskRun.state.current))
            .sort((a, b) => (a.state.endDate ?? "").localeCompare(b.state.endDate ?? ""))
            .at(-1)?.taskId
    } else if (State.isFailed(state)) {
        taskId = failedLeaves(execution)[0]?.taskId
    }
    return {
        state,
        taskId,
        ran: counted.filter(mark => mark !== TaskMark.REUSED && mark !== TaskMark.SKIPPED).length,
        reused: counted.filter(mark => mark === TaskMark.REUSED).length,
    }
}
