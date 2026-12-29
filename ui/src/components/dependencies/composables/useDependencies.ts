import {onBeforeUnmount, onMounted, nextTick, watch, ref, computed} from "vue"
import type {Ref, ComputedRef} from "vue"
import type {RouteParams} from "vue-router"
import {useI18n} from "vue-i18n"
import type {EChartsType, ECElementEvent} from "echarts/core"
import {State, cssVar} from "@kestra-io/design-system"
import type {KsGraphNode, KsGraphEdge} from "@kestra-io/design-system"
import type {ExecutionStatusEvent} from "@kestra-io/kestra-sdk"
import {useToast} from "../../../utils/toast"
import {useCoreStore} from "../../../stores/core"
import {useFlowStore} from "../../../stores/flow"
import {useExecutionsStore} from "../../../stores/executions"
import {useNamespacesStore} from "override/stores/namespaces"
import {useMiscStore} from "override/stores/misc"
import {NODE, FLOW, EXECUTION, NAMESPACE, ASSET, nodesOf, edgesOf} from "../utils/types"
import {transformResponse} from "../utils/transform"
import {drawnElements, edgeKindToken} from "../utils/relationKind"
import {useStatusFilter} from "./useStatusFilter"
import type {AssetLifecycle, Types, Node, Element, ElementsResult} from "../utils/types"

const SSE_REOPEN_MIN_UPTIME_MS = 60_000

const NODE_BG = {
    default:  "--ks-dependencies-node-background-default",
    faded:    "--ks-dependencies-node-background-faded",
    selected: "--ks-dependencies-node-background-selected",
    hovered:  "--ks-dependencies-node-background-hovered",
    assets:   "--ks-dependencies-node-background-assets",
} as const

const NODE_BORDER = {
    default:  "--ks-dependencies-node-border-default",
    faded:    "--ks-dependencies-node-border-faded",
    selected: "--ks-dependencies-node-border-selected",
    hovered:  "--ks-dependencies-node-border-hovered",
    assets:   "--ks-dependencies-node-border-assets",
} as const

const EDGE_COLOR = {
    default:  "--ks-dependencies-edge-default",
    faded:    "--ks-dependencies-edge-faded",
    selected: "--ks-dependencies-edge-selected",
    hovered:  "--ks-dependencies-edge-hovered",
} as const

// Material Design glyphs: ECharts symbols are drawn on a canvas and cannot mount a Vue
// component, so each icon is embedded as an SVG `image://` symbol instead.
const ASSET_ICON_PATH =
    "M21,16.5C21,16.88 20.79,17.21 20.47,17.38L12.57,21.82C12.41,21.94 12.21,22 12,22C11.79,22 11.59,21.94 11.43,21.82L3.53,17.38C3.21,17.21 3,16.88 3,16.5V7.5C3,7.12 3.21,6.79 3.53,6.62L11.43,2.18C11.59,2.06 11.79,2 12,2C12.21,2 12.41,2.06 12.57,2.18L20.47,6.62C20.79,6.79 21,7.12 21,7.5V16.5M12,4.15L10.11,5.22L16,8.61L17.96,7.5L12,4.15M6.04,7.5L12,10.85L13.96,9.75L8.08,6.35L6.04,7.5M5,15.91L11,19.29V12.58L5,9.21V15.91M19,15.91V9.21L13,12.58V19.29L19,15.91Z"

// "sitemap" glyph, matching the icon DagCanvas uses for a flow node.
const FLOW_ICON_PATH =
    "M9,2V8H11V11H5C3.89,11 3,11.89 3,13V16H1V22H7V16H5V13H11V16H9V22H15V16H13V13H19V16H17V22H23V16H21V13C21,11.89 20.11,11 19,11H13V8H15V2H9Z"

/**
 * ECharts `image://` symbol for a node. Colours are baked into the SVG because ECharts
 * ignores itemStyle for image symbols; graphNodes rebuilds it on every state or theme change.
 */
function nodeSymbol(path: string, bgColor: string, borderColor: string, iconColor: string): string {
    const svg =
        "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\">" +
        `<circle cx="12" cy="12" r="11" fill="${bgColor}" stroke="${borderColor}" stroke-width="1.5"/>` +
        `<path transform="translate(12 12) scale(0.55) translate(-12 -12)" fill="${iconColor}" d="${path}"/>` +
        "</svg>"
    return `image://data:image/svg+xml;utf8,${encodeURIComponent(svg)}`
}


/** Which canvas the asset view shows. The chart only ever renders "force"; DagCanvas owns "dag". */
export type LayoutMode = "force" | "dag"

/** Tracks which ZRender instances have already had canvas-click handlers bound. */
const boundZrInstances = new WeakSet<object>()

interface KsGraphRef {
    zoomIn(): void;
    zoomOut(): void;
    fit(): void;
    exportAsImage(type: "jpeg" | "png", filename?: string): void;
    getEchartsInstance(): EChartsType | null;
}

function buildEdgeCounts(elements: Element[]): Map<string, number> {
    const counts = new Map<string, number>()
    edgesOf(elements).forEach((edge) => {
        counts.set(edge.source, (counts.get(edge.source) ?? 0) + 1)
        counts.set(edge.target, (counts.get(edge.target) ?? 0) + 1)
    })
    return counts
}

/** Symbol size grows with connectivity, capped so hubs stay readable. */
function nodeSize(id: string, edgeCounts: Map<string, number>, base = 20, scale = 2, max = 100): number {
    return Math.min(base + (edgeCounts.get(id) ?? 0) * scale, max)
}

/** Manages a KsGraph-based dependency visualization inside a Vue component. */
export function useDependencies(
    graphRef: Ref<KsGraphRef | null>,
    subtype: Types = FLOW,
    initialNodeID: string,
    params: RouteParams,
    fetchAssetDependencies?: () => Promise<ElementsResult>,
    /** Field the graph is grouped by; returns undefined for nodes it says nothing about. */
    groupOf: Ref<((node: Node) => string | undefined) | undefined> = ref(undefined),
    /** True only for the asset view: click-to-clear and dblclick-to-open are asset-only. */
    dagView = false,
    /** Re-fetches one node's own sub-graph, for expanding a collapsed hub; asset view only. */
    expandAssetNode?: (nodeID: string) => Promise<ElementsResult>,
    /** Every group a node belongs to; unlike `groupOf` it may be multi-valued. */
    membersOf: Ref<((node: Node) => string[]) | undefined> = ref(undefined),
) {
    const coreStore = useCoreStore()
    const flowStore = useFlowStore()
    const executionsStore = useExecutionsStore()
    const namespacesStore = useNamespacesStore()
    const miscStore = useMiscStore()

    const {t} = useI18n({useScope: "global"})
    const toast = useToast()

    const isLoading = ref(true)
    const isRendering = ref(true)

    const selectedNodeID: Ref<Node["id"] | undefined> = ref(undefined)

    const getChart = (): EChartsType | null =>
        graphRef.value?.getEchartsInstance?.() ?? null

    // chartNodes/chartEdges are frozen after the initial render, then re-frozen once with the settled
    // positions; applyStylesToChart() updates styles imperatively so ECharts never re-runs the force simulation.
    const chartNodes = ref<KsGraphNode[] | null>(null)
    const chartEdges = ref<KsGraphEdge[] | null>(null)
    /** Positions read back from ECharts once the force simulation has settled. */
    const capturedPositions = ref(new Map<string, {x: number; y: number}>())
    const chartLayout = computed(() => (capturedPositions.value.size > 0 ? "none" : "force"))
    /** Only focusNode and fitGraph write it; anything else re-asserting it would yank the viewport back. */
    const viewState = ref<{zoom: number; center?: [number, number]}>({zoom: 1})

    /** Set when a node is double-clicked, so the view can open that node's own page. */
    const openedNodeID = ref<Node["id"] | undefined>(undefined)

    /** IDs matching the side table's filters, and IDs matching an isolated group. */
    const tableFilterIDs = ref<Set<string> | null>(null)
    const isolatedIDs = ref<Set<string> | null>(null)

    /** The pinned group, owned here so a canvas click can clear the isolation and the chip state together. */
    const activeGroup = ref<string | undefined>(undefined)

    /** Restricts the graph to one group; undefined shows all of them. */
    const isolateGroup = (key?: string): void => {
        // Only undefined means "no group": the ungrouped bucket is a real group keyed by the empty string.
        if (key === undefined) { isolatedIDs.value = null; return }
        const match = nodesOf(visibleData.value)
            .filter((node) => (membersOf.value?.(node) ?? [laneOf.value?.(node.id) ?? ""]).includes(key))
            .map((node) => node.id)
        isolatedIDs.value = match.length ? new Set(match) : null
    }

    const toggleGroup = (key: string): void => {
        activeGroup.value = activeGroup.value === key ? undefined : key
        isolateGroup(activeGroup.value)
    }

    const clearGroup = (): void => {
        activeGroup.value = undefined
        isolateGroup(undefined)
    }

    // Kept apart and intersected: the table rewrites its set on every keystroke, which would
    // otherwise silently clear a group the user had isolated.
    const shownNodeIDs = computed<Set<string> | null>(() => {
        const [table, isolated] = [tableFilterIDs.value, isolatedIDs.value]
        if (!table) return isolated
        if (!isolated) return table
        return new Set([...table].filter((id) => isolated.has(id)))
    })

    const elements = ref<ElementsResult>({data: [], count: 0})
    const {shownStatuses, statusFilterOptions, visibleData, showDefaultStatuses, knownStatuses, showAddedStatuses} =
        useStatusFilter(() => elements.value.data, initialNodeID, () => onShownStatusesChange())
    const graphTruncated = computed(() => elements.value.truncated ?? false)
    const expandingNodeID = ref<string | undefined>(undefined)

    /** Node ids to their group, when a grouping field is selected. */
    const laneOf = computed(() => {
        const accessor = groupOf.value
        if (!accessor) return undefined

        const byID = new Map(nodesOf(visibleData.value).map((node) => [node.id, accessor(node)]))
        return (id: string) => byID.get(id)
    })

    function neighborIDs(anchorID: string | undefined): Set<string> {
        if (!anchorID) return new Set()
        const neighbors = new Set<string>([anchorID])
        edgesOf(visibleData.value).forEach((edge) => {
            if (edge.source === anchorID || edge.target === anchorID) {
                neighbors.add(edge.source)
                neighbors.add(edge.target)
            }
        })
        return neighbors
    }

    function connectedEdgeIDs(anchorID: string | undefined): Set<string> {
        if (!anchorID) return new Set()
        const ids = new Set<string>()
        edgesOf(visibleData.value).forEach((edge) => {
            if (edge.source === anchorID || edge.target === anchorID) ids.add(edge.id)
        })
        return ids
    }

    /** Set of node IDs connected to the selected node (includes the selected node itself). */
    const selectedNeighborIDs: ComputedRef<Set<string>> = computed(() => neighborIDs(selectedNodeID.value))

    /** Set of edge IDs connected to the selected node. */
    const selectedEdgeIDs: ComputedRef<Set<string>> = computed(() => connectedEdgeIDs(selectedNodeID.value))

    // Hover highlighting is ECharts' own emphasis.focus:"adjacency"; blur.itemStyle mirrors the
    // base style so selection colours survive while another node is hovered.
    const graphNodes: ComputedRef<KsGraphNode[]> = computed(() => {
        void miscStore.theme // recompute cssVar calls when theme switches
        const edgeCounts   = buildEdgeCounts(visibleData.value)
        const hasSelection = selectedNodeID.value !== undefined
        const hasFilter    = shownNodeIDs.value !== null
        const iconColor = cssVar("--ks-text-primary")

        return nodesOf(visibleData.value)
            .map((node) => {
                const isSelected = node.id === selectedNodeID.value
                const isNeighbor = hasSelection && selectedNeighborIDs.value.has(node.id) && !isSelected
                const isFaded    = hasSelection && !isSelected && !isNeighbor
                const isDimmed   = hasFilter && !shownNodeIDs.value!.has(node.id)
                const isAsset    = node.metadata.subtype === ASSET
                const lifecycle  = isAsset ? (node.metadata as {lifecycle?: AssetLifecycle}).lifecycle : undefined

                const execState  = subtype === EXECUTION
                    ? (node.metadata as {state?: string}).state
                    : undefined
                const execColor  = execState ? State.getStateColor(execState) : undefined

                let bgColor: string
                let borderColor: string
                let opacity = 1

                if (isDimmed) {
                    bgColor     = cssVar(NODE_BG.faded)
                    borderColor = cssVar(NODE_BORDER.faded)
                    opacity     = 0.25
                } else if (isSelected || isNeighbor) {
                    bgColor     = execColor ?? cssVar(NODE_BG.selected)
                    borderColor = execColor ?? cssVar(NODE_BORDER.selected)
                } else if (isFaded) {
                    // Selection is a focus inside the filter's scope, so an in-scope node keeps its colour and only softens.
                    const inScope = hasFilter && shownNodeIDs.value!.has(node.id)
                    const scopeBG = isAsset ? NODE_BG.assets : NODE_BG.default
                    const scopeBorder = isAsset ? NODE_BORDER.assets : NODE_BORDER.default

                    bgColor     = inScope ? (execColor ?? cssVar(scopeBG)) : cssVar(NODE_BG.faded)
                    borderColor = inScope ? (execColor ?? cssVar(scopeBorder)) : cssVar(NODE_BORDER.faded)
                    opacity     = 0.75
                } else if (lifecycle?.retired) {
                    bgColor     = cssVar(NODE_BG.faded)
                    borderColor = cssVar(NODE_BORDER.faded)
                } else if (isAsset) {
                    bgColor     = execColor ?? cssVar(NODE_BG.assets)
                    borderColor = execColor ?? cssVar(NODE_BORDER.assets)
                } else {
                    bgColor     = execColor ?? cssVar(NODE_BG.default)
                    borderColor = execColor ?? cssVar(NODE_BORDER.default)
                }

                const baseItemStyle = {color: bgColor, borderColor, borderWidth: 2, opacity}
                const labelColor    = cssVar("--ks-text-primary", isDimmed ? 0.35 : isFaded ? 0.75 : undefined)

                return {
                    id:         node.id,
                    name:       node.id,
                    symbolSize: nodeSize(node.id, edgeCounts),
                    ...(isAsset || dagView ? {symbol: nodeSymbol(isAsset ? ASSET_ICON_PATH : FLOW_ICON_PATH, bgColor, borderColor, iconColor)} : {}),
                    itemStyle:  baseItemStyle,
                    emphasis: {
                        itemStyle: {
                            color:       cssVar(NODE_BG.hovered),
                            borderColor: cssVar(NODE_BORDER.hovered),
                            borderWidth: 2,
                            opacity:     1,
                        },
                        label: {show: true, color: cssVar("--ks-text-primary")},
                    },
                    blur: {
                        itemStyle: baseItemStyle,
                        label:     {color: cssVar("--ks-text-primary")},
                    },
                    // Asset ids are long, so the asset graph reveals labels on hover only.
                    label: {
                        show:            subtype !== ASSET,
                        formatter:       lifecycle ? `${node.flow}\n${lifecycle.label}` : node.flow,
                        position:        "bottom",
                        color:           labelColor,
                        fontSize:        10,
                        textBorderWidth: 0,
                    },
                }
            })
    })

    const graphEdges: ComputedRef<KsGraphEdge[]> = computed(() => {
        void miscStore.theme // recompute cssVar calls when theme switches
        const hasSelection = selectedNodeID.value !== undefined
        const hasFilter    = shownNodeIDs.value !== null

        // For EXECUTION subtype, selected edges take the selected node's state color.
        const selectedState = subtype === EXECUTION
            ? (nodesOf(visibleData.value).find((node) => node.id === selectedNodeID.value)?.metadata as {state?: string} | undefined)?.state
            : undefined
        const selectedColor = selectedState ? State.getStateColor(selectedState) : undefined

        return edgesOf(visibleData.value)
            .map((edge) => {
                const isSelected   = selectedEdgeIDs.value.has(edge.id)
                const isFaded      = hasSelection && !isSelected
                const isEdgeDimmed = hasFilter &&
                    (!shownNodeIDs.value!.has(edge.source) || !shownNodeIDs.value!.has(edge.target))
                const execColor    = isSelected ? selectedColor : undefined

                let color: string
                let opacity = 1

                if (isEdgeDimmed) {
                    color   = cssVar(EDGE_COLOR.faded)
                    opacity = 0.1
                } else if (isSelected) {
                    color   = execColor ?? cssVar(edgeKindToken(edge.kind) ?? EDGE_COLOR.selected)
                } else if (isFaded) {
                    color   = cssVar(EDGE_COLOR.faded)
                    opacity = 0.35
                } else {
                    color   = cssVar(edgeKindToken(edge.kind) ?? EDGE_COLOR.default)
                }

                const baseLineStyle = {
                    color,
                    opacity,
                    type:  isSelected ? "dashed" : "solid",
                    width: isSelected ? 2 : 1,
                }

                return {
                    source:    edge.source,
                    target:    edge.target,
                    // Undirected (RELATED) edges draw no arrowhead; every other kind keeps the series default.
                    symbol:    edge.directed === false ? ["none", "none"] : ["none", "arrow"],
                    lineStyle: baseLineStyle,
                    emphasis:  {lineStyle: {color: cssVar(EDGE_COLOR.hovered), opacity: 1, type: "solid", width: 2}},
                    blur:      {lineStyle: baseLineStyle},
                }
            })
    })

    /** Mirrors a hover in the side table onto the canvas, and clears it when it leaves. */
    const highlightNode = (id?: Node["id"]): void => {
        const chart = getChart()
        if (!chart) return
        chart.dispatchAction({type: "downplay", seriesIndex: 0})
        if (id) chart.dispatchAction({type: "highlight", seriesIndex: 0, name: id})
    }

    const focusNode = (id: Node["id"]): void => {
        if (!id) return
        const pos = capturedPositions.value.get(id)
        if (!pos) return
        const chart = getChart()
        if (!chart) return

        // Clear any stuck hover emphasis (mouseout may not fire when clicking a table row).
        chart.dispatchAction({type: "downplay", seriesIndex: 0})
        // `center` is in data coordinates, so this places the selected node at canvas centre.
        viewState.value = {zoom: 1.8, center: [pos.x, pos.y]}
        applyView(chart)
    }

    const selectNode = (id: Node["id"]): void => {
        if (!nodesOf(visibleData.value).some((node) => node.id === id)) return
        selectedNodeID.value = id
    }

    /** Drops both lenses together: clearing only one desyncs the chip row from what is dimmed. */
    const clearFilters = (): void => {
        tableFilterIDs.value = null
        clearGroup()
    }

    // Also re-frames: the initial auto-selection zooms in, so clearing must undo that.
    const clearSelection = (): void => {
        selectedNodeID.value = undefined
        clearFilters()
        fitGraph()
    }

    /** Camera sync for every view; only the asset view also gets bare-canvas click-to-clear. */
    const bindCanvasClicks = (): void => {
        requestAnimationFrame(() => {
            const chart = getChart()
            const zr = chart?.getZr?.()
            if (!zr || boundZrInstances.has(zr)) return
            boundZrInstances.add(zr)
            chart?.on?.("graphRoam", () => {
                const opts = chart.getOption?.()
                const series = (opts?.series as Array<{zoom?: number; center?: [number, number]}> | undefined)?.[0]
                if (series?.zoom !== undefined) viewState.value = {zoom: series.zoom, center: series.center}
            })
            if (!dagView) return
            // Bare-canvas click drops the selection, leaving the viewport untouched; double click
            // opens, the same contract as the side table.
            zr.on("click", (event: {target?: unknown}) => {
                if (!event.target) {
                    selectedNodeID.value = undefined
                    clearGroup()
                }
            })
            chart?.on?.("dblclick", (event: ECElementEvent) => {
                if (event?.dataType === "node") openedNodeID.value = (event.data as {id?: string} | undefined)?.id
            })
        })
    }

    /** Reads post-simulation positions so style-only updates can use layout:"none". */
    const capturePositions = (): void => {
        const chart = getChart()
        if (!chart) return
        try {
            // Private ECharts API: read post-simulation positions from the internal model.
            type SeriesData = {count(): number; getName(i: number): string; getItemLayout(i: number): unknown}
            type InternalChart = {getModel?(): {getSeriesByIndex?(i: number): {getData?(): SeriesData | undefined} | undefined} | undefined}
            const isInternalChart = (value: unknown): value is InternalChart => typeof value === "object" && value !== null && "getModel" in value && typeof value.getModel === "function"
            const candidate: unknown = chart
            const data = isInternalChart(candidate) ? candidate.getModel?.()?.getSeriesByIndex?.(0)?.getData?.() : undefined
            if (!data) return
            const positions = new Map<string, {x: number; y: number}>()
            for (let i = 0; i < data.count(); i++) {
                // getName(), not getId(): graph nodes are identified by `name`, which carries node.id.
                const name   = data.getName(i)
                const layout = data.getItemLayout(i) as [number, number] | {x: number; y: number} | undefined
                const x = Array.isArray(layout) ? layout[0] : layout?.x
                const y = Array.isArray(layout) ? layout[1] : layout?.y
                if (name != null && x !== undefined && y !== undefined) {
                    positions.set(String(name), {x, y})
                }
            }
            if (positions.size > 0) capturedPositions.value = positions
        } catch {
            // Internal ECharts API unavailable: style updates will skip layout:"none".
        }
    }

    const applyView = (chart: EChartsType): void => {
        chart.setOption({series: [{
            type: "graph",
            zoom: viewState.value.zoom,
            ...(viewState.value.center ? {center: viewState.value.center} : {}),
        }]}, false)
    }

    const withCapturedPositions = (nodes: KsGraphNode[]): KsGraphNode[] => nodes.map((n) => {
        const pos = capturedPositions.value.get(n.id)
        return pos ? {...n, x: pos.x, y: pos.y} : n
    })

    /** Applies the latest styles directly to ECharts with layout:"none", bypassing the frozen props. */
    const applyStylesToChart = (): void => {
        const chart = getChart()
        if (!chart) return
        bindCanvasClicks()
        const data = withCapturedPositions(graphNodes.value)
        chart.setOption({series: [{type: "graph", data, links: graphEdges.value, layout: chartLayout.value}]}, false)
    }

    watch([graphNodes, graphEdges], () => {
        if (chartNodes.value === null) return
        applyStylesToChart()
    })

    /**
     * Polls until the force layout has settled, then centres on the selected node or fits the graph.
     * Polling, not the `finished` event: ECharts renders in the same frame as our first RAF, so the
     * event fires before a listener could be attached and positions would never be captured.
     */
    const captureAndFocusWhenReady = (): void => {
        let attempts = 0
        const MAX_ATTEMPTS = 120 // About 2s at 60fps, bailing where ECharts never initialises (e.g. Storybook stubs).
        const poll = () => {
            const chart = getChart()
            if (!chart) {
                if (++attempts >= MAX_ATTEMPTS) return
                requestAnimationFrame(poll)
                return
            }
            bindCanvasClicks()
            capturePositions()
            if (capturedPositions.value.size > 0) {
                const id = selectedNodeID.value
                chartNodes.value = withCapturedPositions(graphNodes.value)
                // Switch to layout:"none" now so the one-time refit it triggers happens under
                // the initial focus below, rather than under the user's first click.
                applyStylesToChart()
                requestAnimationFrame(() => {
                    if (id && !dagView) focusNode(id)
                    else fitGraph()
                })
                return
            }
            if (++attempts >= MAX_ATTEMPTS) return
            requestAnimationFrame(poll)
        }
        requestAnimationFrame(poll)
    }

    onMounted(async () => {
        try {
            if (fetchAssetDependencies) {
                const result = await fetchAssetDependencies()
                elements.value = {data: drawnElements(result.data), count: result.count, truncated: result.truncated}
            } else if (subtype === NAMESPACE) {
                const {data} = await namespacesStore.loadDependencies({namespace: params.id as string})
                const nodes = data.nodes ?? []
                elements.value = {
                    data:  transformResponse(data, NAMESPACE),
                    count: new Set(nodes.map((r: {uid: string}) => r.uid)).size,
                }
            } else {
                const result = await flowStore.loadDependencies(
                    {
                        id:       (subtype === FLOW ? params.id : params.flowId) as string,
                        namespace: params.namespace as string,
                        subtype:  subtype === FLOW ? FLOW : EXECUTION,
                    },
                    false,
                )
                elements.value = {data: result.data ?? [], count: result.count}
            }
        } catch {
            elements.value = {data: [], count: 0}
        }

        showDefaultStatuses()

        isLoading.value   = false
        isRendering.value = false

        if (subtype !== NAMESPACE && elements.value.data.length > 0) {
            // Wait for KsGraph to receive the new nodes prop and render.
            await nextTick()
            selectNode(initialNodeID)
        }
        await nextTick()
        chartNodes.value = graphNodes.value
        chartEdges.value = graphEdges.value
        captureAndFocusWhenReady()

        if (subtype === EXECUTION) nextTick(() => openSSE())
    })

    const sse = ref()

    /** Applies a live execution-state update to its node, replacing the element so Vue picks up the change. */
    const applyExecutionUpdate = (message: ExecutionStatusEvent): void => {
        const nodeId = `${message.tenantId}_${message.namespace}_${message.flowId}`
        const idx = elements.value.data.findIndex(
            (el): el is {data: Node} => el.data.type === NODE && el.data.id === nodeId,
        )
        if (idx === -1) return

        const el = elements.value.data[idx] as {data: Node}
        const updated = {
            data: {
                ...el.data,
                metadata: {...el.data.metadata, id: message.executionId, state: message.state.current},
            },
        }
        elements.value.data.splice(idx, 1, updated)
    }

    const openSSE = () => {
        if (subtype !== EXECUTION) return
        closeSSE()
        const openedAt = Date.now()
        sse.value = executionsStore.followExecutionDependencies({id: params.id as string, expandAll: true})
        sse.value.onmessage = (event: MessageEvent) => {
            if (event?.lastEventId === "end-all") closeSSE()
            const message = JSON.parse(event.data)
            if (message.state) applyExecutionUpdate(message)
        }
        sse.value.onerror = () => {
            // Close on error: EventSource auto-reconnects unless explicitly closed, and each
            // reconnect leaks a server-side SSE connection. See kestra-io/kestra#16982.
            closeSSE()

            // The server ends a stream idle for an hour; reopening only a stream that held keeps reconnects rare.
            if (Date.now() - openedAt >= SSE_REOPEN_MIN_UPTIME_MS) {
                openSSE()
                return
            }

            coreStore.message = {
                variant: "error",
                title:   t("error"),
                content: t("something_went_wrong.loading_execution"),
            }
        }
    }

    const closeSSE = () => {
        if (!sse.value) return
        sse.value.close()
        sse.value = undefined
    }

    // No resize handling of our own: KsEchart's `autoresize` already covers window resizes and splitter drags.
    onBeforeUnmount(() => {
        if (subtype === EXECUTION) closeSSE()
    })

    const fitGraph = (): void => {
        const chart = getChart()
        const positions = capturedPositions.value
        if (!chart || positions.size === 0) { graphRef.value?.fit(); return }
        const xs = [...positions.values()].map(p => p.x)
        const ys = [...positions.values()].map(p => p.y)

        const padding = 60
        const W = chart.getWidth()  as number
        const H = chart.getHeight() as number
        const spreadX = (Math.max(...xs) - Math.min(...xs)) || 2
        const spreadY = (Math.max(...ys) - Math.min(...ys)) || 2

        const scale = Math.min(W / spreadX, H / spreadY)
        const zoom = Math.min(
            (W - padding * 2) / (scale * spreadX),
            (H - padding * 2) / (scale * spreadY),
        )
        const cx = (Math.min(...xs) + Math.max(...xs)) / 2
        const cy = (Math.min(...ys) + Math.max(...ys)) / 2
        viewState.value = {zoom, center: [cx, cy]}
        applyView(chart)
    }

    // The force view freezes its snapshot after the first render, so showing other statuses must re-freeze it.
    const onShownStatusesChange = async (): Promise<void> => {
        isolateGroup(activeGroup.value)
        if (selectedNodeID.value && !nodesOf(visibleData.value).some((node) => node.id === selectedNodeID.value)) {
            selectedNodeID.value = undefined
        }
        if (chartNodes.value === null) return
        await nextTick()
        chartNodes.value = withCapturedPositions(graphNodes.value)
        chartEdges.value = graphEdges.value
        capturedPositions.value = new Map()
        captureAndFocusWhenReady()
    }

    const expandNode = async (nodeID: string): Promise<void> => {
        if (!expandAssetNode || expandingNodeID.value) return
        expandingNodeID.value = nodeID
        try {
            const result = await expandAssetNode(nodeID)
            const statusesBefore = knownStatuses()
            const known = new Set(elements.value.data.map((el) => el.data.id))
            const fresh = drawnElements(result.data)
            const additions = fresh.filter((el) => !known.has(el.data.id))
            // Peers come back without hub metadata, so only the expanded node may be refreshed.
            const expanded = fresh.find((el) => el.data.id === nodeID)
            const refreshed = expanded
                ? elements.value.data.map((el) => (el.data.id === nodeID ? expanded : el))
                : elements.value.data

            elements.value = {
                data: [...refreshed, ...additions],
                count: elements.value.count + nodesOf(additions).length,
                truncated: elements.value.truncated,
            }

            showAddedStatuses(statusesBefore)

            // The force view freezes its snapshot after the first render, so a merge must re-freeze it.
            if (additions.length > 0 && chartNodes.value !== null) {
                await nextTick()
                chartNodes.value = withCapturedPositions(graphNodes.value)
                chartEdges.value = graphEdges.value
                capturedPositions.value = new Map()
                captureAndFocusWhenReady()
            }
        } catch {
            toast.error(t("dependency.dag.hub.expand_failed"))
        } finally {
            expandingNodeID.value = undefined
        }
    }

    return {
        /** The statuses of the graph's assets, and the ones it shows. */
        statusFilterOptions,
        shownStatuses,
        /** Returns the Element[] the graph and the Table show, without the assets of a hidden status. */
        getElements: () => visibleData.value,
        /** Live computed nodes and edges, reflecting selection, filter and theme changes. */
        graphNodes,
        graphEdges,
        /** Frozen snapshots for KsGraph props, set after the initial render and again with the settled positions. */
        chartNodes,
        chartEdges,
        /** KsGraph layout: "force" until the positions settle, then "none" for good. */
        chartLayout,
        /** Intersection of the table filter and any isolated group; dims everything outside it. */
        shownNodeIDs,
        /** Drops the table filter and any pinned group together. */
        clearFilters,
        /** Fades every node outside one group, without pinning it. */
        isolateGroup,
        /** Pins or unpins a group; the chip row reads activeGroup for its active state. */
        toggleGroup,
        clearGroup,
        activeGroup,
        isLoading,
        isRendering,
        selectedNodeID,
        selectNode,
        /** Highlights a node from outside the canvas, e.g. hovering the side table. */
        highlightNode,
        /** Last node double-clicked on the canvas, for the view to navigate to. */
        openedNodeID,
        /** Called from the KsGraph @node-click event. */
        handleNodeClick: (node: KsGraphNode) => {
            selectNode(node.id as string)
        },
        expandNode,
        expandingNodeID,
        graphTruncated,
        handlers: {
            zoomIn:        () => graphRef.value?.zoomIn(),
            zoomOut:       () => graphRef.value?.zoomOut(),
            clearSelection,
            fit: fitGraph,
            highlightShown: (nodeIDs: string[]) => {
                const allNodeCount = nodesOf(visibleData.value).length
                tableFilterIDs.value = nodeIDs.length >= allNodeCount ? null : new Set(nodeIDs)
            },
            exportAsImage: (type: "jpeg" | "png", nodeID?: string) => {
                const ts       = new Date().toISOString().slice(0, 19).replace(/:/g, "-")
                const filename = `dependencies-${nodeID ? `${nodeID}-` : ""}${ts}.${type}`
                graphRef.value?.exportAsImage(type, filename)
            },
        },
    }
}
