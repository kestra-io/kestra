<template>
    <div ref="shell" class="topology-shell ks-topology">
        <FlowSummaryChip
            v-if="flowId && !isReadOnly && isAllowedEdit"
            class="topology-flow-bar"
            :flowId="flowId"
            :namespace="namespace"
            :description="flowDescription"
            :labels="flowLabels"
            @editFlow="emit(EVENTS.EDIT_FLOW)"
        />

        <VueFlow
            :id="id"
            :class="{'topology-tracing-path': tracedPath.linkedUids.size > 0}"
            :proOptions="{hideAttribution: true}"
            @mouseenter="canvasHovered = true"
            @mouseleave="canvasHovered = false"
            :defaultMarkerColor="cssVariable('--ks-topology-dash')"
            :minZoom="MIN_ZOOM"
            :defaultViewport="defaultViewport"
            :nodesDraggable="false"
            :nodesConnectable="false"
            :elevateNodesOnSelect="false"
            :elevateEdgesOnSelect="false"
        >
            <Background :color="cssVariable(GRAPH_BACKGROUND.color)" :gap="GRAPH_BACKGROUND.gap" :size="GRAPH_BACKGROUND.size" />

            <template #node-cluster="clusterProps">
                <ClusterNode
                    v-bind="clusterProps"
                    :data="slotData(clusterProps.data)"
                    :icons="icons"
                    :loadIcon="loadIcon"
                    :replayEnabled="replayEnabled"
                    @collapse="collapseCluster($event, true)"
                    @addTrigger="emit(EVENTS.ADD_TRIGGER)"
                    @edit="emit(EVENTS.EDIT, $event)"
                    @delete="emit(EVENTS.DELETE, $event)"
                    @duplicate="emit(EVENTS.DUPLICATE, $event)"
                    @show-description="emit(EVENTS.SHOW_DESCRIPTION, $event)"
                    @show-condition="emit(EVENTS.SHOW_CONDITION, $event)"
                    @show-logs="emit(EVENTS.SHOW_LOGS, $event)"
                    @show-outputs="emit(EVENTS.SHOW_OUTPUTS, $event)"
                    @replay-task="emit(EVENTS.REPLAY_TASK, $event)"
                    @add-error="emit('on-add-flowable-error', $event)"
                    @loop-step="emit(EVENTS.LOOP_STEP, $event)"
                    @loop-scope-failed="emit(EVENTS.LOOP_SCOPE_FAILED, $event)"
                >
                    <template #taskActions="taskActionProps">
                        <slot name="taskActions" v-bind="{...clusterProps, ...taskActionProps}" />
                    </template>
                    <template #loopScope="loopScopeProps">
                        <slot name="loopScope" v-bind="loopScopeProps" />
                    </template>
                </ClusterNode>
            </template>

            <template #node-dot="dotProps">
                <DotNode
                    v-bind="dotProps"
                    :data="slotData(dotProps.data)"
                />
            </template>

            <template #node-task="taskProps">
                <TaskNode
                    v-bind="taskProps"
                    :data="slotData(taskProps.data)"
                    :icons="icons"
                    :loadIcon="loadIcon"
                    :playgroundEnabled="playgroundEnabled"
                    :playgroundReadyToStart="playgroundReadyToStart"
                    :replayEnabled="replayEnabled"
                    :customActions="customActions"
                    :showDetails="showDetails"
                    @edit="emit(EVENTS.EDIT, $event)"
                    @delete="emit(EVENTS.DELETE, $event)"
                    @duplicate="emit(EVENTS.DUPLICATE, $event)"
                    @run-task="emit(EVENTS.RUN_TASK, $event)"
                    @expand="expand($event)"
                    @open-link="emit(EVENTS.OPEN_LINK, $event)"
                    @show-logs="emit(EVENTS.SHOW_LOGS, $event)"
                    @show-outputs="emit(EVENTS.SHOW_OUTPUTS, $event)"
                    @show-artifacts="emit(EVENTS.SHOW_ARTIFACTS, $event)"
                    @replay-task="emit(EVENTS.REPLAY_TASK, $event)"
                    @show-description="emit(EVENTS.SHOW_DESCRIPTION, $event)"
                    @show-condition="emit(EVENTS.SHOW_CONDITION, $event)"
                    @show-custom-action="emit(EVENTS.SHOW_CUSTOM_ACTION, $event)"
                    @show-details="emit(EVENTS.SHOW_DETAILS, $event)"
                    @mouseover="onMouseOver($event)"
                    @mouseleave="onMouseLeave()"
                    @cardClick="onTaskCardClick($event)"
                    @add-error="emit('on-add-flowable-error', $event)"
                    @taskDragStart="onTaskDragStart"
                    @taskDragEnd="onTaskDragEnd"
                    :dragging="draggingNodeId === taskProps.id"
                    :enableSubflowInteraction="enableSubflowInteraction"
                >
                    <template #taskActions="taskActionProps">
                        <slot name="taskActions" v-bind="{...taskProps, ...taskActionProps}" />
                    </template>
                </TaskNode>
            </template>

            <template #node-custom="taskProps">
                <BasicNode
                    v-bind="taskProps"
                    :data="slotData(taskProps.data)"
                    :icons="icons"
                    :loadIcon="loadIcon"
                />
            </template>

            <template #node-trigger="triggerProps">
                <TriggerNode
                    v-bind="triggerProps"
                    :data="slotData(triggerProps.data)"
                    :icons="icons"
                    :loadIcon="loadIcon"
                    @delete="emit(EVENTS.DELETE, $event)"
                    @edit="emit(EVENTS.EDIT, $event)"
                    @show-description="emit(EVENTS.SHOW_DESCRIPTION, $event)"
                />
            </template>

            <template #node-collapsedcluster="CollapsedProps">
                <CollapsedClusterNode
                    v-bind="CollapsedProps"
                    :data="slotData(CollapsedProps.data)"
                    :icons="icons"
                    :loadIcon="loadIcon"
                    @expand="expand($event)"
                    @edit="emit(EVENTS.EDIT, $event)"
                    @delete="emit(EVENTS.DELETE, $event)"
                    @duplicate="emit(EVENTS.DUPLICATE, $event)"
                    @show-description="emit(EVENTS.SHOW_DESCRIPTION, $event)"
                    @show-condition="emit(EVENTS.SHOW_CONDITION, $event)"
                    @show-logs="emit(EVENTS.SHOW_LOGS, $event)"
                    @show-outputs="emit(EVENTS.SHOW_OUTPUTS, $event)"
                    @replay-task="emit(EVENTS.REPLAY_TASK, $event)"
                    @add-error="emit('on-add-flowable-error', $event)"
                    @loop-step="emit(EVENTS.LOOP_STEP, $event)"
                    @loop-scope-failed="emit(EVENTS.LOOP_SCOPE_FAILED, $event)"
                >
                    <template #taskActions="taskActionProps">
                        <slot name="taskActions" v-bind="{...CollapsedProps, ...taskActionProps}" />
                    </template>
                    <template #loopScope="loopScopeProps">
                        <slot name="loopScope" v-bind="loopScopeProps" />
                    </template>
                </CollapsedClusterNode>
            </template>

            <template #edge-edge="EdgeProps">
                <EdgeNode
                    v-bind="EdgeProps"
                    @add-task="emit(EVENTS.ADD_TASK, $event)"
                    @drag-over-edge="dropEdgeId = $event"
                    @drop-task="onDropTask"
                />
            </template>

            <Panel v-if="$slots.scopeBar" position="top-left">
                <slot name="scopeBar" :setLanesCollapsed="setLanesCollapsed" :collapsedLanes="collapsed" />
            </Panel>

            <Controls :showZoom="false" :showInteractive="false" :showFitView="false">
                <KsTooltip :content="$t('topology-graph.zoom-in')" placement="right">
                    <ControlButton @click.stop="zoomIn()">
                        <Plus />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip :content="$t('topology-graph.zoom-out')" placement="right">
                    <ControlButton @click.stop="zoomOut()">
                        <Minus />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip :content="$t('topology-graph.zoom-fit')" placement="right">
                    <ControlButton @click.stop="fitGraph()">
                        <Fullscreen />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip v-if="toggleOrientationButton" :content="$t('topology-graph.graph-orientation')" placement="right">
                    <ControlButton @click.stop="emit('toggle-orientation', $event)">
                        <component :is="isHorizontal ? AlignHorizontalCenter : AlignVerticalCenter" />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip :content="$t('download')" placement="right">
                    <ControlButton @click.stop="toggleDropdown">
                        <Download />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip v-if="collapsibleLaneUids.length > 0" :content="$t('collapse all')" placement="right">
                    <ControlButton data-test="topology-collapse-all" @click.stop="collapseAll()">
                        <ArrowCollapseAll />
                    </ControlButton>
                </KsTooltip>
                <KsTooltip v-if="collapsed.size > 0" :content="$t('expand all')" placement="right">
                    <ControlButton @click.stop="uncollapseAll()">
                        <ArrowExpandAll />
                    </ControlButton>
                </KsTooltip>
                <ul v-if="isDropdownOpen" class="exporting">
                    <li @click="exportAsImage('jpeg')" class="item">
                        {{ $t("export_as", {format: "JPEG"}) }}
                    </li>
                    <li @click="exportAsImage('png')" class="item">
                        {{ $t("export_as", {format: "PNG"}) }}
                    </li>
                </ul>
            </Controls>

            <div class="node-details-layer">
                <Transition name="node-details-peek">
                    <NodeDetailsPeek
                        v-if="peek"
                        :key="peek.uid"
                        :x="peek.x"
                        :y="peek.y"
                        :width="NODE_DETAILS_PEEK.WIDTH_PX"
                        :title="peek.title"
                        :type="peek.type"
                        :ariaLabel="$t('topology-graph.task-details', {task: peek.title})"
                        @peekEnter="cancelPeekClose()"
                        @peekLeave="schedulePeekClose()"
                        @measured="peekHeight = $event"
                    >
                        <slot name="taskDetails" v-bind="peek.node" />
                    </NodeDetailsPeek>
                </Transition>
            </div>

            <Panel v-if="showsMinimap && minimapBounds" position="bottom-right">
                <TopologyMinimap
                    :items="minimapItemList"
                    :bounds="minimapBounds"
                    :stateTokens="minimapStateTokens"
                    :viewport="vueFlowStore.viewport.value"
                    :container="vueFlowState.dimensions"
                    @pan="panTo"
                />
            </Panel>
        </VueFlow>
    </div>

    <div
        v-if="dragGhost"
        class="drag-ghost ks-topology"
        :style="{transform: `translate(${dragGhost.x}px, ${dragGhost.y}px)`}"
        aria-hidden="true"
    >
        <component
            :is="taskIconComponent"
            class="drag-ghost-icon"
            :cls="dragGhost.cls"
            variable="--ks-topology-icon-color"
            :icons="icons"
            :loadIcon="loadIcon"
            onlyIcon
        />
        <span class="drag-ghost-label">{{ dragGhost.label }}</span>
    </div>
</template>

<script lang="ts" setup>
    import {computed, defineAsyncComponent, nextTick, onMounted, onUnmounted, provide, ref, shallowRef, watch} from "vue"
    import {Background, ControlButton, Controls, getNodesBounds, isEdge, isNode, Panel, setupVueFlow, useVueFlowStore, VueFlow, type Node, type Viewport} from "@xyflow/vue"
    import ClusterNode from "./nodes/ClusterNode.vue"
    import DotNode from "./nodes/DotNode.vue"
    import FlowSummaryChip from "./nodes/FlowSummaryChip.vue"
    import EdgeNode from "./nodes/EdgeNode.vue"
    import TaskNode, {type TaskType} from "./nodes/TaskNode.vue"
    import type {LaneTaskNode} from "./nodes/LaneHeader.vue"
    import type {NodeAction} from "./nodes/NodeMenu.vue"
    import type {GraphExecution, GraphTaskRun} from "./utils/vueFlowUtils"
    import TriggerNode from "./nodes/TriggerNode.vue"
    import CollapsedClusterNode from "./nodes/CollapsedClusterNode.vue"
    import Plus from "vue-material-design-icons/Plus.vue"
    import Minus from "vue-material-design-icons/Minus.vue"
    import Fullscreen from "vue-material-design-icons/Fullscreen.vue"
    import AlignHorizontalCenter from "vue-material-design-icons/AlignHorizontalCenter.vue"
    import AlignVerticalCenter from "vue-material-design-icons/AlignVerticalCenter.vue"
    import Download from "vue-material-design-icons/Download.vue"
    import ArrowExpandAll from "vue-material-design-icons/ArrowExpandAll.vue"
    import ArrowCollapseAll from "vue-material-design-icons/ArrowCollapseAll.vue"
    import {cssVar as cssVariable, State, KsTooltip, useTaskIcon, type PluginIconData, type PluginIconMap} from "@kestra-io/design-system"
    import {CLUSTER_PREFIX, GRAPH_BACKGROUND, MIN_ZOOM, MINIMAP, NODE_DETAILS_PEEK, ZOOM_LOD, pillZoomCompensation} from "./utils/constants"
    import {type CustomActionConfig, type ShowDetailsConfig, type LodLevel, EVENTS} from "./utils/constants"
    import * as VueFlowUtils from "./utils/vueFlowUtils"
    import {afterLastDot, shortPluginType} from "./utils/utils"
    import NodeDetailsPeek from "./nodes/NodeDetailsPeek.vue"
    import {placePeek, type PeekRect} from "./utils/peekPlacement"
    import {minimapItems, stateTokensByTaskId, type MinimapItem, type Point} from "./utils/minimap"
    import {untilNodesMeasured, useScreenshot} from "./composables/useScreenshot"
    import {useViewportRefit} from "./composables/useViewportRefit"
    import {useCollapsedLanesStorage} from "./composables/useCollapsedLanesStorage"
    import {ancestorLaneUids, centeredViewport, findTaskUid, firstRunningTaskId, graphBounds, isLargeGraph, isRectInView, layoutRects, startViewport, visibleRect, type Rect} from "./utils/openingView"
    import {EXECUTION_INJECTION_KEY, SUBFLOWS_EXECUTIONS_INJECTION_KEY, LOD_INJECTION_KEY, VALIDATION_ISSUES_INJECTION_KEY, FOCUSED_TASK_INJECTION_KEY, DROP_EDGE_INJECTION_KEY, DRAGGING_NODE_INJECTION_KEY, CANVAS_HOVERED_INJECTION_KEY, LOOP_LANES_INJECTION_KEY, PILL_ZOOM_COMPENSATION_INJECTION_KEY, ARTIFACT_COUNTS_INJECTION_KEY, DIFF_INJECTION_KEY, TRACED_PATH_INJECTION_KEY, type TracedPath} from "./injectionKeys"
    import type {TaskDiffStatus} from "./utils/flowDiff"
    import type {LoopLaneData} from "./utils/loopOutcome"
    import BasicNode from "./nodes/BasicNode.vue"
    import {provideGlobalConfig} from "element-plus"
    import {registerTopologyMessages} from "./i18n"

    const TopologyMinimap = defineAsyncComponent(() => import("./nodes/TopologyMinimap.vue"))

    const props = withDefaults(defineProps<{
        id: string;
        isHorizontal?: boolean;
        isReadOnly?: boolean;
        isAllowedEdit?: boolean;
        source: string;
        toggleOrientationButton?: boolean;
        flowGraph: VueFlowUtils.FlowGraph;
        flowId?: string;
        namespace?: string;
        flowDescription?: string;
        flowLabels?: [string, string][];
        expandedSubflows?: string[];
        icons?: PluginIconMap;
        // Per-class resolver for icons absent from `icons`, which only indexes the plugins
        // registered on this instance (kestra-io/kestra#18129).
        loadIcon?: (cls: string) => Promise<PluginIconData | undefined>;
        enableSubflowInteraction?: boolean;
        execution?: VueFlowUtils.GraphExecution;
        subflowsExecutions?: Record<string, VueFlowUtils.GraphExecution>;
        playgroundEnabled?: boolean;
        playgroundReadyToStart?: boolean;
        replayEnabled?: boolean;
        getNodeDimensions?: VueFlowUtils.NodeDimensionsFn;
        customActions?: Record<string, CustomActionConfig>;
        showDetails?: Record<string, ShowDetailsConfig>;
        // Bump this from the caller whenever data rendered *inside* the taskDetails slot (e.g.
        // live metrics or progress) changes but isn't itself part of `execution`/`flowGraph` — the
        // slot content is only re-evaluated when a node's graph data is regenerated.
        taskDetailsVersion?: number;
        validationIssuesByTask?: Map<string, string[]>;
        focusedTaskId?: string;
        loopLanes?: Record<string, LoopLaneData>;
        artifactCounts?: Record<string, number>;
        diffStatuses?: Map<string, TaskDiffStatus>;
        selectedNodeUid?: string;
        // For Storybook / tests only, to start the canvas pre-zoomed at a given level of detail.
        defaultViewport?: Partial<Viewport>;
        openingTaskId?: string;
        lanesStorageKey?: string;
    }>(), {
        isHorizontal: false,
        isReadOnly: true,
        isAllowedEdit: false,
        toggleOrientationButton: false,
        flowId: undefined,
        namespace: undefined,
        flowDescription: undefined,
        flowLabels: () => [],
        expandedSubflows: () => [],
        icons: () => ({}),
        loadIcon: undefined,
        execution: undefined,
        enableSubflowInteraction: true,
        playgroundEnabled: false,
        playgroundReadyToStart: false,
        replayEnabled: false,
        subflowsExecutions: () => ({}),
        getNodeDimensions: undefined,
        customActions: () => ({}),
        showDetails: () => ({}),
        taskDetailsVersion: undefined,
        validationIssuesByTask: undefined,
        focusedTaskId: undefined,
        loopLanes: undefined,
        artifactCounts: undefined,
        diffStatuses: undefined,
        selectedNodeUid: undefined,
        defaultViewport: undefined,
        openingTaskId: undefined,
        lanesStorageKey: undefined,
    })

    // The Ks* components render Element Plus markup in the `kel` namespace their styles target.
    // The Kestra UI sets it app-wide; a page without the design-system plugin gets it here.
    provideGlobalConfig({namespace: "kel"})
    registerTopologyMessages()

    const isRunning = computed(() => {
        const current = props.execution?.state?.current
        return current !== undefined && State.isRunning(current) === true
    })

    const vueFlowStore = setupVueFlow({id: props.id})
    const vueFlowState = useVueFlowStore()
    const {getNodes, getEdges, getInternalNode, onNodesInitialized, zoomIn, zoomOut, setNodes, setEdges} = vueFlowStore
    // `<VueFlow>` infers its node type from a `nodes` prop, and these nodes reach the store
    // through `setNodes`, so each slot gets `data` untyped and its component names the type.
    const slotData = <Data>(data: Record<string, unknown>) => data as Data

    const edgeReplacer = ref<Record<string, string>>({})
    const hiddenNodes = ref<string[]>([])
    const collapsed = ref(new Set<string>())
    const clusterToNode = ref<VueFlowUtils.MinimalNode[]>([])
    const {capture} = useScreenshot()

    // Driven by zoom, never by state: crossing PILL/EXPANDED only changes what a node draws
    // inside its (constant) footprint — see NODE_SIZES.TASK_HEIGHT in constants.ts.
    const lod = computed<LodLevel>(() => {
        const zoom = vueFlowStore.viewport.value.zoom
        if (zoom < ZOOM_LOD.PILL) return "pill"
        if (zoom > ZOOM_LOD.EXPANDED) return "expanded"
        return "default"
    })

    const effectiveGetNodeDimensions = computed(() =>
        VueFlowUtils.buildEffectiveGetNodeDimensions(Boolean(props.execution), props.getNodeDimensions),
    )

    const slots = defineSlots<{
        taskActions?(props: {
            variant?: string;
            task?: TaskType | LaneTaskNode["task"];
            actions: NodeAction[];
            execution?: GraphExecution;
            taskRuns: GraphTaskRun[];
            taskRun?: GraphTaskRun;
        }): unknown;
        loopScope?(props: {uid: string; lane: LoopLaneData}): unknown;
        scopeBar?(props: {setLanesCollapsed: (uids: string[], shouldCollapse: boolean) => void; collapsedLanes: Set<string>}): unknown;
        taskDetails?(props: Node): unknown;
    }>()
    const isZoomedInEnoughForPeek = computed(() => lod.value === "expanded")
    const hoveredNodeUid = ref<string | undefined>(undefined)
    const pinnedNodeUid = ref<string | undefined>(undefined)
    const peekHeight = ref(0)
    let peekOpenTimer: ReturnType<typeof setTimeout> | undefined
    let peekCloseTimer: ReturnType<typeof setTimeout> | undefined

    function cancelPeekOpen() {
        if (peekOpenTimer) clearTimeout(peekOpenTimer)
        peekOpenTimer = undefined
    }

    function cancelPeekClose() {
        if (peekCloseTimer) clearTimeout(peekCloseTimer)
        peekCloseTimer = undefined
    }

    function schedulePeekOpen(uid: string) {
        cancelPeekOpen()
        cancelPeekClose()
        const isSwapFromAnAlreadyOpenPeek = Boolean(hoveredNodeUid.value)
        if (isSwapFromAnAlreadyOpenPeek) {
            hoveredNodeUid.value = uid
            return
        }
        peekOpenTimer = setTimeout(() => (hoveredNodeUid.value = uid), NODE_DETAILS_PEEK.HOVER_INTENT_MS)
    }

    function schedulePeekClose() {
        cancelPeekOpen()
        cancelPeekClose()
        peekCloseTimer = setTimeout(() => (hoveredNodeUid.value = undefined), NODE_DETAILS_PEEK.CLOSE_GRACE_MS)
    }

    function closeHoverPeek() {
        cancelPeekOpen()
        cancelPeekClose()
        hoveredNodeUid.value = undefined
    }

    function onTaskCardClick({uid}: {uid: string}) {
        if (!isZoomedInEnoughForPeek.value) return
        cancelPeekOpen()
        cancelPeekClose()
        pinnedNodeUid.value = pinnedNodeUid.value === uid ? undefined : uid
    }

    function onPeekKeydown(event: KeyboardEvent) {
        if (event.key !== "Escape") return
        closeHoverPeek()
        pinnedNodeUid.value = undefined
    }

    provide(EXECUTION_INJECTION_KEY, computed(() => props.execution))
    provide(SUBFLOWS_EXECUTIONS_INJECTION_KEY, computed(() => props.subflowsExecutions))
    provide(LOD_INJECTION_KEY, lod)
    provide(PILL_ZOOM_COMPENSATION_INJECTION_KEY, computed(() => pillZoomCompensation(vueFlowStore.viewport.value.zoom)))
    provide(VALIDATION_ISSUES_INJECTION_KEY, computed(() => props.validationIssuesByTask ?? new Map()))
    const taskIdWearingTheFocusRing = computed(() =>
        props.focusedTaskId ?? (pinnedNodeUid.value ? afterLastDot(pinnedNodeUid.value) : undefined),
    )
    provide(FOCUSED_TASK_INJECTION_KEY, taskIdWearingTheFocusRing)
    provide(LOOP_LANES_INJECTION_KEY, computed(() => props.loopLanes ?? {}))
    provide(ARTIFACT_COUNTS_INJECTION_KEY, computed(() => props.artifactCounts ?? {}))
    provide(DIFF_INJECTION_KEY, computed(() => props.diffStatuses
        ? {
            statusByUid: props.diffStatuses,
            selectedUid: props.selectedNodeUid,
            select: (uid: string) => emit("select-node", uid),
        }
        : undefined))

    const initialViewportDone = ref(false)

    const dropEdgeId = ref<string | undefined>(undefined)
    const draggingNodeId = ref<string | undefined>(undefined)

    // Every insertion point stays invisible until its own edge is hovered, so the canvas reads as
    // if only a few places accept a task. Entering it at all now hints at all of them.
    const canvasHovered = ref(false)
    provide(CANVAS_HOVERED_INJECTION_KEY, computed(() => canvasHovered.value))

    provide(DROP_EDGE_INJECTION_KEY, computed(() => dropEdgeId.value))
    provide(DRAGGING_NODE_INJECTION_KEY, computed(() => Boolean(draggingNodeId.value)))

    const taskIconComponent = useTaskIcon()
    const dragGhost = ref<{label: string; cls?: string; x: number; y: number} | undefined>(undefined)

    function onTaskDragStart({nodeId, label, cls}: {nodeId: string; label: string; cls?: string}) {
        closeHoverPeek()
        tracedNodeUid.value = undefined
        draggingNodeId.value = nodeId
        dragGhost.value = {label, cls, x: -9999, y: -9999}
        window.addEventListener("dragover", onGhostMove)
    }

    function onGhostMove(event: DragEvent) {
        if (!dragGhost.value) return
        // A drag leaving the window reports 0,0; keeping the last real point avoids a jump home.
        if (!event.clientX && !event.clientY) return
        dragGhost.value = {...dragGhost.value, x: event.clientX, y: event.clientY}
    }

    function onTaskDragEnd() {
        dragGhost.value = undefined
        window.removeEventListener("dragover", onGhostMove)
        dropEdgeId.value = undefined
        // Cleared a tick late so the click that ends the drag does not also open the task.
        setTimeout(() => (draggingNodeId.value = undefined), 0)
    }

    function onDropTask({taskId, target}: {taskId: string; target: {refId: string}}) {
        const id = afterLastDot(taskId)
        onTaskDragEnd()
        if (!id || id === target.refId) return
        emit(EVENTS.MOVE_TASK, {taskId: id, target})
    }

    // A drag that ends outside any edge fires no drop, so the flags are cleared on the window too.
    onMounted(() => {
        window.addEventListener("dragend", onTaskDragEnd)
        window.addEventListener("blur", onTaskDragEnd)
        window.addEventListener("keydown", onPeekKeydown)
    })

    onUnmounted(() => {
        window.removeEventListener("dragend", onTaskDragEnd)
        window.removeEventListener("blur", onTaskDragEnd)
        window.removeEventListener("dragover", onGhostMove)
        window.removeEventListener("keydown", onPeekKeydown)
        cancelPeekOpen()
        cancelPeekClose()
    })

    vueFlowStore.onMoveStart(({event}) => {
        const isDragToPan = (event as {sourceEvent?: Event} | undefined)?.sourceEvent?.type === "mousedown"
        if (isDragToPan) closeHoverPeek()
    })

    vueFlowStore.onPaneClick(() => (pinnedNodeUid.value = undefined))

    const emit = defineEmits(
        [
            EVENTS.EDIT,
            EVENTS.DELETE,
            EVENTS.DUPLICATE,
            EVENTS.RUN_TASK,
            EVENTS.OPEN_LINK,
            EVENTS.SHOW_LOGS,
            EVENTS.SHOW_OUTPUTS,
            EVENTS.SHOW_ARTIFACTS,
            EVENTS.REPLAY_TASK,
            EVENTS.SHOW_DESCRIPTION,
            "on-add-flowable-error",
            EVENTS.ADD_TASK,
            EVENTS.ADD_TRIGGER,
            EVENTS.EDIT_FLOW,
            "toggle-orientation",
            "loading",
            "expand-subflow",
            EVENTS.SHOW_CONDITION,
            EVENTS.SHOW_CUSTOM_ACTION,
            EVENTS.SHOW_DETAILS,
            EVENTS.MOVE_TASK,
            EVENTS.LOOP_STEP,
            EVENTS.LOOP_SCOPE_FAILED,
            "select-node",
        ],
    )

    const openingTaskUid = () => {
        const taskId = props.openingTaskId ?? (props.playgroundEnabled ? undefined : firstRunningTaskId(props.execution))
        return taskId ? findTaskUid(taskId, props.flowGraph.nodes.map((node) => node.uid)) : undefined
    }

    onMounted(() => {
        generateGraph()
    })

    watch(() => props.flowGraph, () => {
        generateGraph()
    })

    watch(() => props.isHorizontal, () => {
        generateGraph(true)
    })

    watch([isRunning, () => Boolean(props.execution)], () => {
        generateGraph()
    })

    const shell = ref<HTMLDivElement>()
    const {fitGraph, applyView} = useViewportRefit(shell, vueFlowStore)

    let laidOutRects = new Map<string, Rect>()
    const minimapItemList = shallowRef<MinimapItem[]>([])
    const minimapBounds = shallowRef<Rect>()
    const minimapStateTokens = computed(() => stateTokensByTaskId(props.execution))
    const hasMinimap = ref(false)
    let isMinimapDecided = false
    const showsMinimap = computed(() =>
        hasMinimap.value && vueFlowState.dimensions.width >= MINIMAP.MIN_CONTAINER_WIDTH_PX,
    )

    function decideMinimap(isLarge: boolean) {
        if (isMinimapDecided) return
        isMinimapDecided = true
        hasMinimap.value = isLarge
    }

    function panTo(center: Point) {
        vueFlowStore.setCenter(center.x, center.y, {zoom: vueFlowStore.viewport.value.zoom})
    }

    function openingView() {
        const targetUid = openingTaskUid()
        return () => {
            const container = vueFlowState.dimensions
            const bounds = graphBounds(laidOutRects)
            if (!container.width || !container.height || !bounds) return vueFlowStore.fitView()
            const isLarge = isLargeGraph(bounds, container)
            decideMinimap(isLarge)
            if (!isLarge) return vueFlowStore.fitView()
            const start = startViewport(laidOutRects, bounds, container, props.isHorizontal)
            const target = targetUid ? visibleRect(targetUid, laidOutRects) : undefined
            const isTargetOffscreen = target !== undefined && !isRectInView(target, start, container)
            return vueFlowStore.setViewport(isTargetOffscreen ? centeredViewport(target, bounds, container) : start)
        }
    }

    const FOCUS_MAX_ZOOM = 1

    function focusTask(taskId: string) {
        const node = getNodes.value.find((candidate) => afterLastDot(candidate.id) === taskId)
        if (node) applyView(() => vueFlowStore.fitView({nodes: [{id: node.id}], maxZoom: FOCUS_MAX_ZOOM, duration: 300}))
    }

    defineExpose({focusTask})

    const reopenOnNodesInitialized = ref(false)
    onNodesInitialized(() => {
        if (!initialViewportDone.value) {
            initialViewportDone.value = true
            // A caller passing its own starting zoom (Storybook, tests) means fitView() would
            // immediately discard it.
            if (!props.defaultViewport) applyView(openingView())
            return
        }
        if (reopenOnNodesInitialized.value) {
            reopenOnNodesInitialized.value = false
            applyView(openingView())
        }
    })

    watch(() => props.taskDetailsVersion, () => {
        generateGraph()
    })

    const generateGraph = (shouldReopen = false) => {
        setEdges([])
        setNodes([])

        nextTick(() => {
            emit("loading", true)

            restoreStoredLanes()
            const oldCollapsed = collapsed.value
            collapsed.value = new Set<string>()
            hiddenNodes.value = []
            edgeReplacer.value = {}
            clusterToNode.value = []
            oldCollapsed.forEach(n => collapseCluster(CLUSTER_PREFIX + n, false))

            const elements = VueFlowUtils.generateGraph(
                props.id,
                props.flowId,
                props.namespace,
                props.flowGraph,
                props.source,
                hiddenNodes.value,
                props.isHorizontal,
                edgeReplacer.value,
                collapsed.value,
                clusterToNode.value,
                props.isReadOnly,
                props.isAllowedEdit,
                props.enableSubflowInteraction,
                effectiveGetNodeDimensions.value,
                isRunning.value,
            )

            if (elements) {
                laidOutRects = layoutRects(elements)
                minimapItemList.value = minimapItems(elements, laidOutRects)
                minimapBounds.value = graphBounds(laidOutRects)
                setNodes(elements.filter(isNode))
                setEdges(elements.filter(isEdge))
                if (shouldReopen) reopenOnNodesInitialized.value = true
                emit("loading", false)
            }
        })
    }

    const tracedNodeUid = ref<string | undefined>(undefined)
    const tracedPath = computed<TracedPath>(() => {
        const uid = tracedNodeUid.value
        if (!uid || !vueFlowStore.getNode(uid)) return {linkedUids: new Set()}
        const linked = VueFlowUtils.linkedElements(getNodes.value, getEdges.value, uid)
        return {hoveredUid: uid, linkedUids: new Set(linked.map((element) => element.id))}
    })
    provide(TRACED_PATH_INJECTION_KEY, tracedPath)

    const onMouseOver = (node: {uid: string}) => {
        if (draggingNodeId.value) return
        schedulePeekOpen(node.uid)
        tracedNodeUid.value = node.uid
    }

    const onMouseLeave = () => {
        schedulePeekClose()
        tracedNodeUid.value = undefined
    }

    const NODE_TYPES_THE_PEEK_MUST_NOT_COVER = new Set(["task", "custom", "trigger", "collapsedcluster"])

    const peekUid = computed(() => {
        const picked = pinnedNodeUid.value ?? hoveredNodeUid.value
        if (picked) return picked
        const focused = props.focusedTaskId
        if (!focused) return undefined
        return getNodes.value.find((n) => n.type === "task" && afterLastDot(n.id) === focused)?.id
    })

    const anchoredNode = shallowRef<Node | undefined>(undefined)

    watch([peekUid, getNodes], ([uid, nodes]) => {
        if (!uid) {
            anchoredNode.value = undefined
            return
        }
        const isGraphBeingRegenerated = nodes.length === 0
        if (isGraphBeingRegenerated) return
        anchoredNode.value = nodes.find((n) => n.id === uid && n.type === "task")
    }, {immediate: true})

    watch(isZoomedInEnoughForPeek, (canPeek) => {
        if (canPeek) return
        closeHoverPeek()
        pinnedNodeUid.value = undefined
    })

    const peek = computed(() => {
        const node = isZoomedInEnoughForPeek.value ? anchoredNode.value : undefined
        if (!node || !slots.taskDetails) return undefined

        const {x: offsetX, y: offsetY, zoom} = vueFlowStore.viewport.value
        const {width: canvasWidth, height: canvasHeight} = vueFlowState.dimensions

        const screenRect = (n: Node): PeekRect => {
            const internal = getInternalNode(n.id)
            const position = internal?.internals.positionAbsolute ?? n.position
            return {
                x: offsetX + position.x * zoom,
                y: offsetY + position.y * zoom,
                width: (internal?.measured.width ?? 0) * zoom,
                height: (internal?.measured.height ?? 0) * zoom,
            }
        }

        const placement = placePeek({
            anchor: screenRect(node),
            panel: {width: NODE_DETAILS_PEEK.WIDTH_PX, height: peekHeight.value},
            canvas: {x: 0, y: 0, width: canvasWidth, height: canvasHeight},
            isHorizontal: props.isHorizontal,
            otherRects: getNodes.value
                .filter((n) => n.id !== node.id && !n.hidden && n.type !== undefined && NODE_TYPES_THE_PEEK_MUST_NOT_COVER.has(n.type))
                .map(screenRect),
        })

        const task = (node.data as {node?: {task?: {type?: string}}} | undefined)?.node?.task
        return {uid: node.id, node, title: afterLastDot(node.id) ?? node.id, type: shortPluginType(task?.type), ...placement}
    })

    // The flow-level `errors:` lane is synthesized by the frontend, so it is absent from
    // `flowGraph.clusters` and collapsing it silently did nothing (kestra-io/kestra#19787).
    const collapsibleClusters = computed(() => VueFlowUtils.withSyntheticErrorsLane(props.flowGraph))

    const collapseCluster = (clusterUid: string, regenerate: boolean, targetNodeId?: string) => {
        const cluster = collapsibleClusters.value.find(c => c.cluster.uid.endsWith(clusterUid))
        if (!cluster) return
        const nodeId = clusterUid.replace(CLUSTER_PREFIX, "")
        
        const isRootCall = targetNodeId === undefined
        const effectiveNodeId = targetNodeId || nodeId

        if (isRootCall) {
            collapsed.value.add(nodeId)
        } else {
            hiddenNodes.value.push(nodeId)
        }

        hiddenNodes.value = hiddenNodes.value.concat(cluster.nodes)
        hiddenNodes.value = hiddenNodes.value.concat([cluster.cluster.uid] as string[])
        edgeReplacer.value = {
            ...edgeReplacer.value,
            [nodeId]: effectiveNodeId,
            [cluster.cluster.uid]: effectiveNodeId,
            ...(cluster.start ? {[cluster.start]: nodeId} : {}),
            ...(cluster.end ? {[cluster.end]: nodeId} : {}),
        }

        for (let child of cluster.nodes) {
            if (collapsibleClusters.value.some(c => c.cluster.uid === child)) {
                collapseCluster(child, false, effectiveNodeId)
            } else {
                edgeReplacer.value = {
                    ...edgeReplacer.value,
                    [child]: effectiveNodeId,
                }
            }
        }

        if (regenerate) {
            rememberLanes()
            generateGraph()
        }
    }

    const expand = (expandData: {id: string; type?: string}) => {
        const taskTypesWithSubflows = [
            "io.kestra.core.tasks.flows.Flow", "io.kestra.core.tasks.flows.Subflow", "io.kestra.plugin.core.flow.Subflow",
            "io.kestra.core.tasks.flows.ForEachItem$ForEachItemExecutable", "io.kestra.plugin.core.flow.ForEachItem$ForEachItemExecutable",
        ]
        if (expandData.type && taskTypesWithSubflows.includes(expandData.type) && !props.expandedSubflows.includes(expandData.id)) {
            emit("expand-subflow", [...props.expandedSubflows, expandData.id])
            return
        }
        edgeReplacer.value = {}
        hiddenNodes.value = []
        clusterToNode.value = []
        collapsed.value.delete(expandData.id)
        forgetLanesKeptOpen([expandData.id])

        collapsed.value.forEach(n => collapseCluster(CLUSTER_PREFIX + n, false))

        rememberLanes()
        generateGraph()
    }


    const uncollapseAll = () => {
        collapsed.value = new Set()
        lanesKeptOpenForTarget = new Set()
        hiddenNodes.value = []
        edgeReplacer.value = {}
        clusterToNode.value = []
        rememberLanes()
        generateGraph()
    }

    const outermostLaneUids = (uids: string[]) =>
        uids.filter((uid) => !uids.some((other) => other !== uid && uid.startsWith(`${other}.`)))

    const lanesStorage = useCollapsedLanesStorage(() => props.lanesStorageKey)
    let areStoredLanesRestored = false
    let lanesKeptOpenForTarget = new Set<string>()

    watch(() => props.lanesStorageKey, () => {
        lanesStorage.flush()
        areStoredLanesRestored = false
        lanesKeptOpenForTarget = new Set()
        collapsed.value = new Set()
    })

    const isLaneOrNested = (uid: string, laneUid: string) => uid === laneUid || uid.startsWith(`${laneUid}.`)

    function forgetLanesKeptOpen(laneUidsToForget: string[]) {
        lanesKeptOpenForTarget = new Set([...lanesKeptOpenForTarget].filter((uid) => !laneUidsToForget.some((laneUid) => isLaneOrNested(uid, laneUid))))
    }

    function restoreStoredLanes() {
        if (areStoredLanesRestored || !props.lanesStorageKey || !props.flowGraph.nodes.length) return
        areStoredLanesRestored = true
        const storedLanes = lanesStorage.read()
        if (!storedLanes.length) return
        const targetUid = openingTaskUid()
        const targetLanes = new Set(targetUid ? ancestorLaneUids(targetUid) : [])
        const lanes = outermostLaneUids(storedLanes)
        lanesKeptOpenForTarget = new Set(lanes.filter((uid) => targetLanes.has(uid)))
        collapsed.value = new Set(lanes.filter((uid) => !targetLanes.has(uid)))
    }

    const laneUids = computed(() => new Set(collapsibleClusters.value.map((entry) => entry.cluster.uid.replace(CLUSTER_PREFIX, ""))))

    function rememberLanes() {
        const lanes = outermostLaneUids([...collapsed.value, ...lanesKeptOpenForTarget])
        lanesStorage.write(lanes.filter((uid) => laneUids.value.has(uid)))
    }

    const collapsibleLaneUids = computed(() =>
        outermostLaneUids(
            (props.flowGraph.clusters ?? [])
                .filter((entry) => VueFlowUtils.isTrueFlowableCluster(entry.cluster))
                .map((entry) => entry.cluster.uid.replace(CLUSTER_PREFIX, "")),
        ),
    )

    const setLanesCollapsed = (uids: string[], shouldCollapse: boolean) => {
        const next = new Set(collapsed.value)
        uids.forEach((uid) => (shouldCollapse ? next.add(uid) : next.delete(uid)))
        if (!shouldCollapse) forgetLanesKeptOpen(uids)
        collapsed.value = new Set(outermostLaneUids([...next]))
        rememberLanes()
        generateGraph()
    }

    const collapseAll = () => setLanesCollapsed(collapsibleLaneUids.value, true)

    const isDropdownOpen = ref(false)
    const toggleDropdown = () => isDropdownOpen.value = !isDropdownOpen.value
    // Always the whole graph, whichever way it is laid out and wherever the viewport sits: the
    // capture covers the bounding box of every rendered node, so there is nothing to crop it to.
    async function exportAsImage(type: "jpeg" | "png") {
        const vueFlowEl = vueFlowState.vueFlowRef
        if (!vueFlowEl) {
            console.warn("Flow not found")
            return
        }

        const renderedNodes = () => getNodes.value.filter(node => !node.hidden)

        try {
            await untilNodesMeasured(renderedNodes)
            const bounds = getNodesBounds(renderedNodes(), {nodeLookup: vueFlowState.nodeLookup})
            await capture(vueFlowEl, {type, bounds, shouldDownload: true})
        } finally {
            isDropdownOpen.value = false
        }
    }
</script>

<style scoped>
    /* The graph fills what is left: the flow bar takes its own row rather than floating over the
       canvas, where it clipped the first cluster's badge at every open. */
    .topology-shell {
        display: flex;
        flex-direction: column;
        height: 100%;
        min-height: 0;
    }

    .topology-shell > :deep(.vue-flow) {
        flex: 1;
        min-height: 0;
    }

    .topology-flow-bar {
        flex-shrink: 0;
        border-width: 0 0 1px;
        border-radius: 0;
        box-shadow: none;
    }

    :deep(.unused-path) {
        opacity: 0.3;
    }

    /* vue-flow flags its own node wrapper, which is the only element that knows a node can be
       picked up and when it is being dragged. The pane sets `grab` for panning and every node
       inherits it, so a node that cannot be moved has to opt back out. */
    :deep(.vue-flow__node.draggable) {
        cursor: grab;
    }

    :deep(.vue-flow__node:not(.draggable)) {
        cursor: default;
    }

    :deep(.vue-flow__node.dragging) {
        cursor: grabbing;
        /* vue-flow writes `z-index: 1` inline on every node, so the card being dragged slides
           *under* the ones that come later in the DOM; only `!important` outranks that. It stays
           below the drop marker on purpose. */
        z-index: 5 !important;
    }

    :deep(.vue-flow__node .node-wrapper) {
        transition: transform 0.15s ease, box-shadow 0.15s ease;
    }

    :deep(.vue-flow__node.dragging .node-wrapper) {
        transform: scale(1.04);
        box-shadow: 0 0.5rem 1rem var(--ks-shadow-elevated);
    }

    @media (prefers-reduced-motion: reduce) {
        :deep(.vue-flow__node .node-wrapper) {
            transition: none;
        }

        :deep(.vue-flow__node.dragging .node-wrapper) {
            transform: none;
        }
    }

    /* Must stay a sibling of `.vue-flow__viewport`, whose transform traps node z-index (kestra-io/kestra#20642). */
    .node-details-layer {
        position: absolute;
        inset: 0;
        z-index: 5;
        pointer-events: none;
    }

    .node-details-peek-enter-active,
    .node-details-peek-leave-active {
        transition: opacity var(--ks-duration-fast) var(--ks-ease-standard);
    }

    .node-details-peek-enter-from,
    .node-details-peek-leave-to {
        opacity: 0;
    }

    @media (prefers-reduced-motion: reduce) {
        .node-details-peek-enter-active,
        .node-details-peek-leave-active {
            transition: none;
        }
    }

    .drag-ghost {
        position: fixed;
        top: 0;
        left: 0;
        z-index: 20;
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        margin: var(--ks-spacing-2) 0 0 var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        max-width: 16rem;
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-strong);
        border-radius: var(--ks-radius-base);
        box-shadow: 0 0.5rem 1rem var(--ks-shadow-elevated);
        pointer-events: none;
        rotate: -2deg;
    }

    .drag-ghost-icon {
        flex-shrink: 0;
        width: var(--ks-icon-size-lg);
        height: var(--ks-icon-size-lg);
    }

    .drag-ghost-label {
        overflow: hidden;
        white-space: nowrap;
        text-overflow: ellipsis;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-primary);
    }

    .exporting {
        position: absolute;
        bottom: 0px;
        left: 40px;
        padding: 0;
        margin: 0;
        z-index: var(--ks-z-dropdown);
        list-style-type: none;
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-default);
        box-shadow: 0 12px 12px var(--ks-shadow-elevated);
        border-radius: 5px;
        text-align:left;

        & .item {
            padding: 5px 8px;
            cursor: pointer;
            color: var(--ks-text-primary);
            font-size: var(--ks-font-size-sm);
            width: 110px;

            &:first-child{
                border-bottom: 1px solid var(--ks-border-default);
            }

            &:hover {
                background: var(--ks-btn-secondary-bg-hover);
            }
        }
    }
</style>
