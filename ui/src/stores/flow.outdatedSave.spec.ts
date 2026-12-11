import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import {KsMessageBox} from "@kestra-io/design-system"
import type {Flow} from "./flow"

const axiosGet = vi.fn()
const axiosPost = vi.fn()
const axiosPut = vi.fn()
const validateFlows = vi.fn<typeof FlowsAPI.validateFlows>()
const updateFlow = vi.fn<typeof FlowsAPI.updateFlow>()
const getFlow = vi.fn<typeof FlowsAPI.flow>()
const createFlow = vi.fn<typeof FlowsAPI.createFlow>()
const CONFIRMED = "confirm" as unknown as Awaited<ReturnType<typeof KsMessageBox>>

vi.mock("nprogress", () => ({
    start: vi.fn(),
    done: vi.fn(),
    set: vi.fn(),
    inc: vi.fn(),
}))

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}}),
    useRouter: () => ({
        push: vi.fn(),
        replace: vi.fn(),
        beforeEach: vi.fn(),
        afterEach: vi.fn(),
    }),
}))

vi.mock("@kestra-io/kestra-sdk", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/kestra-sdk")>(),
    useClient: () => ({
        get: axiosGet,
        post: axiosPost,
        put: axiosPut,
        patch: vi.fn(),
        delete: vi.fn(),
    }),
}))

// validateFlow()/saveFlow() go through the SDK's flows submodule, not useClient()'s axios instance
vi.mock("@kestra-io/kestra-sdk/flows", () => ({
    validateFlows: (...args: Parameters<typeof FlowsAPI.validateFlows>) => validateFlows(...args),
    updateFlow: (...args: Parameters<typeof FlowsAPI.updateFlow>) => updateFlow(...args),
    flow: (...args: Parameters<typeof FlowsAPI.flow>) => getFlow(...args),
    createFlow: (...args: Parameters<typeof FlowsAPI.createFlow>) => createFlow(...args),
}))

vi.mock("@kestra-io/design-system", async (importOriginal) => {
    const actual = await importOriginal<typeof import("@kestra-io/design-system")>()
    const KsNotification = Object.assign(vi.fn(() => ({close: vi.fn()})), {closeAll: vi.fn()})
    return {...actual, KsMessageBox: vi.fn(), KsNotification}
})

const FLOW_YAML = [
    "id: my-flow",
    "namespace: my.ns",
    "tasks:",
    "  - id: t1",
    "    type: io.kestra.plugin.core.log.Log",
    "    message: hello",
].join("\n")

async function setupOutdatedStore() {
    const {useFlowStore} = await import("./flow")
    const store = useFlowStore()

    const flow: Flow = {id: "my-flow", namespace: "my.ns", revision: 1, source: FLOW_YAML}
    store.flow = flow
    store.flowYaml = FLOW_YAML
    store.flowYamlOrigin = ""
    store.isCreating = false

    return store
}

describe("flow store outdated save confirmation", () => {
    beforeEach(() => {
        vi.resetModules()
        vi.mocked(KsMessageBox).mockReset()
        axiosGet.mockReset()
        axiosPost.mockReset()
        axiosPut.mockReset()
        validateFlows.mockReset()
        updateFlow.mockReset()
        getFlow.mockReset()
        createFlow.mockReset()
        getFlow.mockResolvedValue({id: "my-flow", namespace: "my.ns", revision: 2, source: FLOW_YAML, disabled: false, draft: false, deleted: false, tasks: []})

        // /flows/validate -> backend flags the in-progress edit as outdated
        validateFlows.mockResolvedValue([{index: 0, outdated: true}])
        // /flows/{ns}/{id} (save) -> succeeds
        updateFlow.mockResolvedValue({
            id: "my-flow",
            namespace: "my.ns",
            revision: 2,
            source: FLOW_YAML,
            disabled: false,
            draft: false,
            deleted: false,
            tasks: [],
        })

        setActivePinia(createPinia())
        localStorage.clear()
    })

    it("prompts before overwriting an outdated revision and aborts on cancel", async () => {
        vi.mocked(KsMessageBox).mockRejectedValue(new Error("cancel"))

        const store = await setupOutdatedStore()
        const outcome = await store.saveAll()

        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow).not.toHaveBeenCalled()
        expect(outcome).toBe("no_op")
    })

    it("overwrites the outdated revision when the prompt is confirmed", async () => {
        // Element Plus types this resolved value as an intersection that no literal test value satisfies.
        vi.mocked(KsMessageBox).mockResolvedValue(CONFIRMED)

        const store = await setupOutdatedStore()
        const outcome = await store.saveAll()

        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow).toHaveBeenCalledTimes(1)
        expect(outcome).toBe("saved")
    })

    it("does not prompt when the edited revision is up to date", async () => {
        validateFlows.mockResolvedValue([{index: 0, outdated: false}])

        const store = await setupOutdatedStore()
        const outcome = await store.saveAll()

        expect(KsMessageBox).not.toHaveBeenCalled()
        expect(updateFlow).toHaveBeenCalledTimes(1)
        expect(outcome).toBe("saved")
    })

    it("validates a queued edit against the revision returned by the preceding write", async () => {
        const store = await setupOutdatedStore()
        validateFlows.mockResolvedValue([{index: 0, outdated: false}])
        vi.mocked(KsMessageBox).mockRejectedValue(new Error("cancel"))
        const firstResponse = {
            id: "my-flow", namespace: "my.ns", revision: 2, source: FLOW_YAML,
            disabled: false, draft: false, deleted: false, tasks: [],
        }
        let finishFirstSave!: (flow: typeof firstResponse) => void
        updateFlow.mockReturnValueOnce(new Promise(resolve => {
            finishFirstSave = resolve
        }))

        const firstSave = store.saveAll()
        await flushPromises()
        store.flowYaml = `${FLOW_YAML}\n# queued edit\n`
        const queuedSave = store.saveAll()
        await flushPromises()
        validateFlows.mockResolvedValue([{index: 0, outdated: true}])
        const duplicateSave = store.saveAll()

        finishFirstSave(firstResponse)
        await expect(firstSave).resolves.toBe("saved")
        await expect(Promise.all([queuedSave, duplicateSave])).resolves.toEqual(["no_op", "no_op"])

        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow).toHaveBeenCalledTimes(1)
        expect(validateFlows.mock.calls.at(-1)?.[0].body).toBe(`revision: 3\n${store.flowYaml}`)
        expect(store.haveChange).toBe(true)
    })

    it.each([true, false])("shares an open publish confirmation with same-source saves (confirm=%s)", async confirmed => {
        const store = await setupOutdatedStore()
        store.flow!.draft = true
        let close!: () => void
        vi.mocked(KsMessageBox).mockReturnValueOnce(new Promise((resolve, reject) => {
            close = () => confirmed ? resolve(CONFIRMED) : reject("cancel")
        }))

        const publish = store.publishDraft()
        await flushPromises()
        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        const implicit = store.saveAll()
        const draft = store.saveAsDraft()
        close()

        const outcome = confirmed ? "saved" : "no_op"
        await expect(Promise.all([publish, implicit, draft])).resolves.toEqual([outcome, outcome, outcome])
        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow.mock.calls.map(([request]) => request.draft)).toEqual(confirmed ? [false] : [])
    })

    it("keeps the next edit independent of a cancelled confirmation", async () => {
        const store = await setupOutdatedStore()
        let cancel!: () => void
        vi.mocked(KsMessageBox).mockImplementationOnce(() => new Promise((_, reject) => {
            cancel = () => reject("cancel")
        })).mockResolvedValueOnce(CONFIRMED)

        const first = store.saveAll()
        await flushPromises()
        store.flowYaml += "\n# next edit"
        const second = store.saveAll()
        cancel()

        await expect(Promise.all([first, second])).resolves.toEqual(["no_op", "saved"])
        expect(KsMessageBox).toHaveBeenCalledTimes(2)
        expect(updateFlow.mock.calls.map(([request]) => request.body)).toEqual([store.flowYaml])
    })

    it("skips the outdated confirmation modal when switching flows during the existence check", async () => {
        const store = await setupOutdatedStore()
        type ApiFlow = Awaited<ReturnType<typeof FlowsAPI.flow>>
        let finishCheck!: (flow: ApiFlow) => void
        const otherSource = FLOW_YAML.replace("id: my-flow", "id: other-flow")
        const otherFlow: ApiFlow = {
            id: "other-flow",
            namespace: "my.ns",
            revision: 1,
            source: otherSource,
            disabled: false,
            draft: false,
            deleted: false,
            tasks: [],
        }
        getFlow
            .mockReturnValueOnce(new Promise<ApiFlow>(resolve => { finishCheck = resolve }))
            .mockResolvedValueOnce(otherFlow)

        const save = store.saveAll()
        await flushPromises()
        expect(getFlow).toHaveBeenCalledTimes(1)
        expect(KsMessageBox).not.toHaveBeenCalled()

        await store.loadFlow({namespace: "my.ns", id: "other-flow"})
        finishCheck({...otherFlow, id: "my-flow", revision: 2, source: FLOW_YAML})

        await expect(save).resolves.toBe("no_op")
        expect(KsMessageBox).not.toHaveBeenCalled()
        expect(updateFlow).not.toHaveBeenCalled()
    })

    it.each([true, false])("respects the overwrite decision during creation (confirm=%s)", async confirmed => {
        const store = await setupOutdatedStore()
        store.isCreating = true
        if (confirmed) vi.mocked(KsMessageBox).mockResolvedValueOnce(CONFIRMED)
        else vi.mocked(KsMessageBox).mockRejectedValueOnce("cancel")

        await expect(store.saveAll()).resolves.toBe(confirmed ? "redirect_to_update" : "no_op")
        expect(updateFlow).toHaveBeenCalledTimes(confirmed ? 1 : 0)
        expect(store.isCreating).toBe(!confirmed)
        expect(store.haveChange).toBe(!confirmed)
    })

    // save() backs the no-code editor's Ctrl+S (useKeyboardSave) and must gate too
    it("prompts and aborts on cancel when saving an outdated revision via save()", async () => {
        vi.mocked(KsMessageBox).mockRejectedValue(new Error("cancel"))

        const store = await setupOutdatedStore()
        const outcome = await store.save()

        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow).not.toHaveBeenCalled()
        expect(outcome).toBe("no_op")
    })

    it("overwrites the outdated revision via save() when the prompt is confirmed", async () => {
        vi.mocked(KsMessageBox).mockResolvedValue(CONFIRMED)

        const store = await setupOutdatedStore()
        const outcome = await store.save()

        expect(KsMessageBox).toHaveBeenCalledTimes(1)
        expect(updateFlow).toHaveBeenCalledTimes(1)
        expect(outcome).toBe("saved")
    })

    describe("when the flow was deleted after it was opened", () => {
        const notFound = {status: 404}

        beforeEach(() => {
            getFlow.mockRejectedValue(notFound)
            updateFlow.mockRejectedValue(notFound)
            createFlow.mockResolvedValue({id: "my-flow", namespace: "my.ns", revision: 3, source: FLOW_YAML, disabled: false, draft: false, deleted: false, tasks: []})
        })

        it("offers to recreate it instead of reporting an outdated revision, and recreates it on confirm", async () => {
            vi.mocked(KsMessageBox).mockResolvedValue(CONFIRMED)

            const store = await setupOutdatedStore()
            const outcome = await store.saveAll()

            expect(KsMessageBox).toHaveBeenCalledTimes(1)
            expect(vi.mocked(KsMessageBox).mock.calls[0][0]).toMatchObject({title: "deleted flow save confirmation.title"})
            expect(createFlow).toHaveBeenCalledWith(expect.objectContaining({body: FLOW_YAML}))
            expect(notFound).toHaveProperty("__kestra_handled", true)
            expect(outcome).toBe("saved")
        })

        it("reports the error when recreating the flow fails", async () => {
            vi.mocked(KsMessageBox).mockResolvedValue(CONFIRMED)
            const conflict = {status: 409, response: {data: {type: "https://kestra.io/problems/entity-already-exists", title: "Conflict", status: 409, detail: "Flow already exists"}}}
            createFlow.mockRejectedValue(conflict)

            const store = await setupOutdatedStore()
            const {useCoreStore} = await import("./core")

            await expect(store.saveAll()).rejects.toBe(conflict)
            expect(useCoreStore().message).toMatchObject({variant: "error", status: 409})
        })

        it("rethrows a failure of the deleted flow check that is not a 404", async () => {
            const serverError = {status: 500}
            getFlow.mockRejectedValue(serverError)

            const store = await setupOutdatedStore()

            await expect(store.saveAll()).rejects.toBe(serverError)
            expect(KsMessageBox).not.toHaveBeenCalled()
            expect(updateFlow).not.toHaveBeenCalled()
        })

        it("keeps the edit in the editor when recreating is declined", async () => {
            vi.mocked(KsMessageBox).mockRejectedValue(new Error("cancel"))

            const store = await setupOutdatedStore()
            const outcome = await store.saveAll()

            expect(createFlow).not.toHaveBeenCalled()
            expect(store.flowYaml).toBe(FLOW_YAML)
            expect(outcome).toBe("blocked")
        })
    })
})
