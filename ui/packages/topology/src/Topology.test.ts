import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h, inject, nextTick, watch, type ComputedRef} from "vue"
import {useVueFlow, useVueFlowStore, type VueFlowInstance} from "@xyflow/vue"
import {flushPromises} from "@vue/test-utils"
import Topology from "./Topology.vue"
import {MINIMAP, NODE_DETAILS_PEEK, OPENING_VIEW, READABLE_ZOOM} from "./utils/constants"
import {TRACED_PATH_INJECTION_KEY, type TracedPath} from "./injectionKeys"
import type {FlowGraph, GraphTaskRun} from "./utils/vueFlowUtils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import * as dagre from "dagre"

vi.mock("dagre", async (importOriginal) => {
    const actual = await importOriginal<typeof import("dagre")>()
    return {...actual, layout: vi.fn(actual.layout)}
})

const EMPTY_GRAPH: FlowGraph = {nodes: [], edges: [], clusters: []}

function mountTopology(isReadOnly: boolean, isAllowedEdit: boolean) {
    return i18nMount(Topology, {
        props: {
            id: "vfid",
            source: "",
            flowGraph: EMPTY_GRAPH,
            flowId: "my_flow",
            namespace: "company.team",
            isReadOnly,
            isAllowedEdit,
        },
        global: {stubs: {VueFlow: true, Background: true, Panel: true, Controls: true, ControlButton: true}},
    })
}

describe("Topology flow bar", () => {
    // The chip is the only authoring affordance that is not behind a node, so it does not inherit
    // the gating the rest of the canvas gets from TaskNode. An execution's topology and a
    // blueprint preview both pass `flowId` while read-only.
    it.each([
        ["read-only", true, false],
        ["read-only but allowed to edit elsewhere", true, true],
        ["editable but not allowed", false, false],
    ])("renders no flow chip when %s", (_label, isReadOnly, isAllowedEdit) => {
        const wrapper = mountTopology(isReadOnly, isAllowedEdit)

        expect(wrapper.find("[data-test=\"topology-flow-chip\"]").exists()).toBe(false)
        expect(wrapper.find("[data-test=\"topology-flow-configure\"]").exists()).toBe(false)
    })

    it("renders the flow chip on an editable flow", () => {
        const wrapper = mountTopology(false, true)

        expect(wrapper.find("[data-test=\"topology-flow-chip\"]").exists()).toBe(true)
        expect(wrapper.find("[data-test=\"topology-flow-configure\"]").exists()).toBe(true)
    })
})

const FLOW_GRAPH: FlowGraph = {
    nodes: [
        {uid: "1", type: "task", task: {id: "task1", type: "io.kestra.plugin.core.log.Log", namespace: "io.kestra.tests", flowId: "flow"}},
        {uid: "2", type: "task", task: {id: "task2", type: "io.kestra.plugin.core.log.Log", namespace: "io.kestra.tests", flowId: "flow"}},
    ],
    edges: [{source: "1", target: "2"}],
    clusters: [],
}

// Topology owns its store, so a test reaches it from where `<VueFlow>` sits: inside Topology.
function vueFlowProbe({zoom, rendersContent = false}: {zoom?: number; rendersContent?: boolean} = {}) {
    const probe = {} as {vueFlow: VueFlowInstance; fitView: ReturnType<typeof vi.fn>; tracedPath: ComputedRef<TracedPath>}
    const VueFlow = defineComponent({
        setup(_, {slots}) {
            probe.vueFlow = useVueFlow()
            probe.tracedPath = inject(TRACED_PATH_INJECTION_KEY)!
            probe.fitView = vi.spyOn(probe.vueFlow, "fitView").mockResolvedValue(true)
            if (zoom !== undefined) probe.vueFlow.setState({transform: [0, 0, zoom]})
            return () => h("div", rendersContent ? slots.default?.() : undefined)
        },
    })
    return {probe, VueFlow}
}

function mountForRefit() {
    const {probe, VueFlow} = vueFlowProbe()
    const wrapper = i18nMount(Topology, {
        props: {
            id: "vfid",
            flowGraph: FLOW_GRAPH,
            source: "",
        },
        global: {stubs: {VueFlow}},
    })
    return {wrapper, ...probe}
}

async function settle() {
    await nextTick()
    await nextTick()
    await nextTick()
}

describe("Topology view refit", () => {
    it("should fit the view once on the initial render", async () => {
        const {vueFlow, fitView} = mountForRefit()
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when the graph data is refreshed", async () => {
        const {wrapper, vueFlow, fitView} = mountForRefit()
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({flowGraph: {...FLOW_GRAPH, nodes: [...FLOW_GRAPH.nodes]}})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when live task progress bumps taskDetailsVersion", async () => {
        const {wrapper, vueFlow, fitView} = mountForRefit()
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({taskDetailsVersion: 1})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when a subflow expansion reloads the graph", async () => {
        const {wrapper, vueFlow, fitView} = mountForRefit()
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({expandedSubflows: ["1"]})
        await wrapper.setProps({flowGraph: {...FLOW_GRAPH, nodes: [...FLOW_GRAPH.nodes]}})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    describe("when the panel is resized", () => {
        let resize: (width: number, height: number) => void

        beforeEach(() => {
            vi.useFakeTimers()
            vi.stubGlobal("ResizeObserver", class {
                constructor(callback: ResizeObserverCallback) {
                    resize = (width, height) => callback([{contentRect: {width, height}} as ResizeObserverEntry], this as unknown as ResizeObserver)
                }
                observe() {}
                unobserve() {}
                disconnect() {}
            })
        })

        afterEach(() => {
            vi.useRealTimers()
            vi.unstubAllGlobals()
        })

        async function mountFitted() {
            const {wrapper, vueFlow, fitView} = mountForRefit()
            await settle()
            vueFlow.emits.nodesInitialized([])
            await settle()
            resize(800, 600)
            expect(fitView).toHaveBeenCalledTimes(1)
            return {vueFlow, fitView, wrapper}
        }

        it("should refit the graph to the new size", async () => {
            const {fitView} = await mountFitted()

            resize(500, 600)
            vi.runAllTimers()

            expect(fitView).toHaveBeenCalledTimes(2)
        })

        it("should keep a focused task in view on resize instead of refitting the whole graph", async () => {
            const {fitView, wrapper} = await mountFitted(`topology-${Math.random()}`)

            await wrapper.vm.focusTask("2")
            resize(500, 600)
            vi.runAllTimers()

            expect(fitView).toHaveBeenCalledTimes(3)
            expect(fitView).toHaveBeenLastCalledWith(expect.objectContaining({nodes: [{id: "2"}]}))
        })

        it("should refit again once a layout change fits a moved view", async () => {
            const {vueFlow, fitView, wrapper} = await mountFitted()

            vueFlow.setState({transform: [120, 40, 2]})
            await wrapper.setProps({isHorizontal: true})
            await settle()
            vueFlow.emits.nodesInitialized([])
            await settle()
            resize(500, 600)
            vi.runAllTimers()

            expect(fitView).toHaveBeenCalledTimes(3)
        })
    })

    it("should refit when the orientation is toggled explicitly", async () => {
        const {wrapper, vueFlow, fitView} = mountForRefit()
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({isHorizontal: true})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(2)
    })
})

const CONTAINER = {width: 1000, height: 600}

const LARGE_FLOW_GRAPH: FlowGraph = {
    nodes: Array.from({length: 80}, (_, index) => ({
        uid: `t${index}`,
        type: "task",
        task: {id: `t${index}`, type: "io.kestra.plugin.core.log.Log"},
    })),
    edges: Array.from({length: 79}, (_, index) => ({source: `t${index}`, target: `t${index + 1}`})),
    clusters: [],
}

function taskRun(taskId: string, state: string): GraphTaskRun {
    return {id: `run-${taskId}`, taskId, state: {current: state}} as GraphTaskRun
}

describe("Topology opening view", () => {
    async function open(props: Record<string, unknown>) {
        const probe = {} as {vueFlow: VueFlowInstance; fitView: ReturnType<typeof vi.fn>; setViewport: ReturnType<typeof vi.fn>}
        const VueFlow = defineComponent({
            setup() {
                probe.vueFlow = useVueFlow()
                probe.fitView = vi.spyOn(probe.vueFlow, "fitView").mockResolvedValue(true)
                probe.setViewport = vi.spyOn(probe.vueFlow, "setViewport").mockImplementation(async (viewport) => {
                    probe.vueFlow.setState({transform: [viewport.x ?? 0, viewport.y ?? 0, viewport.zoom ?? 1]})
                    return true
                })
                Object.assign(useVueFlowStore().dimensions, CONTAINER)
                return () => h("div")
            },
        })
        const wrapper = i18nMount(Topology, {
            props: {id: "vfid", source: "", flowGraph: LARGE_FLOW_GRAPH, isHorizontal: true, ...props},
            global: {stubs: {VueFlow}},
        })
        await settle()
        probe.vueFlow.emits.nodesInitialized([])
        await settle()
        return {...probe, wrapper}
    }

    function screenCentreX(vueFlow: VueFlowInstance, uid: string) {
        const node = vueFlow.getNodes.value.find((candidate) => candidate.id === uid)!
        const {x, zoom} = vueFlow.viewport.value
        return (node.position.x + parseFloat(String((node.style as Record<string, string>).width)) / 2) * zoom + x
    }

    it("should fit a small flow as before", async () => {
        const {fitView, setViewport} = await open({flowGraph: FLOW_GRAPH})

        expect(fitView).toHaveBeenCalledTimes(1)
        expect(setViewport).not.toHaveBeenCalled()
    })

    it("should open a large flow at the readable zoom on its start", async () => {
        const {vueFlow, fitView} = await open({})

        const leftmost = Math.min(...vueFlow.getNodes.value.map((node) => node.position.x))
        expect(fitView).not.toHaveBeenCalled()
        expect(vueFlow.viewport.value.zoom).toBe(READABLE_ZOOM)
        expect(leftmost * READABLE_ZOOM + vueFlow.viewport.value.x).toBeCloseTo(OPENING_VIEW.PADDING_PX)
    })

    it("should open a large execution on its failed task", async () => {
        const {vueFlow} = await open({
            execution: {id: "e", taskRunList: [taskRun("t50", "RUNNING"), taskRun("t60", "FAILED")]},
            openingTaskId: "t60",
        })

        expect(screenCentreX(vueFlow, "t60")).toBeCloseTo(CONTAINER.width / 2)
    })

    it("should open a large execution on its running task when nothing failed", async () => {
        const {vueFlow} = await open({execution: {id: "e", taskRunList: [taskRun("t0", "SUCCESS"), taskRun("t50", "RUNNING")]}})

        expect(screenCentreX(vueFlow, "t50")).toBeCloseTo(CONTAINER.width / 2)
    })

    it("should open on the running task when the playground is only available", async () => {
        const {vueFlow} = await open({playgroundEnabled: true, execution: {id: "e", taskRunList: [taskRun("t50", "RUNNING")]}})

        expect(screenCentreX(vueFlow, "t50")).toBeCloseTo(CONTAINER.width / 2)
    })

    it("should keep the start when the target is already visible from it", async () => {
        const {vueFlow} = await open({execution: {id: "e", taskRunList: [taskRun("t1", "RUNNING")]}})

        const leftmost = Math.min(...vueFlow.getNodes.value.map((node) => node.position.x))
        expect(leftmost * READABLE_ZOOM + vueFlow.viewport.value.x).toBeCloseTo(OPENING_VIEW.PADDING_PX)
    })

    it("should not open on a running task in the playground", async () => {
        const {vueFlow} = await open({playgroundRunActive: true, execution: {id: "e", taskRunList: [taskRun("t50", "RUNNING")]}})

        const leftmost = Math.min(...vueFlow.getNodes.value.map((node) => node.position.x))
        expect(leftmost * READABLE_ZOOM + vueFlow.viewport.value.x).toBeCloseTo(OPENING_VIEW.PADDING_PX)
    })

    it("should not move the view when a running task fails while it is watched", async () => {
        const {vueFlow, setViewport, wrapper} = await open({execution: {id: "e", taskRunList: [taskRun("t50", "RUNNING")]}})
        const opened = {...vueFlow.viewport.value}

        await wrapper.setProps({
            execution: {id: "e", taskRunList: [taskRun("t50", "FAILED")]},
            openingTaskId: "t50",
            taskDetailsVersion: 1,
        })
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(setViewport).toHaveBeenCalledTimes(1)
        expect(vueFlow.viewport.value).toEqual(opened)
    })

    it("should apply the opening rule again when the orientation changes", async () => {
        const {vueFlow, setViewport, wrapper} = await open({})

        await wrapper.setProps({isHorizontal: false})
        await settle()
        vueFlow.emits.nodesInitialized([])
        await settle()

        const topmost = Math.min(...vueFlow.getNodes.value.map((node) => node.position.y))
        expect(setViewport).toHaveBeenCalledTimes(2)
        expect(topmost * READABLE_ZOOM + vueFlow.viewport.value.y).toBeCloseTo(OPENING_VIEW.PADDING_PX)
    })

    it("should keep the caller's default viewport", async () => {
        const {fitView, setViewport} = await open({defaultViewport: {x: 0, y: 0, zoom: 1}})

        expect(fitView).not.toHaveBeenCalled()
        expect(setViewport).not.toHaveBeenCalled()
    })
})

describe("Topology minimap", () => {
    async function open(props: Record<string, unknown>, container = CONTAINER) {
        const probe = {} as {vueFlow: VueFlowInstance; setCenter: ReturnType<typeof vi.fn>; dimensions: Record<string, number>}
        const VueFlow = defineComponent({
            setup(_, {slots}) {
                probe.vueFlow = useVueFlow()
                probe.dimensions = useVueFlowStore().dimensions
                vi.spyOn(probe.vueFlow, "fitView").mockResolvedValue(true)
                vi.spyOn(probe.vueFlow, "setViewport").mockImplementation(async (viewport) => {
                    probe.vueFlow.setState({transform: [viewport.x ?? 0, viewport.y ?? 0, viewport.zoom ?? 1]})
                    return true
                })
                probe.setCenter = vi.spyOn(probe.vueFlow, "setCenter").mockResolvedValue(true)
                Object.assign(probe.dimensions, container)
                return () => h("div", slots.default?.())
            },
        })
        const wrapper = i18nMount(Topology, {
            props: {id: "vfid", source: "", flowGraph: LARGE_FLOW_GRAPH, isHorizontal: true, ...props},
            global: {
                stubs: {
                    VueFlow,
                    Panel: {template: "<div><slot /></div>"},
                    Controls: true,
                    Background: true,
                },
            },
        })
        await settle()
        probe.vueFlow.emits.nodesInitialized([])
        await settle()
        await vi.dynamicImportSettled()
        await flushPromises()
        return {...probe, wrapper}
    }

    const minimap = (wrapper: Awaited<ReturnType<typeof open>>["wrapper"]) => wrapper.find("[data-test='topology-minimap']")

    it("should show the minimap on a large flow", async () => {
        const {wrapper} = await open({})

        expect(minimap(wrapper).exists()).toBe(true)
        expect(minimap(wrapper).attributes("aria-label")).toBeTruthy()
    })

    it("should not show the minimap on a flow that fits", async () => {
        const {wrapper} = await open({flowGraph: FLOW_GRAPH})

        expect(minimap(wrapper).exists()).toBe(false)
    })

    it("should not show the minimap in a narrow panel", async () => {
        const {wrapper} = await open({}, {width: MINIMAP.MIN_CONTAINER_WIDTH_PX - 1, height: 600})

        expect(minimap(wrapper).exists()).toBe(false)
    })

    it("should not show the minimap when the caller sets its own viewport", async () => {
        const {wrapper} = await open({defaultViewport: {x: 0, y: 0, zoom: 1}})

        expect(minimap(wrapper).exists()).toBe(false)
    })

    it("should keep its opening decision when the opening rule runs again", async () => {
        const {vueFlow, dimensions, wrapper} = await open({})

        Object.assign(dimensions, {width: 100000, height: 100000})
        await wrapper.setProps({isHorizontal: false})
        await settle()
        vueFlow.emits.nodesInitialized([])
        await settle()

        expect(minimap(wrapper).exists()).toBe(true)
    })

    it("should centre the view on the clicked point at the current zoom", async () => {
        const {vueFlow, setCenter, wrapper} = await open({})
        const zoom = vueFlow.viewport.value.zoom

        minimap(wrapper).element.dispatchEvent(new PointerEvent("pointerdown", {button: 0, pointerId: 1, clientX: 90, clientY: 60}))

        expect(setCenter).toHaveBeenCalledWith(expect.any(Number), expect.any(Number), {zoom})
    })
})

describe("Topology task focus", () => {
    it("should fit the view on the node of the focused task", async () => {
        const {wrapper, fitView} = mountForRefit()
        await settle()
        wrapper.vm.focusTask("2")

        expect(fitView).toHaveBeenCalledWith(expect.objectContaining({nodes: [{id: "2"}]}))
    })
})

describe("Topology details peek", () => {
    function mountWithViewportZoom(zoom: number) {
        const {probe, VueFlow} = vueFlowProbe({zoom, rendersContent: true})
        const wrapper = i18nMount(Topology, {
            props: {id: "peek", source: "", flowGraph: FLOW_GRAPH},
            slots: {taskDetails: "<div class='peek-marker'>details</div>"},
            global: {stubs: {VueFlow, Background: true, Panel: true, Controls: true, ControlButton: true}},
        })
        return {wrapper, ...probe}
    }

    const ZOOM_ABOVE_PEEK_THRESHOLD = 1.5
    const ZOOM_BELOW_PEEK_THRESHOLD = 1

    const mountWithPeek = () => mountWithViewportZoom(ZOOM_ABOVE_PEEK_THRESHOLD).wrapper

    const PEEK = "[data-test=\"node-details-peek\"]"

    it("should open the peek for a hovered task only once the hover intent delay has passed", async () => {
        vi.useFakeTimers()
        try {
            const wrapper = mountWithPeek()
            await settle()

            wrapper.vm.onMouseOver({uid: "1"})
            vi.advanceTimersByTime(NODE_DETAILS_PEEK.HOVER_INTENT_MS - 50)
            await nextTick()
            expect(wrapper.find(PEEK).exists()).toBe(false)

            vi.advanceTimersByTime(100)
            await nextTick()
            expect(wrapper.find(PEEK).exists()).toBe(true)
            expect(wrapper.find("[data-test=\"node-details-peek-title\"]").text()).toBe("1")
            expect(wrapper.find(".peek-marker").exists()).toBe(true)
        } finally {
            vi.useRealTimers()
        }
    })

    it("should close an open peek on Escape", async () => {
        vi.useFakeTimers()
        try {
            const wrapper = mountWithPeek()
            await settle()

            wrapper.vm.onMouseOver({uid: "1"})
            vi.advanceTimersByTime(NODE_DETAILS_PEEK.HOVER_INTENT_MS)
            await nextTick()
            expect(wrapper.find(PEEK).exists()).toBe(true)

            window.dispatchEvent(new KeyboardEvent("keydown", {key: "Escape"}))
            await nextTick()

            expect(wrapper.find(PEEK).exists()).toBe(false)
        } finally {
            vi.useRealTimers()
        }
    })

    it("should pin and unpin the peek when a read-only task card is clicked", async () => {
        const wrapper = mountWithPeek()
        await settle()

        wrapper.vm.onTaskCardClick({uid: "2"})
        await nextTick()
        expect(wrapper.find("[data-test=\"node-details-peek-title\"]").text()).toBe("2")

        wrapper.vm.onTaskCardClick({uid: "2"})
        await nextTick()
        expect(wrapper.find(PEEK).exists()).toBe(false)
    })

    it("should drop a pin taken while zoomed out instead of reopening it on the next zoom-in", async () => {
        const {wrapper, vueFlow} = mountWithViewportZoom(ZOOM_BELOW_PEEK_THRESHOLD)
        await settle()

        wrapper.vm.onTaskCardClick({uid: "2"})
        await nextTick()
        expect(wrapper.find(PEEK).exists()).toBe(false)

        vueFlow.setState({transform: [0, 0, ZOOM_ABOVE_PEEK_THRESHOLD]})
        await nextTick()

        expect(wrapper.find(PEEK).exists()).toBe(false)
    })

    it("should keep an open peek through the empty gap of a graph regeneration", async () => {
        vi.useFakeTimers()
        try {
            const {wrapper, vueFlow} = mountWithViewportZoom(ZOOM_ABOVE_PEEK_THRESHOLD)
            await settle()

            wrapper.vm.onMouseOver({uid: "1"})
            vi.advanceTimersByTime(NODE_DETAILS_PEEK.HOVER_INTENT_MS)
            await nextTick()
            expect(wrapper.find(PEEK).exists()).toBe(true)

            vueFlow.setNodes([])
            await nextTick()

            expect(wrapper.find(PEEK).exists()).toBe(true)
            expect(wrapper.find("[data-test=\"node-details-peek-title\"]").text()).toBe("1")
        } finally {
            vi.useRealTimers()
        }
    })
})

describe("Topology collapse all", () => {
    const PARALLEL = "io.kestra.plugin.core.flow.Parallel"
    const graph: FlowGraph = {
        nodes: [
            {uid: "parallel", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "parallel", type: PARALLEL}},
            {uid: "parallel.a", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "a", type: "io.kestra.plugin.core.log.Log"}},
        ],
        edges: [{source: "parallel", target: "parallel.a"}],
        clusters: [{
            cluster: {uid: "cluster_parallel", type: "io.kestra.core.models.hierarchies.GraphCluster", taskNode: {uid: "parallel", task: {type: PARALLEL}}},
            nodes: ["parallel", "parallel.a"],
            parents: [],
            start: "parallel",
            end: "parallel.a",
        }],
    }

    const mountWithControls = (flowGraph: FlowGraph) => i18nMount(Topology, {
        props: {id: "collapse-all", source: "", flowGraph, isReadOnly: false, isAllowedEdit: true},
        global: {
            stubs: {
                VueFlow: {template: "<div><slot /></div>"},
                Controls: {template: "<div><slot /></div>"},
                ControlButton: {template: "<button><slot /></button>"},
                Background: true,
                Panel: true,
            },
        },
    })

    it("offers collapse all in the flow editor when the graph has a flowable lane", async () => {
        const wrapper = mountWithControls(graph)

        expect(wrapper.find("[data-test='topology-collapse-all']").exists()).toBe(true)
        const before = wrapper.findAll("button").length
        await wrapper.find("[data-test='topology-collapse-all']").trigger("click")
        expect(wrapper.findAll("button").length).toBe(before + 1)
    })

    interface LaneToggles {
        collapseCluster: (clusterUid: string, regenerate: boolean) => void
        expand: (expandData: {id: string}) => void
        uncollapseAll: () => void
        collapseAll: () => void
    }

    it.each([
        ["collapsing a lane", (vm: LaneToggles) => vm.collapseCluster("cluster_parallel", true)],
        ["expanding a lane", (vm: LaneToggles) => vm.expand({id: "parallel"})],
        ["expanding every lane", (vm: LaneToggles) => vm.uncollapseAll()],
        ["collapsing every lane", (vm: LaneToggles) => vm.collapseAll()],
    ])("should not move the view when %s", async (_label, toggle) => {
        const {probe, VueFlow} = vueFlowProbe()
        const wrapper = i18nMount(Topology, {
            props: {id: "vfid", source: "", flowGraph: graph, isReadOnly: false, isAllowedEdit: true},
            global: {stubs: {VueFlow}},
        })
        const {vueFlow, fitView} = probe
        await settle()
        vueFlow.emits.nodesInitialized([])

        toggle(wrapper.vm as unknown as LaneToggles)
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("offers nothing to collapse when the graph has no flowable lane", () => {
        const wrapper = mountWithControls({nodes: [], edges: [], clusters: []})

        expect(wrapper.find("[data-test='topology-collapse-all']").exists()).toBe(false)
    })

    it("offers nothing to collapse when the API returns no clusters", () => {
        const wrapper = mountWithControls({nodes: graph.nodes, edges: graph.edges})

        expect(wrapper.find("[data-test='topology-collapse-all']").exists()).toBe(false)
    })
})

describe("Topology dependency path on hover", () => {
    const TRACING_CLASS = "topology-tracing-path"

    it("should trace the hovered task, its dependents and their edges, then clear them on leave", async () => {
        const {wrapper, tracedPath} = mountForRefit()
        await settle()

        wrapper.vm.onMouseOver({uid: "1"})
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(true)
        expect(tracedPath.value.hoveredUid).toBe("1")
        expect([...tracedPath.value.linkedUids]).toEqual(expect.arrayContaining(["1", "2", "1|2"]))

        wrapper.vm.onMouseLeave()
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(false)
        expect(tracedPath.value.linkedUids.size).toBe(0)
    })

    // Replacing a node object remounts its card, which on a 276-task flow took hover from 165 ms to 620 ms.
    it("should leave Vue Flow's nodes and edges untouched when the path changes", async () => {
        const {wrapper, vueFlow} = mountForRefit()
        await settle()
        const writes = vi.fn()
        watch([vueFlow.getNodes, vueFlow.getEdges], writes, {flush: "sync"})

        wrapper.vm.onMouseOver({uid: "1"})
        await settle()
        wrapper.vm.onMouseLeave()
        await settle()

        expect(writes).not.toHaveBeenCalled()
    })

    it("should keep the path traced when the graph is regenerated under the pointer", async () => {
        const {wrapper, tracedPath} = mountForRefit()
        await settle()

        wrapper.vm.onMouseOver({uid: "1"})
        await nextTick()
        await wrapper.setProps({flowGraph: {...FLOW_GRAPH, nodes: [...FLOW_GRAPH.nodes]}})
        await settle()

        expect([...tracedPath.value.linkedUids]).toEqual(expect.arrayContaining(["2", "1|2"]))
    })

    it("should clear the path when a task drag starts and trace nothing until it ends", async () => {
        const {wrapper} = mountForRefit()
        await settle()

        wrapper.vm.onMouseOver({uid: "1"})
        await nextTick()
        wrapper.vm.onTaskDragStart({nodeId: "1", label: "task1"})
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(false)

        wrapper.vm.onMouseOver({uid: "2"})
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(false)

        wrapper.vm.onTaskDragEnd()
        await new Promise((resolve) => setTimeout(resolve, 0))
        wrapper.vm.onMouseOver({uid: "2"})
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(true)
    })
})

describe("Topology collapsed lanes persistence", () => {
    const PARALLEL = "io.kestra.plugin.core.flow.Parallel"
    const LOG = "io.kestra.plugin.core.log.Log"
    const GRAPH_TASK = "io.kestra.core.models.hierarchies.GraphTask"
    const STORAGE_KEY = "topology-collapsed-lanes:main:company.team:my_flow"
    const OTHER_FLOW_KEY = "topology-collapsed-lanes:main:company.team:other_flow"
    const child = (uid: string) => `${uid}.${uid}_a`
    const lane = (uid: string) => ({
        cluster: {uid: `cluster_${uid}`, type: "io.kestra.core.models.hierarchies.GraphCluster", taskNode: {uid, task: {type: PARALLEL}}},
        nodes: [uid, child(uid)],
        parents: [],
        start: uid,
        end: child(uid),
    })
    const graph: FlowGraph = {
        nodes: ["first", "second"].flatMap((uid) => [
            {uid, type: GRAPH_TASK, task: {id: uid, type: PARALLEL}},
            {uid: child(uid), type: GRAPH_TASK, task: {id: `${uid}_a`, type: LOG}},
        ]),
        edges: [{source: "first", target: child("first")}, {source: child("first"), target: "second"}, {source: "second", target: child("second")}],
        clusters: [lane("first"), lane("second")],
    }

    interface LaneGestures {
        collapseCluster: (clusterUid: string, regenerate: boolean) => void
        expand: (expandData: {id: string}) => void
        uncollapseAll: () => void
        collapseAll: () => void
    }

    async function mountPersisted(props: Record<string, unknown> = {}) {
        const {probe, VueFlow} = vueFlowProbe()
        const wrapper = i18nMount(Topology, {
            props: {id: "vfid", source: "", flowGraph: graph, isReadOnly: false, isAllowedEdit: true, lanesStorageKey: STORAGE_KEY, ...props},
            global: {stubs: {VueFlow}},
        })
        await settle()
        probe.vueFlow.emits.nodesInitialized([])
        return {vueFlow: probe.vueFlow, wrapper, gestures: wrapper.vm as unknown as LaneGestures}
    }

    const findNode = (vueFlow: VueFlowInstance, uid: string) => vueFlow.getNodes.value.find((node) => node.id === uid)

    const isCollapsed = (vueFlow: VueFlowInstance, uid: string) =>
        findNode(vueFlow, uid)?.type === "collapsedcluster" && !findNode(vueFlow, child(uid))

    const stored = () => JSON.parse(localStorage.getItem(STORAGE_KEY) ?? "[]")

    beforeEach(() => {
        localStorage.clear()
        vi.mocked(dagre.layout).mockClear()
    })

    afterEach(() => {
        vi.restoreAllMocks()
    })

    it("should open with the lanes collapsed on the previous visit", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))

        const {vueFlow} = await mountPersisted()

        expect(isCollapsed(vueFlow, "second")).toBe(true)
        expect(isCollapsed(vueFlow, "first")).toBe(false)
    })

    it("should lay the graph out only once when it opens with collapsed lanes", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))

        await mountPersisted()

        expect(dagre.layout).toHaveBeenCalledTimes(1)
    })

    it("should ignore stored lanes the flow no longer has", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["removed", "second"]))

        const {vueFlow, wrapper, gestures} = await mountPersisted()
        expect(isCollapsed(vueFlow, "second")).toBe(true)

        gestures.collapseCluster("cluster_first", true)
        await settle()
        wrapper.unmount()

        expect(stored()).toEqual(["second", "first"])
    })

    it("should open every lane without a storage key", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))

        const {vueFlow} = await mountPersisted({lanesStorageKey: undefined})

        expect(isCollapsed(vueFlow, "second")).toBe(false)
    })

    it.each([
        ["collapsing a lane", (gestures: LaneGestures) => gestures.collapseCluster("cluster_first", true), ["first"]],
        ["collapsing every lane", (gestures: LaneGestures) => gestures.collapseAll(), ["first", "second"]],
    ])("should remember the lanes after %s", async (_label, gesture, expected) => {
        const {wrapper, gestures} = await mountPersisted()

        gesture(gestures)
        await settle()
        wrapper.unmount()

        expect(stored()).toEqual(expected)
    })

    it.each([
        ["expanding a lane", (gestures: LaneGestures) => gestures.expand({id: "second"}), ["first"]],
        ["expanding every lane", (gestures: LaneGestures) => gestures.uncollapseAll(), []],
    ])("should remember the lanes after %s", async (_label, gesture, expected) => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["first", "second"]))
        const {wrapper, gestures} = await mountPersisted()

        gesture(gestures)
        await settle()
        wrapper.unmount()

        expect(stored()).toEqual(expected)
    })

    it("should not remember the lane opened around the failed task", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["first", "second"]))
        const setItem = vi.spyOn(Storage.prototype, "setItem")

        const {vueFlow, wrapper, gestures} = await mountPersisted({openingTaskId: "first_a"})

        expect(isCollapsed(vueFlow, "first")).toBe(false)
        expect(isCollapsed(vueFlow, "second")).toBe(true)
        expect(setItem).not.toHaveBeenCalled()

        gestures.expand({id: "second"})
        await settle()
        wrapper.unmount()

        expect(stored()).toEqual(["first"])
    })

    it("should forget the lane opened around the failed task once every lane is expanded", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["first"]))

        const {wrapper, gestures} = await mountPersisted({openingTaskId: "first_a"})
        gestures.uncollapseAll()
        await settle()
        wrapper.unmount()

        expect(localStorage.getItem(STORAGE_KEY)).toBeNull()
    })

    it("should forget a lane kept open around the failed task once it is collapsed and expanded again", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["first"]))

        const {wrapper, gestures} = await mountPersisted({openingTaskId: "first_a"})
        gestures.collapseCluster("cluster_first", true)
        await settle()
        gestures.expand({id: "first"})
        await settle()
        wrapper.unmount()

        expect(localStorage.getItem(STORAGE_KEY)).toBeNull()
    })

    it("should restore the lanes once the storage key arrives", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))

        const {vueFlow, wrapper} = await mountPersisted({lanesStorageKey: undefined, flowGraph: {nodes: [], edges: [], clusters: []}})
        await wrapper.setProps({lanesStorageKey: STORAGE_KEY, flowGraph: graph})
        await settle()

        expect(isCollapsed(vueFlow, "second")).toBe(true)
    })

    it("should open another flow with its own remembered lanes", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))
        localStorage.setItem(OTHER_FLOW_KEY, JSON.stringify(["first"]))

        const {vueFlow, wrapper} = await mountPersisted()
        await wrapper.setProps({lanesStorageKey: OTHER_FLOW_KEY, flowGraph: {...graph}})
        await settle()

        expect(isCollapsed(vueFlow, "first")).toBe(true)
        expect(isCollapsed(vueFlow, "second")).toBe(false)
        expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual(["second"])
    })

    it("should keep the last gesture on a flow when another flow opens right after", async () => {
        const {wrapper, gestures} = await mountPersisted()

        gestures.collapseCluster("cluster_first", true)
        await settle()
        await wrapper.setProps({lanesStorageKey: OTHER_FLOW_KEY, flowGraph: {...graph}})
        await settle()
        gestures.collapseCluster("cluster_second", true)
        await settle()
        wrapper.unmount()

        expect(stored()).toEqual(["first"])
        expect(JSON.parse(localStorage.getItem(OTHER_FLOW_KEY)!)).toEqual(["second"])
    })

    it("should not write the lanes when the graph is regenerated", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))
        const setItem = vi.spyOn(Storage.prototype, "setItem")
        const removeItem = vi.spyOn(Storage.prototype, "removeItem")
        const {vueFlow, wrapper} = await mountPersisted()

        await wrapper.setProps({flowGraph: {...graph}, taskDetailsVersion: 1, isHorizontal: false})
        await settle()
        wrapper.unmount()

        expect(isCollapsed(vueFlow, "second")).toBe(true)
        expect(setItem).not.toHaveBeenCalled()
        expect(removeItem).not.toHaveBeenCalled()
    })

    it("should keep the remembered lanes when the graph arrives after the topology opens", async () => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(["second"]))

        const {vueFlow, wrapper} = await mountPersisted({flowGraph: {nodes: [], edges: [], clusters: []}})
        await wrapper.setProps({flowGraph: graph})
        await settle()

        expect(isCollapsed(vueFlow, "second")).toBe(true)
    })
})
