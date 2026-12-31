import {describe, it, expect, vi, beforeEach} from "vitest"
import {setActivePinia, createPinia} from "pinia"

const flowStore = {
    isCreating: false,
    isAllowedEdit: true,
    haveChange: true,
    flowErrors: undefined as unknown,
    flow: {id: "f", namespace: "ns", revision: 3, inputs: []} as Record<string, unknown>,
    saveAll: vi.fn(),
    saveAsDraft: vi.fn(),
    loadGraph: vi.fn(),
}
const triggerExecution = vi.fn()
const push = vi.fn()
const messageBox = vi.fn()

vi.mock("./flow", () => ({
    useFlowStore: () => flowStore,
    isSuccessfulFlowSaveOutcome: (o: string) => o === "saved" || o === "redirect_to_update",
}))

vi.mock("./executions", () => ({
    useExecutionsStore: () => ({triggerExecution}),
}))

vi.mock("./fileExplorer", () => ({
    useFileExplorerStore: () => ({loadNodes: vi.fn()}),
}))

vi.mock("@kestra-io/design-system", () => ({
    State: {KILLING: "KILLING", RUNNING: "RUNNING", RESTARTED: "RESTARTED", CREATED: "CREATED"},
    isDeepEqual: () => true,
    KsMessageBox: messageBox,
}))

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {tenant: "main"}, query: {}}),
    useRouter: () => ({push, replace: vi.fn()}),
}))

const loadStore = async () => {
    const {usePlaygroundStore} = await import("./playground")
    return usePlaygroundStore()
}

describe("playground run saves a draft", () => {
    beforeEach(() => {
        vi.resetModules()
        vi.clearAllMocks()
        setActivePinia(createPinia())
        flowStore.isCreating = false
        flowStore.saveAsDraft.mockResolvedValue("saved")
        flowStore.loadGraph.mockResolvedValue(undefined)
        triggerExecution.mockResolvedValue({id: "e1", state: {current: "CREATED"}})
        push.mockResolvedValue(undefined)
        messageBox.mockResolvedValue("confirm")
        flowStore.haveChange = true
    })

    it("saves unsaved edits as a draft rather than publishing them", async () => {
        const store = await loadStore()

        await store.runUntilTask("a")

        expect(messageBox).toHaveBeenCalledOnce()
        expect(flowStore.saveAsDraft).toHaveBeenCalledOnce()
        expect(flowStore.saveAll).not.toHaveBeenCalled()
        expect(triggerExecution).toHaveBeenCalledWith(expect.objectContaining({kind: "PLAYGROUND", revision: 3}))
    })

    it("saves a new flow as a draft once confirmed and reopens the playground on its edit page", async () => {
        flowStore.isCreating = true
        flowStore.saveAsDraft.mockResolvedValue("redirect_to_update")
        const store = await loadStore()
        let readyWhenNavigating: boolean | undefined
        push.mockImplementation(async () => {
            readyWhenNavigating = store.readyToStart
        })

        await store.runUntilTask("a")

        expect(flowStore.saveAsDraft).toHaveBeenCalledOnce()
        expect(flowStore.saveAll).not.toHaveBeenCalled()
        expect(push).toHaveBeenCalledWith(expect.objectContaining({name: "flows/update/edit"}))
        expect(push.mock.calls[0][0].query).toBeUndefined()
        expect(readyWhenNavigating).toBe(true)

        flowStore.isCreating = false
        store.runPendingRun()
        await vi.waitFor(() => expect(triggerExecution).toHaveBeenCalledOnce())
    })

    it("lets the user retry when saving a new flow fails", async () => {
        flowStore.isCreating = true
        flowStore.saveAsDraft.mockRejectedValue(new Error("invalid"))
        const store = await loadStore()

        await expect(store.runUntilTask("a")).rejects.toThrow("invalid")

        expect(push).not.toHaveBeenCalled()
        expect(store.readyToStart).toBe(true)
    })

    it("neither saves nor runs when the user declines the draft save", async () => {
        messageBox.mockRejectedValue("cancel")
        const store = await loadStore()

        await store.runUntilTask("a")

        expect(flowStore.saveAsDraft).not.toHaveBeenCalled()
        expect(triggerExecution).not.toHaveBeenCalled()
        expect(store.readyToStart).toBe(true)
    })

    it("runs a saved flow without asking", async () => {
        flowStore.haveChange = false
        const store = await loadStore()

        await store.runUntilTask("a")

        expect(messageBox).not.toHaveBeenCalled()
        expect(triggerExecution).toHaveBeenCalledOnce()
    })
})
