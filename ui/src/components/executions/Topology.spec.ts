import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn(), beforeEach: vi.fn(), afterEach: vi.fn()}),
}))

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn()}),
}))

vi.mock("../inputs/LowCodeEditor.vue", async () => {
    const {defineComponent} = await import("vue")
    return {default: defineComponent({name: "LowCodeEditorStub", emits: ["expand-subflow"], template: "<div data-test='low-code-editor' />"})}
})

const {useExecutionsStore} = await import("../../stores/executions")
const {useFlowStore} = await import("../../stores/flow")
const Topology = (await import("./Topology.vue")).default

const LOOP_TYPE = "io.kestra.plugin.core.flow.Loop"

const flowGraph = {
    nodes: [
        {uid: "per_region", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "per_region", type: LOOP_TYPE}},
        {uid: "per_region.call", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "call", type: "io.kestra.plugin.core.flow.Subflow"}},
    ],
    edges: [],
    clusters: [{cluster: {uid: "cluster_per_region", type: "io.kestra.core.models.hierarchies.GraphCluster", taskNode: {uid: "per_region", task: {type: LOOP_TYPE}}}}],
}

const iteration = (id: string) => ({
    id,
    state: {current: "SUCCESS"},
    taskRunList: [{id: `${id}-call`, executionId: "root", taskId: "call", state: {current: "RUNNING"}}],
})

const child = (id: string, taskRunId: string) => ({id, trigger: {variables: {taskRunId}}})

type Setup = {taskRunList?: unknown[]; graph?: unknown; children?: ReturnType<typeof child>[]; loadFlow?: ReturnType<typeof vi.fn>; kind?: string}

function setup({
    taskRunList = [{id: "loop-run", taskId: "per_region", state: {current: "SUCCESS"}}],
    graph = flowGraph,
    children = [],
    loadFlow = vi.fn().mockResolvedValue(undefined),
    kind = "NORMAL",
}: Setup = {}) {
    const store = useExecutionsStore()
    store.execution = {id: "root", namespace: "ns", flowId: "flow", kind, state: {current: "SUCCESS"}, taskRunList} as never
    store.flowGraph = graph as never
    store.loadAugmentedGraph = vi.fn().mockResolvedValue(graph) as never
    store.findExecutions = vi.fn(() => Promise.resolve({results: children, total: children.length})) as never
    const subscriptions: {executionId: string; close: ReturnType<typeof vi.fn>}[] = []
    store.subscribeToExecution = vi.fn((executionId: string) => {
        const subscription = {executionId, close: vi.fn()}
        subscriptions.push(subscription)
        return subscription
    }) as never
    const flowStore = useFlowStore()
    flowStore.loadFlow = loadFlow as never

    const wrapper = i18nMount(Topology)
    const expand = (subflows: string[]) => wrapper.findComponent({name: "LowCodeEditorStub"}).vm.$emit("expand-subflow", subflows)
    return {store, subscriptions, wrapper, expand}
}

describe("executions/Topology flow source", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
    })

    it("loads the flow source as optional, so a viewer without access to the flow sees no error", async () => {
        const loadFlow = vi.fn().mockResolvedValue({})

        setup({loadFlow})
        await flushPromises()

        expect(loadFlow).toHaveBeenCalledWith({namespace: "ns", id: "flow", optional: true})
    })
})

describe("executions/Topology subflow expanded inside a loop", () => {
    beforeEach(() => {
        vi.useFakeTimers()
        setActivePinia(createPinia())
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it("shouldNotFollowAnyExecutionNorRetryWhileTheLoopIsUnscoped", async () => {
        const {store, expand} = setup()
        await flushPromises()

        expand(["per_region.call"])
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5_000)

        expect(store.subscribeToExecution).not.toHaveBeenCalled()
        expect(vi.getTimerCount()).toBe(0)
    })

    it("shouldFollowTheSubflowRunOfTheScopedIterationAndSwitchWithTheScope", async () => {
        const {store, subscriptions, expand} = setup()
        await flushPromises()
        expand(["per_region.call"])
        await flushPromises()

        vi.mocked(store.findExecutions).mockResolvedValue({results: [child("child-0", "it-0-call"), child("child-1", "it-1-call")], total: 2} as never)

        store.setScopedIterations({per_region: iteration("it-0")} as never)
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0"])

        store.setScopedIterations({per_region: iteration("it-1")} as never)
        await flushPromises()

        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0", "child-1"])
        expect(subscriptions[0].close).toHaveBeenCalled()
    })

    it("shouldIgnoreAChildLookupThatResolvesAfterTheLoopScopeIsCleared", async () => {
        const {store, expand} = setup()
        await flushPromises()
        expand(["per_region.call"])
        await flushPromises()

        let resolveLookup: (value: unknown) => void = () => {}
        vi.mocked(store.findExecutions).mockReturnValue(new Promise((resolve) => {
            resolveLookup = resolve
        }) as never)
        store.setScopedIterations({per_region: iteration("it-0")} as never)
        await flushPromises()

        store.setScopedIterations({} as never)
        await flushPromises()
        resolveLookup({results: [child("child-0", "it-0-call")], total: 1})
        await flushPromises()

        expect(store.subscribeToExecution).not.toHaveBeenCalled()
    })
})

describe("executions/Topology expanded subflow", () => {
    const subflowGraph = {
        nodes: [{uid: "call_child", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "call_child", type: "io.kestra.plugin.core.flow.Subflow"}}],
        edges: [],
        clusters: [],
    }
    const subflowRun = (state: string) => ({id: "call-run", executionId: "root", taskId: "call_child", state: {current: state, startDate: "2026-10-28T10:00:00Z"}})

    beforeEach(() => {
        vi.useFakeTimers()
        setActivePinia(createPinia())
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it.each(["SUCCESS", "FAILED", "RUNNING"])("shouldFollowTheChildExecutionTriggeredByTheSubflowRunWhenIt%s", async (state) => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [subflowRun(state)],
            graph: subflowGraph,
            children: [child("other-child", "other-run"), child("child", "call-run")],
        })
        await flushPromises()

        expand(["call_child"])
        await flushPromises()

        expect(store.findExecutions).toHaveBeenCalledWith(expect.objectContaining({
            "filters[triggerExecutionId][EQUALS]": "root",
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-10-28T10:00:00Z",
            commit: false,
        }))
        expect(store.findExecutions).not.toHaveBeenCalledWith(expect.objectContaining({"filters[kind][IN]": expect.anything()}))
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child"])
    })

    it.each(["TEST", "PLAYGROUND"])("shouldSearchTheChildAmongExecutionsOfTheSameKindWhenTheParentIs%s", async (kind) => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [subflowRun("SUCCESS")],
            graph: subflowGraph,
            children: [child("child", "call-run")],
            kind,
        })
        await flushPromises()

        expand(["call_child"])
        await flushPromises()

        expect(store.findExecutions).toHaveBeenCalledWith(expect.objectContaining({"filters[kind][IN]": kind}))
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child"])
    })

    it("shouldPageThroughLaterChildrenToFindTheChildOfAFinishedSubflow", async () => {
        const laterChildren = Array.from({length: 100}, (_, index) => child(`later-${index}`, `later-run-${index}`))
        const {store, subscriptions, expand} = setup({taskRunList: [subflowRun("SUCCESS")], graph: subflowGraph})
        vi.mocked(store.findExecutions).mockImplementation((({page}: {page: number}) => Promise.resolve(
            page === 1 ? {results: laterChildren, total: 101} : {results: [child("child", "call-run")], total: 101},
        )) as never)
        await flushPromises()

        expand(["call_child"])
        await flushPromises()

        expect(store.findExecutions).toHaveBeenCalledTimes(2)
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child"])
    })

    it("shouldBackOffBetweenLookupsWhileARunningSubflowHasNoChildYet", async () => {
        const {store, expand} = setup({taskRunList: [subflowRun("RUNNING")], graph: subflowGraph})
        await flushPromises()

        expand(["call_child"])
        await flushPromises()
        await vi.advanceTimersByTimeAsync(500)
        expect(store.findExecutions).toHaveBeenCalledTimes(2)

        await vi.advanceTimersByTimeAsync(500)
        expect(store.findExecutions).toHaveBeenCalledTimes(2)

        await vi.advanceTimersByTimeAsync(500)
        expect(store.findExecutions).toHaveBeenCalledTimes(3)
    })

    it("shouldRetryUntilTheChildExecutionOfARunningSubflowIsFound", async () => {
        const {store, subscriptions, expand} = setup({taskRunList: [subflowRun("RUNNING")], graph: subflowGraph})
        await flushPromises()

        expand(["call_child"])
        await flushPromises()
        expect(store.subscribeToExecution).not.toHaveBeenCalled()

        vi.mocked(store.findExecutions).mockResolvedValue({results: [child("child", "call-run")], total: 1} as never)
        await vi.advanceTimersByTimeAsync(500)

        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child"])
    })

    it("shouldStopLookingWhenAFinishedSubflowHasNoChildExecution", async () => {
        const {store, expand} = setup({taskRunList: [subflowRun("SUCCESS")], graph: subflowGraph})
        await flushPromises()

        expand(["call_child"])
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5_000)

        expect(store.findExecutions).toHaveBeenCalledTimes(1)
        expect(store.subscribeToExecution).not.toHaveBeenCalled()
    })
})

describe("executions/Topology subflow inside ForEach or Parallel", () => {
    const forEachGraph = {
        nodes: [
            {uid: "each", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "each", type: "io.kestra.plugin.core.flow.ForEach"}},
            {uid: "each.call", type: "io.kestra.core.models.hierarchies.GraphTask", task: {id: "call", type: "io.kestra.plugin.core.flow.Subflow"}},
        ],
        edges: [],
        clusters: [],
    }
    const callRun = (index: number, state: string) => ({
        id: `call-run-${index}`,
        executionId: "root",
        taskId: "call",
        value: `value-${index}`,
        state: {current: state, startDate: `2026-10-28T10:0${index}:00Z`, endDate: state === "RUNNING" ? undefined : `2026-10-28T10:0${index}:30Z`},
    })
    const allChildren = [child("child-2", "call-run-2"), child("child-1", "call-run-1"), child("child-0", "call-run-0")]

    beforeEach(() => {
        vi.useFakeTimers()
        setActivePinia(createPinia())
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it("shouldFollowTheChildOfTheLastRunInsteadOfTheFirstOnceAllRunsAreFinished", async () => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [callRun(0, "SUCCESS"), callRun(1, "FAILED"), callRun(2, "SUCCESS")],
            graph: forEachGraph,
            children: allChildren,
        })
        await flushPromises()

        expand(["each.call"])
        await flushPromises()

        expect(store.findExecutions).toHaveBeenCalledWith(expect.objectContaining({
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-10-28T10:02:00Z",
            "filters[endDate][LESS_THAN_OR_EQUAL_TO]": "2026-10-28T10:02:30Z",
        }))
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-2"])
    })

    it("shouldFollowTheChildOfTheRunInProgress", async () => {
        const {subscriptions, expand} = setup({
            taskRunList: [callRun(0, "SUCCESS"), callRun(1, "RUNNING"), callRun(2, "SUCCESS")],
            graph: forEachGraph,
            children: allChildren,
        })
        await flushPromises()

        expand(["each.call"])
        await flushPromises()

        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-1"])
    })

    it("shouldNotBoundTheSearchByAnEndDateWhileTheRunIsInProgress", async () => {
        const {store, expand} = setup({
            taskRunList: [callRun(0, "SUCCESS"), callRun(1, "RUNNING")],
            graph: forEachGraph,
            children: allChildren,
        })
        await flushPromises()

        expand(["each.call"])
        await flushPromises()

        expect(store.findExecutions).toHaveBeenCalledWith(expect.objectContaining({
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-10-28T10:01:00Z",
            "filters[endDate][LESS_THAN_OR_EQUAL_TO]": undefined,
        }))
    })

    it("shouldSwitchToTheChildOfTheNextRunWhenItStarts", async () => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [callRun(0, "RUNNING")],
            graph: forEachGraph,
            children: allChildren,
        })
        await flushPromises()
        expand(["each.call"])
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0"])

        store.execution = {...store.execution, taskRunList: [callRun(0, "SUCCESS"), callRun(1, "RUNNING")]} as never
        await flushPromises()

        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0", "child-1"])
        expect(subscriptions[0].close).toHaveBeenCalled()
    })

    it("shouldFollowTheCurrentRunWhenASubflowIsExpandedAgainAfterBeingCollapsed", async () => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [callRun(0, "RUNNING")],
            graph: forEachGraph,
            children: allChildren,
        })
        const root = store.execution
        await flushPromises()
        expand(["each.call"])
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0"])

        expand([])
        await flushPromises()
        store.execution = {...root, taskRunList: [callRun(0, "SUCCESS"), callRun(1, "RUNNING")]} as never
        await flushPromises()
        expand(["each.call"])
        await flushPromises()

        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-0", "child-1"])
    })

    it("shouldKeepFollowingARunStillInProgressWhenAnotherRunStarts", async () => {
        const {store, subscriptions, expand} = setup({
            taskRunList: [callRun(0, "RUNNING"), callRun(1, "RUNNING")],
            graph: forEachGraph,
            children: allChildren,
        })
        const root = store.execution
        await flushPromises()
        expand(["each.call"])
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-1"])

        store.execution = {...root, taskRunList: [callRun(0, "RUNNING"), callRun(1, "RUNNING"), callRun(2, "RUNNING")]} as never
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-1"])

        store.execution = {...root, taskRunList: [callRun(0, "RUNNING"), callRun(1, "SUCCESS"), callRun(2, "RUNNING")]} as never
        await flushPromises()
        expect(subscriptions.map((subscription) => subscription.executionId)).toEqual(["child-1", "child-2"])
    })

    it("shouldStopPagingAfterAFewPagesWhenTheChildOfAFinishedRunIsNotFound", async () => {
        const unrelatedChildren = Array.from({length: 100}, (_, index) => child(`other-${index}`, `other-run-${index}`))
        const {store, expand} = setup({taskRunList: [callRun(0, "SUCCESS")], graph: forEachGraph, children: unrelatedChildren})
        await flushPromises()

        expand(["each.call"])
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5_000)

        expect(store.findExecutions).toHaveBeenCalledTimes(5)
        expect(store.subscribeToExecution).not.toHaveBeenCalled()
    })
})
