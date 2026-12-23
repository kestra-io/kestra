<template>
    <div
        ref="root"
        class="canvas"
        :style="{
            '--ks-dag-card-width': `${DAG_CARD.width}px`,
            '--ks-dag-card-height': `${cardHeight}px`,
        }"
    >
        <VueFlow
            id="asset-dag"
            :proOptions="{hideAttribution: true}"
            :nodes="vfNodes"
            :edges="vfEdges"
            :nodesDraggable="false"
            :nodesConnectable="false"
            :elementsSelectable="false"
            :elevateNodesOnSelect="false"
            :elevateEdgesOnSelect="false"
            :onlyRenderVisibleElements="!exporting"
            :minZoom="MIN_ZOOM"
            :maxZoom="1.5"
            @nodeClick="({node}) => emit('select', node.id)"
            @nodeDoubleClick="({node}) => emit('open', node.id)"
            @nodeMouseEnter="({node}) => emit('hover', node.id)"
            @nodeMouseLeave="emit('hover', undefined)"
            @paneClick="emit('pane-click')"
        >
            <Background
                :color="backgroundColor"
                :gap="GRAPH_BACKGROUND.gap"
                :size="GRAPH_BACKGROUND.size"
            />

            <template #edge-routed="edgeProps">
                <RoutedEdge
                    :data="edgeProps.data"
                    :markerEnd="edgeProps.markerEnd"
                    :style="edgeProps.style"
                />
            </template>

            <template #node-asset="nodeProps">
                <AssetNode
                    :id="nodeProps.id"
                    :data="nodeProps.data"
                />
            </template>
        </VueFlow>
    </div>
</template>

<script setup lang="ts">
    import {computed, nextTick, provide, ref, useTemplateRef, watch} from "vue"
    import {useResizeObserver} from "@vueuse/core"
    import {Background, Position, setupVueFlow, useVueFlowStore, VueFlow} from "@xyflow/vue"
    import {GRAPH_BACKGROUND, MIN_ZOOM, untilNodesMeasured, useScreenshot} from "@kestra-io/topology"
    import {cssVar} from "@kestra-io/design-system"
    import {useTheme} from "../../../../composables/useTheme"
    import AssetNode from "./AssetNode.vue"
    import {useFederatedModule} from "../../../../remoteComponents/useFederatedModule"
    import {routeDag} from "../../utils/dagRouting"
    import RoutedEdge from "./RoutedEdge.vue"
    import {computeTrace, extendTraceWithDirectEdges, traceEdgeKey} from "../../utils/dagTrace"
    import {DAG_CARD, DAG_SELECTED, DAG_HOVERED, DAG_TRACED, DAG_SHOWN, DAG_CARD_FOOTER} from "../../utils/dagConstants"
    import {ASSET, nodesOf, edgesOf} from "../../utils/types"
    import type {AssetLifecycle, Element} from "../../utils/types"
    import {isLineageEdge} from "../../utils/relationKind"
    import {dagEdgeStyle} from "../../utils/dagEdge"
    import {cardName} from "../../utils/cardName"

    const props = defineProps<{
        elements: Element[];
        selected?: string;
        hovered?: string;
        priorityOf?: (id: string) => number;
        shown?: Set<string> | null;
    }>()

    const emit = defineEmits<{
        select: [id: string];
        open: [id: string];
        hover: [id: string | undefined];
        "pane-click": [];
    }>()

    const {fitBounds, zoomIn, zoomOut, viewport, getNodes, getInternalNode} = setupVueFlow({id: "asset-dag"})
    const vueFlowState = useVueFlowStore()
    const theme = useTheme()
    const {capture} = useScreenshot()

    // cssVar reads the computed value, so the token has to be re-read when the theme flips.
    const backgroundColor = computed(() => {
        void theme.value
        return cssVar(GRAPH_BACKGROUND.color)
    })

    const nodes = computed(() => nodesOf(props.elements))

    // Plugins ship the footer of their assets' cards as an artifact, resolved by the task type that produced the asset.
    const {RemoteComponent: CardFooter, taskAdditionalInfoRemote, resolveRemoteComponent, hasResolvedComponent} = useFederatedModule("asset-card-footer")

    const producers = computed(() => [...new Set(nodes.value.flatMap((node) => {
        const producer = node.metadata.subtype === ASSET ? node.metadata.producer : undefined
        return producer ? [producer] : []
    }))].sort())

    watch(producers, (types) => resolveRemoteComponent(types.map((cls) => ({cls, version: undefined}))), {immediate: true})

    // One height for the whole graph, so rows stay aligned: only graphs holding an asset with a footer pay for the extra room.
    const cardHeight = computed(() => DAG_CARD.height + Math.max(0, ...producers.value
        .filter(hasResolvedComponent)
        .map((producer) => taskAdditionalInfoRemote.value[producer]?.footerHeight ?? 0)))

    const edges = computed(() => {
        const known = new Set(nodes.value.map((node) => node.id))
        return edgesOf(props.elements).filter((edge) => known.has(edge.source) && known.has(edge.target))
    })

    const flowNodeIDs = computed(() => new Set(
        nodes.value.filter((node) => node.metadata.subtype !== ASSET).map((node) => node.id),
    ))

    // PART_OF and RELATED are not data-flow steps, so ranking the DAG through them misplaces assets.
    const lineageEdges = computed(() => edges.value.filter((edge) => isLineageEdge(edge.kind)))

    const routing = computed(() => {
        const produced = new Set(lineageEdges.value.map((edge) => edge.source))

        return routeDag(
            nodes.value.map((node) => node.id),
            edges.value.map(({id, source, target, kind}) => ({id, source, target, kind})),
            {
                width: DAG_CARD.width,
                height: cardHeight.value,
                columnGap: DAG_CARD.width + 48,
                rowGap: cardHeight.value + 32,
                priority: props.priorityOf,
                ownColumn: (id) => flowNodeIDs.value.has(id) && produced.has(id),
            },
        )
    })

    const layout = computed(() => routing.value.positions)

    const vfNodes = computed(() => nodes.value.flatMap((node) => {
        const position = layout.value.get(node.id)
        if (!position) {
            return []
        }

        const metadata = node.metadata as {
            assetType?: string;
            producer?: string;
            assetMetadata?: Record<string, unknown>;
            status?: string;
            updated?: string;
            displayName?: string;
            lifecycle?: AssetLifecycle;
        }
        const isAsset = node.metadata.subtype === ASSET
        const label = node.flow || node.id

        return [{
            id: node.id,
            type: "asset",
            position: {
                x: position.x - DAG_CARD.width / 2,
                y: position.y - cardHeight.value / 2,
            },
            sourcePosition: Position.Right,
            targetPosition: Position.Left,
            data: {
                name: cardName(label, metadata.displayName),
                iconCls: isAsset ? (metadata.producer ?? metadata.assetType) : undefined,
                isFlow: !isAsset,
                assetType: isAsset ? metadata.assetType : undefined,
                producer: isAsset ? metadata.producer : undefined,
                metadata: isAsset ? (metadata.assetMetadata ?? {}) : {},
                status: isAsset ? (metadata.status ?? "unknown") : "unknown",
                updated: metadata.updated,
                lifecycle: isAsset ? metadata.lifecycle : undefined,
            },
        }]
    }))

    const focusID = computed(() => props.hovered ?? props.selected)

    // The trace stays lineage-only; direct PART_OF/RELATED neighbours are folded in one hop afterwards.
    const trace = computed(() => extendTraceWithDirectEdges(
        computeTrace(lineageEdges.value, focusID.value, (id) => flowNodeIDs.value.has(id)),
        edges.value,
        focusID.value,
        isLineageEdge,
    ))

    const vfEdges = computed(() => {
        void theme.value
        const lit = trace.value
        const positions = layout.value

        return edges.value.map((edge) => {
            const onPath = lit?.edges.has(traceEdgeKey(edge.source, edge.target)) ?? false
            const outsideFilter = props.shown
                ? !props.shown.has(edge.source) || !props.shown.has(edge.target)
                : false
            const source = positions.get(edge.source)
            const target = positions.get(edge.target)
            // Column order is arbitrary for PART_OF/RELATED, so only lineage edges can run backwards.
            const backwards = isLineageEdge(edge.kind) && !!source && !!target && source.x > target.x
            const styled = dagEdgeStyle(edge, {onPath, dimmed: outsideFilter || (!!lit && !onPath), backwards}, cssVar)

            const points = routing.value.routes.get(edge.id)

            return {
                id: edge.id,
                source: edge.source,
                target: edge.target,
                ...(points ? {type: "routed", data: {points}} : {type: "smoothstep"}),
                // Edges sharing a trunk overlap, so a traced edge is drawn over the dimmed ones it shares it with.
                zIndex: onPath ? 1 : 0,
                ...styled,
            }
        })
    })

    provide(DAG_SELECTED, computed(() => props.selected))
    provide(DAG_HOVERED, computed(() => props.hovered))
    provide(DAG_TRACED, computed(() => trace.value?.nodes ?? null))
    provide(DAG_SHOWN, computed(() => props.shown ?? null))
    provide(DAG_CARD_FOOTER, CardFooter)

    const bounds = computed(() => {
        const positions = vfNodes.value.map(({position}) => position)
        if (!positions.length) {
            return null
        }

        const xs = positions.map(({x}) => x)
        const ys = positions.map(({y}) => y)
        const x = Math.min(...xs)
        const y = Math.min(...ys)

        return {
            x,
            y,
            width: Math.max(...xs) - x + DAG_CARD.width,
            height: Math.max(...ys) - y + cardHeight.value,
        }
    })

    let lastAppliedView: {x: number; y: number; zoom: number} | null = null

    /**
     * fitBounds, not fitView: fitView needs every node measured, and `onlyRenderVisibleElements`
     * guarantees they never all are. Reading the viewport back marks the camera as ours to refit;
     * once it differs the user has moved it and it is theirs.
     */
    const applyFit = (): void => {
        if (bounds.value) {
            fitBounds(bounds.value)
        }
        lastAppliedView = {...viewport.value}
    }

    const ownsViewport = (): boolean => {
        if (!lastAppliedView) {
            return true
        }
        const {x, y, zoom} = viewport.value
        return Math.abs(x - lastAppliedView.x) < 1
            && Math.abs(y - lastAppliedView.y) < 1
            && Math.abs(zoom - lastAppliedView.zoom) < 0.001
    }

    const refitIfOwned = (): void => {
        if (bounds.value && ownsViewport()) {
            applyFit()
        }
    }

    watch(
        () => (bounds.value ? [bounds.value.x, bounds.value.y, bounds.value.width, bounds.value.height].map(Math.round).join(":") : ""),
        () => requestAnimationFrame(refitIfOwned),
        {immediate: true},
    )

    const root = useTemplateRef<HTMLElement>("root")
    useResizeObserver(root, refitIfOwned)

    const exporting = ref(false)

    defineExpose({
        zoomIn: () => zoomIn(),
        zoomOut: () => zoomOut(),
        fit: applyFit,
        /**
         * `onlyRenderVisibleElements` culls off-screen cards from the DOM, and an export covers
         * the whole graph: render every card for its duration, then capture the graph's bounds.
         */
        exportAsImage: async (type: "jpeg" | "png", fileName?: string): Promise<void> => {
            const vueFlowEl = vueFlowState.vueFlowRef
            if (!vueFlowEl || !bounds.value) {
                return
            }

            exporting.value = true
            try {
                await nextTick()
                await untilNodesMeasured(() => getNodes.value.map((node) => getInternalNode(node.id) ?? node))
                await capture(vueFlowEl, {type, fileName, bounds: bounds.value, shouldDownload: true})
            } finally {
                exporting.value = false
            }
        },
    })
</script>

<style scoped>
    .canvas {
        width: 100%;
        height: 100%;
        min-height: 0;
    }
</style>
