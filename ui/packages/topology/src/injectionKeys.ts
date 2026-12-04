import type {ComputedRef, InjectionKey} from "vue"
import type {GraphExecution} from "./utils/vueFlowUtils"
import type {LodLevel} from "./utils/constants"
import type {LoopLaneData} from "./utils/loopOutcome"
import type {TaskDiffStatus} from "./utils/flowDiff"

export const EXECUTION_INJECTION_KEY = Symbol("execution-injection-key") as InjectionKey<ComputedRef<GraphExecution | undefined>>
export const SUBFLOWS_EXECUTIONS_INJECTION_KEY = Symbol("subflows-executions-injection-key") as InjectionKey<ComputedRef<Record<string, GraphExecution>>>
export const LOD_INJECTION_KEY = Symbol("lod-injection-key") as InjectionKey<ComputedRef<LodLevel>>
export const PILL_ZOOM_COMPENSATION_INJECTION_KEY = Symbol("pill-zoom-compensation-injection-key") as InjectionKey<ComputedRef<number>>
export const VALIDATION_ISSUES_INJECTION_KEY = Symbol("validation-issues-injection-key") as InjectionKey<ComputedRef<Map<string, string[]>>>
export const FOCUSED_TASK_INJECTION_KEY = Symbol("focused-task-injection-key") as InjectionKey<ComputedRef<string | undefined>>
export const DROP_EDGE_INJECTION_KEY = Symbol("drop-edge-injection-key") as InjectionKey<ComputedRef<string | undefined>>
export const DRAGGING_NODE_INJECTION_KEY = Symbol("dragging-node-injection-key") as InjectionKey<ComputedRef<boolean>>
export const CANVAS_HOVERED_INJECTION_KEY = Symbol("canvas-hovered-injection-key") as InjectionKey<ComputedRef<boolean>>
export const LOOP_LANES_INJECTION_KEY = Symbol("loop-lanes-injection-key") as InjectionKey<ComputedRef<Record<string, LoopLaneData>>>
export const ARTIFACT_COUNTS_INJECTION_KEY = Symbol("artifact-counts-injection-key") as InjectionKey<ComputedRef<Record<string, number>>>

export interface TracedPath {
    hoveredUid?: string;
    linkedUids: ReadonlySet<string>;
}
export const TRACED_PATH_INJECTION_KEY = Symbol("traced-path-injection-key") as InjectionKey<ComputedRef<TracedPath>>

export interface DiffContext {
    statusByUid: Map<string, TaskDiffStatus>;
    selectedUid?: string;
    select: (uid: string) => void;
}
export const DIFF_INJECTION_KEY = Symbol("diff-injection-key") as InjectionKey<ComputedRef<DiffContext | undefined>>
