import {describe, it, expect, vi, afterAll, beforeEach} from "vitest"
import {ref, nextTick} from "vue"
import {useDependencies} from "./useDependencies"
import {transformResponse} from "../utils/transform"
import {type Node, type Edge, FLOW, EXECUTION, NAMESPACE} from "../utils/types"
import {setActivePinia, createPinia} from "pinia"
import {flushPromises, mount} from "@vue/test-utils"
import {useNamespacesStore} from "override/stores/namespaces"
import type {EChartsType} from "echarts/core"
import {useFlowStore} from "../../../stores/flow"
import {useCoreStore} from "../../../stores/core"
import {RouteParams} from "vue-router"
import {getDependencies} from "../../../../tests/fixtures/dependencies/getDependencies"

type NodeStyleState = {
    itemStyle?: {
        color?: string
        borderColor?: string
        borderWidth?: number
        opacity?: number
    }
}

type EdgeStyleState = {
    lineStyle?: {
        color?: string
        opacity?: number
    }
}

type ChartCameraOption = {
    series?: Array<{
        zoom?: number
        center?: [number, number]
    }>
}

// ─── CSS var sentinels ────────────────────────────────────────────────────────
// Set recognisable values so we can assert which colour path each node took,
// since getComputedStyle always returns "" for custom properties in jsdom.
const CSS_VARS: Record<string, string> = {
    "--ks-dependencies-node-background-default":  "default-bg",
    "--ks-dependencies-node-border-default":      "default-border",
    "--ks-dependencies-node-background-hovered":  "hovered-bg",
    "--ks-dependencies-node-border-hovered":      "hovered-border",
    "--ks-dependencies-node-background-selected": "selected-bg",
    "--ks-dependencies-node-border-selected":     "selected-border",
    "--ks-dependencies-node-background-faded":    "faded-bg",
    "--ks-dependencies-node-border-faded":        "faded-border",
    "--ks-dependencies-node-background-assets":   "assets-bg",
    "--ks-dependencies-node-border-assets":       "assets-border",
    "--ks-dependencies-edge-default":             "default-edge",
    "--ks-dependencies-edge-hovered":             "hovered-edge",
    "--ks-dependencies-edge-selected":            "selected-edge",
    "--ks-dependencies-edge-faded":               "faded-edge",
}

function setCSSVars() {
    Object.entries(CSS_VARS).forEach(([k, v]) =>
        document.documentElement.style.setProperty(k, v),
    )
}

// ─── Controlled graph fixture ─────────────────────────────────────────────────
// A --e1--> B --e2--> C    D (isolated, no edges)
// A is the preselected initial node.
function makeControlledElements() {
    return [
        {data: {id: "A", type: "NODE", flow: "flow-a", namespace: "ns", metadata: {subtype: "FLOW"}}},
        {data: {id: "B", type: "NODE", flow: "flow-b", namespace: "ns", metadata: {subtype: "FLOW"}}},
        {data: {id: "C", type: "NODE", flow: "flow-c", namespace: "ns", metadata: {subtype: "FLOW"}}},
        {data: {id: "D", type: "NODE", flow: "flow-d", namespace: "ns", metadata: {subtype: "FLOW"}}},
        {data: {id: "e1", type: "EDGE", source: "A", target: "B"}},
        {data: {id: "e2", type: "EDGE", source: "B", target: "C"}},
    ]
}

function mountControlled(initialNodeID = "A") {
    const graphRef = makeGraphRef()
    const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data:  makeControlledElements(),
        count: 4,
    })
    const wrapper = mount({
        template: "<div></div>",
        setup() {
            const composable = useDependencies(
                graphRef, FLOW, initialNodeID, {}, fetchAssetDependencies,
            )
            return {composable}
        },
    })
    return {wrapper, graphRef, ...(wrapper.vm.composable as ReturnType<typeof useDependencies>)}
}

vi.mock("vue-router", () => ({
  useRouter: () => ({push: vi.fn(), replace: vi.fn(), currentRoute: {value: {path: "/"}}, beforeEach: vi.fn(), afterEach: vi.fn()}),
  useRoute: () => ({params: {}, query: {}, path: "/"}),
  routerKey: Symbol("router"),
}))

vi.mock("vue-i18n", () => ({useI18n: () => ({t: (key: string) => key})}))

const toastError = vi.fn()
vi.mock("../../../../src/utils/toast", async (importOriginal) => ({
  ...await importOriginal<typeof import("../../../../src/utils/toast")>(),
  useToast: () => ({error: toastError}),
}))

// Minimal KsGraph ref mock that satisfies the KsGraphRef interface.
function makeGraphRef() {
  return ref({
    zoomIn:             vi.fn(),
    zoomOut:            vi.fn(),
    fit:                vi.fn(),
    exportAsImage:      vi.fn(),
    getEchartsInstance: vi.fn(),
  })
}

// ECharts instance mock that exposes known node positions via getData().
function makeChartMock(nodePositions: Record<string, {x: number; y: number}>, W = 600, H = 400) {
    const ids = Object.keys(nodePositions)
    const layouts = Object.values(nodePositions)
    const dataMock = {
        count:         vi.fn(() => ids.length),
        getId:         vi.fn((i: number) => ids[i]),
        getName:       vi.fn((i: number) => ids[i]),
        getItemLayout: vi.fn((i: number) => layouts[i]),
    }
    return {
        setOption:      vi.fn(),
        dispatchAction: vi.fn(),
        getWidth:       vi.fn(() => W),
        getHeight:      vi.fn(() => H),
        // Immediately invoke "finished" so capturePositions runs synchronously in tests
        on:             vi.fn((event: string, handler: () => void) => { if (event === "finished") handler() }),
        off:            vi.fn(),
        getModel:   vi.fn(() => ({
            getSeriesByIndex: vi.fn(() => ({
                getData:          vi.fn(() => dataMock),
                coordinateSystem: null,
            })),
        })),
    }
}

const mountComponentWithUseDependencies = (
    subtype: typeof FLOW | typeof EXECUTION | typeof NAMESPACE = FLOW,
    initialNodeID: string = "test-id",
    params: RouteParams = {},
    isTesting: boolean = true,
  ) => {
    const graphRef = makeGraphRef()
    const wrapper = mount({
      template: "<div></div>",
      setup() {
        const composable = useDependencies(graphRef, subtype, initialNodeID, params, isTesting ? async () => {
            return {
                data: getDependencies({
                    subtype,
                }),
                count: 42,
            }
        } : undefined)
        return {composable}
      },
    })
    const composable = wrapper.vm.composable as ReturnType<typeof useDependencies>
    return {wrapper, graphRef, ...composable}
  }

describe("useDependencies composable", () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  afterAll(() => {
    vi.unstubAllGlobals()
  })

  describe("onMounted", () => {
    it("should load elements in testing mode", async () => {
      const {isLoading, getElements} = mountComponentWithUseDependencies(FLOW, "test-id", {}, true)

      await nextTick()

      expect(isLoading.value).toBe(false)
      expect(getElements().length).toBeGreaterThan(0)
    })

    it("should load elements from namespace store for subtype NAMESPACE", async () => {
      const nameSpacesStore = useNamespacesStore()
      const mockData = {
        nodes: [{uid: "n1", id: "f1", namespace: "ns"}],
        edges: [{source: "n1", target: "n2"}],
      }

      vi.spyOn(nameSpacesStore, "loadDependencies").mockResolvedValue({
        data: mockData,
      } as Awaited<ReturnType<typeof nameSpacesStore.loadDependencies>>)

      const {isLoading, getElements} = mountComponentWithUseDependencies("NAMESPACE", "test-id", {}, false)

      await nextTick()

      expect(isLoading.value).toBe(false)
      expect(getElements().length).toBeGreaterThan(0)
    })

    it("should load elements from flow store for subtype FLOW", async () => {
      const flowStore = useFlowStore()
      const mockData = {
        nodes: [{uid: "n1", id: "f1", namespace: "ns"}],
        edges: [{source: "n1", target: "n2"}],
      }

      vi.spyOn(flowStore, "loadDependencies").mockResolvedValue({
        data: transformResponse(mockData, FLOW),
        count: 2,
      })

      const {isLoading, getElements} = mountComponentWithUseDependencies("FLOW", "test-id", {}, false)

      await nextTick()

      expect(isLoading.value).toBe(false)
      expect(getElements().length).toBeGreaterThan(0)
    })
  })

  describe("node selection", () => {
    it("should select an existing node and update selectedNodeID", async () => {
      const {selectNode, selectedNodeID, getElements} = mountComponentWithUseDependencies(FLOW, "test-id", {}, true)
      await nextTick()

      // Pick a real node from the generated fixture data.
      const firstNode = getElements().find((el) => el.data.type === "NODE")
      expect(firstNode).toBeDefined()

      selectNode(firstNode!.data.id as string)
      expect(selectedNodeID.value).toBe(firstNode!.data.id)
    })

    it("should not change selection when node does not exist", async () => {
      const {selectNode, selectedNodeID} = mountComponentWithUseDependencies(FLOW, "test-id", {}, true)
      await nextTick()

      // Testing mode auto-selects the first node; capture that initial selection.
      const initialSelection = selectedNodeID.value

      selectNode("non-existent-id")

      // Selection must remain unchanged.
      expect(selectedNodeID.value).toBe(initialSelection)
    })
  })

  const wait = (ms: number) => new Promise(resolve => setTimeout(resolve, ms))

  describe("SSE", () => {
    it("should close SSE on unmount when subtype is EXECUTION", async () => {
      const close = vi.fn()
      let instantiated = false
      vi.stubGlobal("EventSource", class AnonEventSource {
        close: () => void = close
        constructor() {
          instantiated = true
        }
      })

      const {wrapper} = await mountComponentWithUseDependencies(EXECUTION)

      // when mount is finished, MockEventSource should have been instantiated to listen to execution updates
      for(let i = 0; i < 5 && !instantiated; i++) {
        await wait(100)
      }

      wrapper.unmount()

      expect(close).toHaveBeenCalled()
    })

    const mountWithStreams = async () => {
      const streams: {onerror?: () => void}[] = []
      vi.stubGlobal("EventSource", class RecordingEventSource {
        onerror?: () => void
        close = vi.fn()
        constructor() {
          streams.push(this)
        }
      })
      const mounted = mountComponentWithUseDependencies(EXECUTION)
      for (let i = 0; i < 5 && streams.length === 0; i++) {
        await wait(100)
      }
      return {streams, ...mounted}
    }

    it("reopens the stream without an error when the server ends it after it held", async () => {
      vi.useFakeTimers({toFake: ["Date"]})
      try {
        const {streams, wrapper} = await mountWithStreams()

        vi.setSystemTime(Date.now() + 60 * 60 * 1000)
        streams[0].onerror?.()

        expect(streams).toHaveLength(2)
        expect(useCoreStore().message).toBeUndefined()
        wrapper.unmount()
      } finally {
        vi.useRealTimers()
      }
    })

    it("shows an error and does not reopen when the stream fails right away", async () => {
      const {streams, wrapper} = await mountWithStreams()

      streams[0].onerror?.()

      expect(streams).toHaveLength(1)
      expect(useCoreStore().message?.variant).toBe("error")
      wrapper.unmount()
    })
  })

  // ── node hover ────────────────────────────────────────────────────────────────
  // Hover is handled entirely by ECharts' built-in emphasis.focus="adjacency".
  // We verify that every node carries:
  //   • emphasis.itemStyle  → hover colour (applied by ECharts on mouseover)
  //   • blur.itemStyle      → same as base itemStyle (so selection colours survive)
  describe("node hover", () => {
    beforeEach(() => setCSSVars())

    it("every node carries emphasis.itemStyle with the hover colour", async () => {
      const {graphNodes} = mountControlled("A")
      await nextTick()

      graphNodes.value.forEach(n => {
        const emphasis = n.emphasis as NodeStyleState | undefined
        expect(emphasis?.itemStyle?.color).toBe("hovered-bg")
        expect(emphasis?.itemStyle?.borderColor).toBe("hovered-border")
      })
    })

    it("keeps flow nodes outside the asset DAG view on the default symbol so hover colours apply", async () => {
      const {graphNodes} = mountControlled("A")
      await nextTick()

      graphNodes.value.forEach(n => expect(n.symbol).toBeUndefined())
    })

    it("draws flow nodes of the asset DAG view as image symbols", async () => {
      const graphRef = makeGraphRef()
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: makeControlledElements(), count: 4})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "A", {}, fetchAssetDependencies, undefined, true)}
        },
      })
      await nextTick()

      const {graphNodes} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      graphNodes.value.forEach(n => expect(String(n.symbol)).toMatch(/^image:\/\//))
    })

    it("draws PART_OF and DEPENDS_ON from the parent in both the DAG and the Tree view", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET"}}})
      const edge = (source: string, kind: string, target: string) => ({data: {id: `${source} ${target} ${kind}`, type: "EDGE", source, target, kind}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data: [node("table"), node("schema"), node("vm"), node("network"), node("image"), node("db"),
          edge("table", "PART_OF", "schema"), edge("vm", "DEPENDS_ON", "network"), edge("image", "UPSTREAM_OF", "db")],
        count: 6,
      })
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "table", {}, fetchAssetDependencies, undefined, true)}
        },
      })
      await nextTick()
      const {getElements, graphEdges} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      const expected = [["schema", "table"], ["network", "vm"], ["image", "db"]]
      expect(getElements().flatMap(({data}) => (data.type === "EDGE" ? [[data.source, data.target]] : []))).toEqual(expected)
      expect(graphEdges.value.map(({source, target}) => [source, target])).toEqual(expected)
    })

    it("hides the destroyed assets of the graph until their status is chosen, keeping the asset the graph is about", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string, status: string, retired = false) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", lifecycle: {status, label: status, retired}}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data: [node("vm", "active"), node("old-vm", "destroyed", true), node("older-vm", "destroyed", true),
          {data: {id: "vm old-vm", type: "EDGE", source: "vm", target: "old-vm"}}],
        count: 3,
      })
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "older-vm", {}, fetchAssetDependencies, undefined, true)}
        },
      })
      await flushPromises()
      const {getElements, shownStatuses, statusFilterOptions} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      const ids = () => getElements().map(({data}) => data.id)

      expect(statusFilterOptions.value.map(({status}) => status)).toEqual(["destroyed", "active"])
      expect(shownStatuses.value).toEqual(["active"])
      expect(ids()).toEqual(["vm", "older-vm"])

      shownStatuses.value = ["active", "destroyed"]
      expect(ids()).toEqual(["vm", "old-vm", "older-vm", "vm old-vm"])
    })

    it("shows the assets of a status an expand brings in for the first time", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string, status: string, retired = false) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", lifecycle: {status, label: status, retired}}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [node("hub", "active"), node("old-vm", "destroyed", true)], count: 2})
      const expandAssetNode = vi.fn().mockResolvedValue({data: [node("hub", "active"), node("db", "stopped"), node("older-vm", "destroyed", true)], count: 3})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "hub", {}, fetchAssetDependencies, undefined, true, expandAssetNode)}
        },
      })
      await flushPromises()
      const {getElements, shownStatuses, expandNode} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      await expandNode("hub")

      expect(shownStatuses.value).toEqual(["active", "stopped"])
      expect(getElements().map(({data}) => data.id)).toEqual(["hub", "db"])
    })

    it("drops the selection when the status of the selected node gets hidden", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string, status: string) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", lifecycle: {status, label: status, retired: false}}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [node("vm", "active"), node("db", "stopped")], count: 2})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "vm", {}, fetchAssetDependencies, undefined, true)}
        },
      })
      await flushPromises()
      const {selectNode, selectedNodeID, shownStatuses} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      selectNode("db")

      shownStatuses.value = ["active"]
      await nextTick()

      expect(selectedNodeID.value).toBeUndefined()
    })

    it("re-isolates the pinned group without the nodes of a status that gets hidden", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string, status: string) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", lifecycle: {status, label: status, retired: false}}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [node("vm", "active"), node("db", "stopped"), node("cache", "active")], count: 3})
      const groupOfNode: Record<string, string[]> = {vm: ["a"], db: ["a"], cache: ["b"]}
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const membersOf = ref((n: Node) => groupOfNode[n.id])
          return {composable: useDependencies(graphRef, FLOW, "vm", {}, fetchAssetDependencies, undefined, true, undefined, membersOf)}
        },
      })
      await flushPromises()
      const {toggleGroup, shownNodeIDs, shownStatuses} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      toggleGroup("a")
      expect([...shownNodeIDs.value!].sort()).toEqual(["db", "vm"])

      shownStatuses.value = ["active"]
      await nextTick()

      expect([...shownNodeIDs.value!]).toEqual(["vm"])
    })

    it("isolating a multi-valued group keeps an asset that belongs to several of them", async () => {
      const graphRef = makeGraphRef()
      const node = (id: string) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET"}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [node("shared"), node("only-a"), node("only-b")], count: 3})
      const consumersOf: Record<string, string[]> = {shared: ["a", "b"], "only-a": ["a"], "only-b": ["b"]}
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const membersOf = ref((n: Node) => consumersOf[n.id])
          return {composable: useDependencies(graphRef, FLOW, "shared", {}, fetchAssetDependencies, undefined, true, undefined, membersOf)}
        },
      })
      await nextTick()
      const {isolateGroup, shownNodeIDs} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      isolateGroup("a")
      expect([...shownNodeIDs.value!].sort()).toEqual(["only-a", "shared"])

      isolateGroup("b")
      expect([...shownNodeIDs.value!].sort()).toEqual(["only-b", "shared"])
    })

    it("every edge carries emphasis.lineStyle with the hover edge colour", async () => {
      const {graphEdges} = mountControlled("A")
      await nextTick()

      graphEdges.value.forEach(e => {
        const emphasis = e.emphasis as EdgeStyleState | undefined
        expect(emphasis?.lineStyle?.color).toBe("hovered-edge")
      })
    })

    it("blur.itemStyle matches base itemStyle so selection colours survive hover", async () => {
      const {graphNodes, selectNode} = mountControlled("A")
      await nextTick()

      // Select node A — it gets selected-bg.
      selectNode("A")
      await nextTick()

      const nodeA = graphNodes.value.find(n => n.id === "A")!
      expect(nodeA.itemStyle?.color).toBe("selected-bg")
      // blur must mirror base so ECharts doesn't override the selection colour
      // when another node is hovered.
      const blur = nodeA.blur as NodeStyleState | undefined
      expect(blur?.itemStyle?.color).toBe("selected-bg")
    })

    it("greys out a retired asset of the Tree view and names its status in its label", async () => {
      const graphRef = makeGraphRef()
      const asset = (id: string, lifecycle: {label: string; retired?: boolean}) => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", lifecycle}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [asset("vm-old", {label: "Destroyed", retired: true}), asset("vm", {label: "Active"})], count: 2})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "nonexistent", {}, fetchAssetDependencies, undefined, true)}
        },
      })
      await nextTick()

      const {graphNodes} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      const retired = graphNodes.value.find(n => n.id === "vm-old")!
      const live = graphNodes.value.find(n => n.id === "vm")!
      expect(retired.itemStyle?.color).toBe("faded-bg")
      expect(live.itemStyle?.color).toBe("assets-bg")
      expect((retired.label as {formatter?: string}).formatter).toBe("vm-old\nDestroyed")
    })

    it("unselected nodes have blur.itemStyle matching their default base colour", async () => {
      const {graphNodes} = mountControlled("nonexistent")
      await nextTick()

      graphNodes.value.forEach(n => {
        const blur = n.blur as NodeStyleState | undefined
        expect(blur?.itemStyle?.color).toBe(n.itemStyle?.color)
        expect(blur?.itemStyle?.opacity ?? 1).toBe(n.itemStyle?.opacity ?? 1)
      })
    })
  })

  describe("edge arrow symbol", () => {
    function mountWithEdgeKinds() {
      const graphRef = makeGraphRef()
      const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data: [
          {data: {id: "A", type: "NODE", flow: "flow-a", namespace: "ns", metadata: {subtype: "FLOW"}}},
          {data: {id: "B", type: "NODE", flow: "flow-b", namespace: "ns", metadata: {subtype: "FLOW"}}},
          {data: {id: "C", type: "NODE", flow: "flow-c", namespace: "ns", metadata: {subtype: "FLOW"}}},
          {data: {id: "e1", type: "EDGE", source: "A", target: "B", kind: "UPSTREAM_OF", directed: true}},
          {data: {id: "e2", type: "EDGE", source: "A", target: "C", kind: "RELATED", directed: false}},
        ],
        count: 3,
      })
      return mount({
        template: "<div></div>",
        setup() {
          const composable = useDependencies(graphRef, FLOW, "A", {}, fetchAssetDependencies)
          return {composable}
        },
      })
    }

    it("suppresses the arrowhead only for the undirected (RELATED) edge", async () => {
      const wrapper = mountWithEdgeKinds()
      await nextTick()
      const {graphEdges} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      const toDirected = graphEdges.value.find((e) => e.target === "B")
      const toUndirected = graphEdges.value.find((e) => e.target === "C")

      expect((toDirected?.symbol as string[] | undefined)?.[1]).toBe("arrow")
      expect((toUndirected?.symbol as string[] | undefined)?.[1]).toBe("none")
    })
  })

  describe("focusNode", () => {
    // Known layout:
    //   A(100,200)  B(300,400)  C(200,100)
    //   canvas W=600 H=400
    //
    // ECharts graph `center` is in data coordinates.
    // focusNode sets center=[pos.x, pos.y] to place the node at canvas centre.
    const NODE_POSITIONS = {A: {x: 100, y: 200}, B: {x: 300, y: 400}, C: {x: 200, y: 100}}
    const CANVAS_W = 600
    const CANVAS_H = 400

    /** Calls that move the camera, i.e. the ones carrying a zoom on the series. */
    const cameraCalls = (calls: unknown[][]) =>
        calls.filter((args) => (args[0] as ChartCameraOption | undefined)?.series?.[0]?.zoom !== undefined)

    async function mountWithChart(initialNodeID = "X", dagView = false) {
        const chartMock = makeChartMock(NODE_POSITIONS, CANVAS_W, CANVAS_H)
        const graphRef: Parameters<typeof useDependencies>[0] = ref({
            fit:                vi.fn(),
            zoomIn:             vi.fn(),
            zoomOut:            vi.fn(),
            exportAsImage:      vi.fn(),
            getEchartsInstance: vi.fn(() => chartMock as unknown as EChartsType),
            $el:                document.createElement("div"),
        })
        const fetchAssetDependencies = vi.fn().mockResolvedValue({
            data: [
                {data: {id: "A", type: "NODE", flow: "fa", namespace: "ns", metadata: {subtype: "FLOW"}}},
                {data: {id: "B", type: "NODE", flow: "fb", namespace: "ns", metadata: {subtype: "FLOW"}}},
                {data: {id: "C", type: "NODE", flow: "fc", namespace: "ns", metadata: {subtype: "FLOW"}}},
            ],
            count: 3,
        })
        vi.useFakeTimers()
        const wrapper = mount({
            template: "<div></div>",
            setup() {
                // Defaults to initialNodeID="X" (nonexistent) so no node is preselected,
                // leaving selectedNodeID undefined and letting tests control selection.
                const composable = useDependencies(graphRef, FLOW, initialNodeID, {}, fetchAssetDependencies, undefined, dagView)
                return {composable}
            },
        })
        // Flush microtasks (promise resolution + Vue reactivity) so onMounted's
        // async fetch resolves, then advance fake timers past jsdom's rAF polyfill
        // (setTimeout 16 ms) so capturePositions() runs and storedPositions is populated.
        await nextTick()
        await nextTick()
        await vi.runAllTimersAsync()
        await nextTick()
        vi.useRealTimers()
        const mountCalls = [...chartMock.setOption.mock.calls]
        chartMock.setOption.mockClear()
        const {selectNode, selectedNodeID, chartNodes, chartLayout} = wrapper.vm.composable as ReturnType<typeof useDependencies>
        return {selectNode, selectedNodeID, chartNodes, chartLayout, chartMock, mountCalls}
    }

    it("pins the settled positions in the KsGraph props so a re-applied option cannot restart the force layout", async () => {
        const {chartNodes, chartLayout} = await mountWithChart()

        expect(chartLayout.value).toBe("none")
        expect(chartNodes.value?.map(({id, x, y}) => ({id, x, y}))).toEqual([
            {id: "A", x: 100, y: 200},
            {id: "B", x: 300, y: 400},
            {id: "C", x: 200, y: 100},
        ])
    })

    it("centres on the initially selected node at zoom=1.8 on mount", async () => {
        // center = [pos.x, pos.y] — ECharts graph center is in data coordinates.
        // The initial auto-selection is the only path that still moves the viewport.
        const {mountCalls} = await mountWithChart("A")

        expect(cameraCalls(mountCalls)).toEqual([
            [
                expect.objectContaining({
                    series: [expect.objectContaining({zoom: 1.8, center: [100, 200]})],
                }),
                false,
            ],
        ])
    })

    it("fits the graph on mount instead of centring when the view is the asset view", async () => {
        // center=[200, 250] is the extent midpoint of A/B/C, not the focus path's zoom=1.8 on A.
        // zoom=0.7 pads the constraining dimension: (H - 2*60) / H with the 300-unit y spread
        // contain-fitted to the 400px canvas.
        const {mountCalls} = await mountWithChart("A", true)

        expect(cameraCalls(mountCalls)).toEqual([
            [
                expect.objectContaining({
                    series: [expect.objectContaining({zoom: expect.closeTo(0.7, 5), center: [200, 250]})],
                }),
                false,
            ],
        ])
    })

    it("does not move the viewport when the selection changes", async () => {
        // Selecting never re-centres: the canvas jumping under the cursor costs the user
        // their bearings. Only the initial auto-selection centres the graph.
        const {selectNode, selectedNodeID, chartMock} = await mountWithChart()

        selectNode("A")
        await nextTick()
        await nextTick()
        selectNode("B")
        await nextTick()
        await nextTick()

        // Assert the selection landed, so this cannot pass by selection being broken outright.
        expect(selectedNodeID.value).toBe("B")
        expect(chartMock.setOption).toHaveBeenCalled()
        expect(cameraCalls(chartMock.setOption.mock.calls)).toEqual([])
    })

    it("does not call setOption for centering when node has no stored position", async () => {
        const {selectNode, chartMock} = await mountWithChart()

        selectNode("nonexistent")
        await nextTick()
        await nextTick()

        const focusCalls = cameraCalls(chartMock.setOption.mock.calls)
        expect(focusCalls).toHaveLength(0)
    })
  })

  describe("expandNode", () => {
    function mountWithExpand() {
      const graphRef = makeGraphRef()
      const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data: [
          {data: {id: "hub", type: "NODE", flow: "hub", namespace: "ns", metadata: {subtype: "ASSET"}}},
          {data: {id: "peer-1", type: "NODE", flow: "peer-1", namespace: "ns", metadata: {subtype: "ASSET"}}},
        ],
        count: 2,
      })
      const expandAssetNode = vi.fn().mockResolvedValue({
        data: [
          {data: {id: "hub", type: "NODE", flow: "hub", namespace: "ns", metadata: {subtype: "ASSET"}}},
          {data: {id: "peer-1", type: "NODE", flow: "peer-1", namespace: "ns", metadata: {subtype: "ASSET"}}},
          {data: {id: "peer-2", type: "NODE", flow: "peer-2", namespace: "ns", metadata: {subtype: "ASSET"}}},
        ],
        count: 3,
      })
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const composable = useDependencies(
            graphRef, FLOW, "hub", {}, fetchAssetDependencies, undefined, true, expandAssetNode,
          )
          return {composable}
        },
      })
      return {wrapper, expandAssetNode, ...(wrapper.vm.composable as ReturnType<typeof useDependencies>)}
    }

    it("merges a hub's expanded relations without duplicating nodes already on screen", async () => {
      const {getElements, expandNode, expandAssetNode} = mountWithExpand()
      await nextTick()
      await nextTick()

      expect(getElements()).toHaveLength(2)

      await expandNode("hub")
      expect(getElements()).toHaveLength(3)
      expect(getElements().filter((el) => el.data.id === "peer-2")).toHaveLength(1)

      // A second expand (e.g. clicking "Load more" again) must not duplicate what's already shown.
      await expandNode("hub")
      expect(getElements()).toHaveLength(3)
      expect(expandAssetNode).toHaveBeenCalledTimes(2)
    })

    it("lays the merged graph out again, seeded with the settled positions, when an expand adds nodes", async () => {
      const chartMock = makeChartMock({"hub": {x: 10, y: 20}, "peer-1": {x: 30, y: 40}})
      const graphRef = makeGraphRef()
      graphRef.value.getEchartsInstance = vi.fn(() => chartMock as unknown as EChartsType)
      const fetchAssetDependencies = vi.fn().mockResolvedValue({
        data: [
          {data: {id: "hub", type: "NODE", flow: "hub", namespace: "ns", metadata: {subtype: "ASSET"}}},
          {data: {id: "peer-1", type: "NODE", flow: "peer-1", namespace: "ns", metadata: {subtype: "ASSET"}}},
        ],
        count: 2,
      })
      const expandAssetNode = vi.fn().mockResolvedValue({
        data: [{data: {id: "peer-2", type: "NODE", flow: "peer-2", namespace: "ns", metadata: {subtype: "ASSET"}}}],
        count: 1,
      })
      vi.useFakeTimers()
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          return {composable: useDependencies(graphRef, FLOW, "hub", {}, fetchAssetDependencies, undefined, true, expandAssetNode)}
        },
      })
      await nextTick()
      await nextTick()
      await vi.runAllTimersAsync()
      vi.useRealTimers()
      const {expandNode, chartNodes, chartLayout} = wrapper.vm.composable as ReturnType<typeof useDependencies>
      expect(chartLayout.value).toBe("none")

      await expandNode("hub")

      expect(chartLayout.value).toBe("force")
      expect(chartNodes.value?.map(({id, x, y}) => ({id, x, y}))).toEqual([
        {id: "hub", x: 10, y: 20},
        {id: "peer-1", x: 30, y: 40},
        {id: "peer-2", x: undefined, y: undefined},
      ])
    })

    function mountWithHubs(expandResult: unknown) {
      const graphRef = makeGraphRef()
      const hub = (id: string, metadata = {}) => ({data: {id, type: "NODE", flow: id, namespace: "ns", metadata: {subtype: "ASSET", collapsed: true, expandable: true, ...metadata}}})
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [hub("hub-a"), hub("hub-b")], count: 2})
      const expandAssetNode = vi.fn().mockImplementation(() => expandResult instanceof Error ? Promise.reject(expandResult) : Promise.resolve(expandResult))
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const composable = useDependencies(graphRef, FLOW, "hub-a", {}, fetchAssetDependencies, undefined, true, expandAssetNode)
          return {composable}
        },
      })
      return {...(wrapper.vm.composable as ReturnType<typeof useDependencies>)}
    }

    const nodeMeta = (getElements: () => {data: {id: string; metadata?: unknown}}[], id: string) =>
      getElements().find((el) => el.data.id === id)?.data.metadata

    it("refreshes only the expanded hub and leaves other collapsed hubs untouched", async () => {
      const plain = (id: string) => ({data: {id, type: "NODE", flow: id, namespace: "ns", metadata: {subtype: "ASSET"}}})
      const {getElements, expandNode} = mountWithHubs({
        data: [plain("hub-a"), plain("hub-b"), plain("peer")],
        count: 3,
      })
      await nextTick()
      await nextTick()

      await expandNode("hub-a")

      expect(nodeMeta(getElements, "hub-a")).not.toHaveProperty("collapsed")
      expect(nodeMeta(getElements, "hub-b")).toMatchObject({collapsed: true, expandable: true})
      expect(getElements().map((el) => el.data.id)).toContain("peer")
    })

    it("updates the expanded hub's own metadata even when no new peer is added", async () => {
      const {getElements, expandNode} = mountWithHubs({
        data: [{data: {id: "hub-a", type: "NODE", flow: "hub-a", namespace: "ns", metadata: {subtype: "ASSET", collapsed: true, expandable: false, exhausted: true}}}],
        count: 1,
      })
      await nextTick()
      await nextTick()

      await expandNode("hub-a")

      expect(nodeMeta(getElements, "hub-a")).toMatchObject({expandable: false, exhausted: true})
      expect(getElements()).toHaveLength(2)
    })

    it("shows an error toast and keeps the graph when the expand request fails", async () => {
      toastError.mockClear()
      const {getElements, expandNode, expandingNodeID} = mountWithHubs(new Error("boom"))
      await nextTick()
      await nextTick()

      await expandNode("hub-a")

      expect(toastError).toHaveBeenCalledTimes(1)
      expect(getElements()).toHaveLength(2)
      expect(expandingNodeID.value).toBeUndefined()
    })

    it("is a no-op when no expandAssetNode was supplied", async () => {
      const graphRef = makeGraphRef()
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [], count: 0})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const composable = useDependencies(graphRef, FLOW, "hub", {}, fetchAssetDependencies)
          return {composable}
        },
      })
      await nextTick()
      const {expandNode, getElements} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      await expandNode("hub")

      expect(getElements()).toHaveLength(0)
    })
  })

  describe("graphTruncated", () => {
    it("reflects the truncated flag from fetchAssetDependencies", async () => {
      const graphRef = makeGraphRef()
      const fetchAssetDependencies = vi.fn().mockResolvedValue({data: [], count: 0, truncated: true})
      const wrapper = mount({
        template: "<div></div>",
        setup() {
          const composable = useDependencies(graphRef, FLOW, "x", {}, fetchAssetDependencies)
          return {composable}
        },
      })
      await nextTick()
      const {graphTruncated} = wrapper.vm.composable as ReturnType<typeof useDependencies>

      expect(graphTruncated.value).toBe(true)
    })
  })

  describe("handlers", () => {
    it("should reset selection when clearSelection is invoked", async () => {
      const {handlers, selectNode, selectedNodeID, getElements} = mountComponentWithUseDependencies()
      await nextTick()

      const firstNode = getElements().find((el) => el.data.type === "NODE")
      if (firstNode) selectNode(firstNode.data.id as string)

      handlers.clearSelection()

      expect(selectedNodeID.value).toBeUndefined()
    })

    it("should call graphRef.fit when fit handler is invoked", async () => {
      const {handlers, graphRef} = mountComponentWithUseDependencies()
      await nextTick()

      handlers.fit()

      expect(graphRef.value.fit).toHaveBeenCalled()
    })

    it("should dim nodes not in highlightShown list", async () => {
      const {handlers, graphNodes, getElements} = mountComponentWithUseDependencies()
      await nextTick()

      const allNodes = getElements().filter((el) => el.data.type === "NODE")
      if (allNodes.length < 2) return // skip if not enough nodes

      const firstId = allNodes[0].data.id as string
      handlers.highlightShown([firstId])

      // All nodes except the highlighted one should have reduced opacity.
      const dimmedNode = graphNodes.value.find((n) => n.id !== firstId)
      expect(dimmedNode?.itemStyle?.opacity).toBeLessThan(1)
    })
  })
})

it("should transform API response to dependency elements", () => {
  const response = {
    nodes: [{uid: "n1", id: "f1", namespace: "ns"}],
    edges: [{source: "n1", target: "n2"}],
  }

  const elements = transformResponse(response, FLOW)
  const node = elements[0].data as Node
  const edge = elements[1].data as Edge

  expect(elements).toHaveLength(2)
  expect(node.id).toBe("n1")
  expect(edge.source).toBe("n1")
  expect(edge.target).toBe("n2")
})
