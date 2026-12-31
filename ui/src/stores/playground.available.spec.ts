import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"

const {flowStore, route, replace} = vi.hoisted(() => ({
    flowStore: {} as Record<string, unknown>,
    route: {name: "flows/update/edit", params: {}, query: {} as Record<string, string>},
    replace: vi.fn(),
}))

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), replace}),
}))
vi.mock("./flow", () => ({useFlowStore: () => flowStore, isSuccessfulFlowSaveOutcome: () => true}))
vi.mock("./executions", () => ({useExecutionsStore: () => ({execution: undefined, triggerExecution: vi.fn()})}))
vi.mock("./fileExplorer", () => ({useFileExplorerStore: () => ({loadNodes: vi.fn()})}))
vi.mock("@kestra-io/design-system", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/design-system")>(),
    KsMessageBox: vi.fn().mockResolvedValue("confirm"),
}))
vi.mock("./productTour", () => ({useProductTourStore: () => ({isGuidedActive: false})}))

const {usePlaygroundStore} = await import("./playground")

describe("playground availability", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        localStorage.clear()
        replace.mockReset()
        route.query = {}
        Object.assign(flowStore, {
            flow: {id: "f", namespace: "ns", revision: 1, inputs: [], deleted: false},
            isAllowedEdit: true,
            haveChange: false,
            flowErrors: undefined,
            isCreating: false,
            saveAsDraft: vi.fn().mockResolvedValue("saved"),
            loadGraph: vi.fn().mockResolvedValue(undefined),
        })
    })

    it("is unavailable to a user who cannot edit the flow", () => {
        flowStore.isAllowedEdit = false

        expect(usePlaygroundStore().available).toBe(false)
    })

    it("is unavailable on a deleted flow", () => {
        flowStore.flow = {...flowStore.flow as object, deleted: true}

        expect(usePlaygroundStore().available).toBe(false)
    })

    it("is unavailable when the editor playground setting is off", () => {
        localStorage.setItem("editorPlayground", "false")

        expect(usePlaygroundStore().available).toBe(false)
    })

    it("neither saves nor runs anything from a link carrying a run request", async () => {
        route.query = {runUntilTaskId: "t1", runDownstreamTasks: "true"}
        const store = usePlaygroundStore()

        store.runPendingRun()
        await Promise.resolve()

        expect(store.openTabRequest).toBe(0)
        expect(flowStore.saveAsDraft).not.toHaveBeenCalled()
    })

    it("does not run a pending run on a flow other than the one it was saved for", async () => {
        flowStore.isCreating = true
        const store = usePlaygroundStore()
        await store.runUntilTask("t1")
        flowStore.isCreating = false
        flowStore.flow = {...flowStore.flow as object, id: "other"}
        vi.mocked(flowStore.saveAsDraft as () => void).mockClear()

        store.runPendingRun()

        expect(flowStore.saveAsDraft).not.toHaveBeenCalled()
    })

    it("asks for the Playground tab on every run, even one that cannot start", async () => {
        const warn = vi.spyOn(console, "warn").mockImplementation(() => {})
        flowStore.haveChange = true
        flowStore.flowErrors = ["invalid"]
        const store = usePlaygroundStore()

        await store.runUntilTask("t1")

        expect(store.openTabRequest).toBe(1)
        expect(warn).toHaveBeenCalled()
        warn.mockRestore()
    })
})
