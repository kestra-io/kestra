import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"

const route = await vi.hoisted(async () => {
    const {reactive} = await import("vue")
    return reactive({query: {}, params: {tenant: "main"}})
})

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), replace: vi.fn(), beforeEach: vi.fn(), afterEach: vi.fn()}),
}))

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn()}),
}))

const latestExecutions = vi.hoisted(() => vi.fn())
const {flowSearch, executionSearch} = vi.hoisted(() => ({flowSearch: vi.fn(), executionSearch: vi.fn()}))

vi.mock("@kestra-io/kestra-sdk/flows", () => ({
    searchFlows: (params?: unknown) => flowSearch(params),
    flow: vi.fn(),
    validateFlows: vi.fn(() => Promise.resolve([{}])),
}))

vi.mock("@kestra-io/kestra-sdk/executions", () => ({
    latestExecutions,
    searchExecutions: (params?: unknown) => executionSearch(params),
    execution: vi.fn(),
}))

vi.mock("../../../src/utils/toast", () => ({
    makeToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), deleted: vi.fn()}),
    useToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), deleted: vi.fn()}),
}))

// static imports: the store modules drag in heavy singletons (e.g. Monaco), which re-registering
// through vi.resetModules() would throw on
const {useAuthStore} = await import("override/stores/auth")
const {useFlowStore} = await import("../../../src/stores/flow")
const {useExecutionsStore} = await import("../../../src/stores/executions")

const page = (ids: string[]) => ({results: ids.map(id => ({id, namespace: "ns"})), total: ids.length})

describe("list search ordering", () => {
    beforeEach(() => {
        route.params.tenant = "main"
        setActivePinia(createPinia())
        latestExecutions.mockReset()
        flowSearch.mockReset()
        executionSearch.mockReset()
    })

    it.each(["tenant", "user"])("discards cached and pending executions when the %s changes", async context => {
        const store = useFlowStore()
        let finish!: (value: unknown) => void
        const pending = new Promise(resolve => { finish = resolve })
        flowSearch.mockResolvedValue(page(["same-id"]))
        latestExecutions.mockResolvedValueOnce([{id: "cached"}]).mockReturnValueOnce(pending)
        await store.findFlows({includeLatestExecutions: true})
        await store.findFlows({includeLatestExecutions: true})
        expect(store.flowsLatestExecutions).toEqual([{id: "cached"}])

        if (context === "tenant") route.params.tenant = "other"
        else useAuthStore().user = undefined
        expect(store.flowsLatestExecutions).toEqual([])
        expect(store.flows).toBeUndefined()
        expect(store.total).toBe(0)
        finish([{id: "late"}])
        await pending
        expect(store.flowsLatestExecutions).toEqual([])
    })

    it("keeps the newest execution status when the previous page responds last", async () => {
        const store = useFlowStore()
        let finish!: (value: unknown) => void
        const stale = new Promise(resolve => { finish = resolve })
        flowSearch.mockResolvedValue(page(["flow"]))
        latestExecutions.mockReturnValueOnce(stale).mockResolvedValueOnce([{id: "new"}])

        await store.findFlows({includeLatestExecutions: true})
        await store.findFlows({includeLatestExecutions: true})
        finish([{id: "old"}])
        await stale

        expect(store.flowsLatestExecutions).toEqual([{id: "new"}])
    })

    it("does not invalidate the visible page when counting flows", async () => {
        const store = useFlowStore()
        let finish!: (value: unknown) => void
        flowSearch.mockReturnValueOnce(new Promise(resolve => { finish = resolve })).mockResolvedValueOnce(page(["other"]))
        const pending = store.findFlows({page: 1})
        await store.findFlows({onlyTotal: true})
        finish(page(["visible"]))
        await pending
        expect(store.flows?.[0].id).toBe("visible")
    })

    it("drops an executions search that answers after a newer one", async () => {
        const store = useExecutionsStore()

        let resolveStale: (value: unknown) => void = () => {}
        let first = true
        executionSearch.mockImplementation(() => {
            if (first) {
                first = false
                return new Promise((resolve) => {
                    resolveStale = resolve
                })
            }
            return Promise.resolve(page(["newest"]))
        })

        const stale = store.findExecutions({page: 1, size: 25})
        const newest = store.findExecutions({page: 1, size: 25})
        resolveStale(page(["stale"]))
        await Promise.all([stale, newest])

        expect(store.executions?.map(execution => execution.id)).toEqual(["newest"])
        expect(store.total).toBe(1)
    })

    it("drops a flows search that answers after a newer one", async () => {
        const store = useFlowStore()

        let resolveStale: (value: unknown) => void = () => {}
        let first = true
        flowSearch.mockImplementation(() => {
            if (first) {
                first = false
                return new Promise((resolve) => {
                    resolveStale = resolve
                })
            }
            return Promise.resolve(page(["newest"]))
        })

        const stale = store.findFlows({page: 1, size: 25})
        const newest = store.findFlows({page: 1, size: 25})
        resolveStale(page(["stale"]))
        await Promise.all([stale, newest])

        expect(store.flows?.map(flow => flow.id)).toEqual(["newest"])
        expect(store.total).toBe(1)
    })

    it("still commits an in-flight executions search when a non-committing fetch runs in between", async () => {
        const store = useExecutionsStore()

        let resolveSearch: (value: unknown) => void = () => {}
        executionSearch.mockImplementationOnce(() => new Promise((resolve) => {
            resolveSearch = resolve
        })).mockImplementationOnce(() => Promise.resolve(page(["drill-down"])))

        const inFlight = store.findExecutions({page: 1, size: 25})
        await store.findExecutions({page: 1, size: 25, commit: false})
        resolveSearch(page(["list"]))
        await inFlight

        expect(store.executions?.map(execution => execution.id)).toEqual(["list"])
    })

    it("still commits an in-flight flows search when a non-committing fetch runs in between", async () => {
        const store = useFlowStore()

        let resolveSearch: (value: unknown) => void = () => {}
        flowSearch.mockImplementationOnce(() => new Promise((resolve) => {
            resolveSearch = resolve
        })).mockImplementationOnce(() => Promise.resolve(page(["drill-down"])))

        const inFlight = store.findFlows({page: 1, size: 25})
        await store.findFlows({page: 1, size: 25, commit: false})
        resolveSearch(page(["list"]))
        await inFlight

        expect(store.flows?.map(flow => flow.id)).toEqual(["list"])
    })
})
