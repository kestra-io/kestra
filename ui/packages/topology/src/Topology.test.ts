import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {nextTick} from "vue"
import {flushPromises} from "@vue/test-utils"
import {useVueFlow, type ViewportTransform} from "@vue-flow/core"
import Topology from "./Topology.vue"
import {MINIMAP, NODE_DETAILS_PEEK, OPENING_VIEW, READABLE_ZOOM} from "./utils/constants"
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

function mountForRefit(id: string) {
    return i18nMount(Topology, {
        props: {
            id,
            flowGraph: FLOW_GRAPH,
            source: "",
        },
        global: {stubs: {VueFlow: {template: "<div></div>"}}},
    })
}

async function settle() {
    await nextTick()
    await nextTick()
    await nextTick()
}

describe("Topology view refit", () => {
    it("should fit the view once on the initial render", async () => {
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        mountForRefit(id)
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when the graph data is refreshed", async () => {
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        const wrapper = mountForRefit(id)
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({flowGraph: {...FLOW_GRAPH, nodes: [...FLOW_GRAPH.nodes]}})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when live task progress bumps taskDetailsVersion", async () => {
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        const wrapper = mountForRefit(id)
        await settle()
        vueFlow.emits.nodesInitialized([])
        expect(fitView).toHaveBeenCalledTimes(1)

        await wrapper.setProps({taskDetailsVersion: 1})
        await settle()
        vueFlow.emits.nodesInitialized([])

        expect(fitView).toHaveBeenCalledTimes(1)
    })

    it("should not recentre the view when a subflow expansion reloads the graph", async () => {
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        const wrapper = mountForRefit(id)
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

        async function mountFitted(id: string) {
            const vueFlow = useVueFlow(id)
            const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)
            const wrapper = mountForRefit(id)
            await settle()
            vueFlow.emits.nodesInitialized([])
            await settle()
            resize(800, 600)
            expect(fitView).toHaveBeenCalledTimes(1)
            return {vueFlow, fitView, wrapper}
        }

        it("should refit the graph to the new size", async () => {
            const {fitView} = await mountFitted(`topology-${Math.random()}`)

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
            expect(fitView).toHaveBeenLastCalledWith(expect.objectContaining({nodes: ["2"]}))
        })

        it("should refit again once a layout change fits a moved view", async () => {
            const {vueFlow, fitView, wrapper} = await mountFitted(`topology-${Math.random()}`)

            vueFlow.viewport.value = {x: 120, y: 40, zoom: 2}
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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        const wrapper = mountForRefit(id)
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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)
        const setViewport = vi.spyOn(vueFlow, "setViewport").mockImplementation(async (viewport) => {
            vueFlow.viewport.value = viewport as ViewportTransform
            return true
        })
        vueFlow.dimensions.value = {...CONTAINER}
        const wrapper = i18nMount(Topology, {
            props: {id, source: "", flowGraph: LARGE_FLOW_GRAPH, isHorizontal: true, ...props},
            global: {stubs: {VueFlow: {template: "<div></div>"}}},
        })
        await settle()
        vueFlow.emits.nodesInitialized([])
        await settle()
        return {vueFlow, fitView, setViewport, wrapper}
    }

    function screenCentreX(vueFlow: ReturnType<typeof useVueFlow>, uid: string) {
        const node = vueFlow.findNode(uid)!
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

    it("should keep the start when the target is already visible from it", async () => {
        const {vueFlow} = await open({execution: {id: "e", taskRunList: [taskRun("t1", "RUNNING")]}})

        const leftmost = Math.min(...vueFlow.getNodes.value.map((node) => node.position.x))
        expect(leftmost * READABLE_ZOOM + vueFlow.viewport.value.x).toBeCloseTo(OPENING_VIEW.PADDING_PX)
    })

    it("should not open on a running task in the playground", async () => {
        const {vueFlow} = await open({playgroundEnabled: true, execution: {id: "e", taskRunList: [taskRun("t50", "RUNNING")]}})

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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)
        vi.spyOn(vueFlow, "setViewport").mockImplementation(async (viewport) => {
            vueFlow.viewport.value = viewport as ViewportTransform
            return true
        })
        const setCenter = vi.spyOn(vueFlow, "setCenter").mockResolvedValue(true)
        vueFlow.dimensions.value = {...container}
        const wrapper = i18nMount(Topology, {
            props: {id, source: "", flowGraph: LARGE_FLOW_GRAPH, isHorizontal: true, ...props},
            global: {
                stubs: {
                    VueFlow: {template: "<div><slot /></div>"},
                    Panel: {template: "<div><slot /></div>"},
                    Controls: true,
                    Background: true,
                },
            },
        })
        await settle()
        vueFlow.emits.nodesInitialized([])
        await settle()
        await vi.dynamicImportSettled()
        await flushPromises()
        return {vueFlow, setCenter, wrapper}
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
        const {vueFlow, wrapper} = await open({})

        vueFlow.dimensions.value = {width: 100000, height: 100000}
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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)

        const wrapper = mountForRefit(id)
        await settle()
        wrapper.vm.focusTask("2")

        expect(fitView).toHaveBeenCalledWith(expect.objectContaining({nodes: ["2"]}))
    })
})

describe("Topology details peek", () => {
    function mountWithViewportZoom(zoom: number) {
        const id = `peek-${Math.random()}`
        const vueFlow = useVueFlow(id)
        vueFlow.viewport.value = {x: 0, y: 0, zoom}
        const wrapper = i18nMount(Topology, {
            props: {id, source: "", flowGraph: FLOW_GRAPH},
            slots: {taskDetails: "<div class='peek-marker'>details</div>"},
            global: {stubs: {VueFlow: {template: "<div><slot /></div>"}, Background: true, Panel: true, Controls: true, ControlButton: true}},
        })
        return {wrapper, vueFlow}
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

        vueFlow.viewport.value = {x: 0, y: 0, zoom: ZOOM_ABOVE_PEEK_THRESHOLD}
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

            vueFlow.removeNodes(vueFlow.getNodes.value)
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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        const fitView = vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)
        const wrapper = i18nMount(Topology, {
            props: {id, source: "", flowGraph: graph, isReadOnly: false, isAllowedEdit: true},
            global: {stubs: {VueFlow: {template: "<div></div>"}}},
        })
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
    const PATH_CLASS = "topology-path-linked"
    const TRACING_CLASS = "topology-tracing-path"

    function classesOf(id: string) {
        const {findNode, getEdges} = useVueFlow(id)
        const edge = getEdges.value.find((e) => e.source === "1" && e.target === "2")
        return {
            hovered: String(findNode("1")?.class ?? "").split(" "),
            child: String(findNode("2")?.class ?? "").split(" "),
            edge: String(edge?.class ?? "").split(" "),
        }
    }

    it("should mark the hovered task, its dependents and their edges, then clear them on leave", async () => {
        const id = `topology-${Math.random()}`
        const wrapper = mountForRefit(id)
        await settle()

        wrapper.vm.onMouseOver({uid: "1"})
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(true)
        expect(classesOf(id).hovered).toEqual(expect.arrayContaining([PATH_CLASS, "topology-node-hovered"]))
        expect(classesOf(id).child).toContain(PATH_CLASS)
        expect(classesOf(id).edge).toContain(PATH_CLASS)

        wrapper.vm.onMouseLeave()
        await nextTick()

        expect(wrapper.find(`.${TRACING_CLASS}`).exists()).toBe(false)
        expect([...classesOf(id).hovered, ...classesOf(id).child, ...classesOf(id).edge]).not.toContain(PATH_CLASS)
    })

    it("should keep the path marked when the graph is regenerated under the pointer", async () => {
        const id = `topology-${Math.random()}`
        const wrapper = mountForRefit(id)
        await settle()

        wrapper.vm.onMouseOver({uid: "1"})
        await nextTick()
        await wrapper.setProps({flowGraph: {...FLOW_GRAPH, nodes: [...FLOW_GRAPH.nodes]}})
        await settle()

        expect(classesOf(id).child).toContain(PATH_CLASS)
        expect(classesOf(id).edge).toContain(PATH_CLASS)
    })

    it("should clear the path when a task drag starts and trace nothing until it ends", async () => {
        const id = `topology-${Math.random()}`
        const wrapper = mountForRefit(id)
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
        const id = `topology-${Math.random()}`
        const vueFlow = useVueFlow(id)
        vi.spyOn(vueFlow, "fitView").mockResolvedValue(true)
        const wrapper = i18nMount(Topology, {
            props: {id, source: "", flowGraph: graph, isReadOnly: false, isAllowedEdit: true, lanesStorageKey: STORAGE_KEY, ...props},
            global: {stubs: {VueFlow: {template: "<div></div>"}}},
        })
        await settle()
        vueFlow.emits.nodesInitialized([])
        return {vueFlow, wrapper, gestures: wrapper.vm as unknown as LaneGestures}
    }

    const isCollapsed = (vueFlow: ReturnType<typeof useVueFlow>, uid: string) =>
        vueFlow.findNode(uid)?.type === "collapsedcluster" && !vueFlow.findNode(child(uid))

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
