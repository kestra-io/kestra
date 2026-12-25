import {beforeAll, beforeEach, describe, expect, it, vi} from "vitest"
import {nextTick, reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import type * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import type {Flow} from "./flow"

function makeFlow(draft: boolean): Flow {
    return {id: "f", namespace: "ns", draft, source: ""}
}

// Capture the `draft` param the store sends to the backend on save.
// Typed with varargs so `updateFlow.mock.calls.at(-1)?.[0]` type-checks; an argless
// `vi.fn(() => …)` infers zero-length call tuples and trips TS2493 under vue-tsc.
const updateFlow = vi.fn((..._args: Parameters<typeof FlowsAPI.updateFlow>) => Promise.resolve(makeFlow(false)))
const createFlow = vi.fn((..._args: Parameters<typeof FlowsAPI.createFlow>) => Promise.resolve(makeFlow(false)))
const validateFlows = vi.fn((..._args: Parameters<typeof FlowsAPI.validateFlows>) => Promise.resolve([{}]))
// GET /flows/{namespace}/{id} - used by loadFlow() to fetch a flow's source
const getFlow = vi.fn((..._args: Parameters<typeof FlowsAPI.flow>) => Promise.resolve(makeFlow(true)))
const listFlowRevisions = vi.fn((..._args: Parameters<typeof FlowsAPI.listFlowRevisions>) => Promise.resolve([] as Flow[]))
const generateFlowGraphFromSource = vi.fn((..._args: Parameters<typeof FlowsAPI.generateFlowGraphFromSource>) => Promise.resolve({}))

vi.mock("@kestra-io/kestra-sdk", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/kestra-sdk")>(),
    useClient: () => ({get: vi.fn(() => Promise.resolve({status: 200, data: {}}))}),
}))

// The store reads the route at setup, and here it is created outside any component.
const route = reactive({query: {}, path: "/flows/edit/ns/f"})
vi.mock("vue-router", () => ({useRoute: () => route}))

// saveFlow()/createFlow() and validateFlow() go through the SDK's flows submodule, not
// useClient()'s axios instance
vi.mock("@kestra-io/kestra-sdk/flows", () => ({
    validateFlows,
    updateFlow,
    createFlow,
    flow: getFlow,
    listFlowRevisions,
    generateFlowGraphFromSource,
}))

// Avoid mounting the notification service when notifySaved fires.
vi.mock("../utils/toast", () => ({
    makeToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), deleted: vi.fn()}),
    useToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), deleted: vi.fn()}),
}))

const VALID_FLOW = `id: f
namespace: ns
tasks:
  - id: log
    type: io.kestra.plugin.core.log.Log
    message: hi
`

async function freshStore() {
    const {useFlowStore} = await import("./flow")
    const store = useFlowStore()
    store.flowYaml = VALID_FLOW
    store.isCreating = false
    // saveAll() returns early ("blocked") when flow.value is unset; seed an existing flow so the
    // save path actually reaches the client. draft here is the *current* state the no-arg save reads.
    store.flow = makeFlow(false)
    return store
}

function lastDraftParam() {
    // saveFlow() goes through FlowsAPI.updateFlow({..., draft})
    const call = updateFlow.mock.calls.at(-1)
    return call?.[0]?.draft
}

function lastUpdateFlowCall() {
    return updateFlow.mock.calls.at(-1)?.[0]
}

function deferUpdateFlow() {
    let resolve!: (flow: Flow) => void
    updateFlow.mockReturnValueOnce(new Promise<Flow>(finish => {
        resolve = finish
    }))
    return resolve
}

function deferValidation() {
    let resolve!: (result: Awaited<ReturnType<typeof validateFlows>>) => void
    validateFlows.mockReturnValueOnce(new Promise(finish => {
        resolve = finish
    }))
    return () => resolve([{}])
}

describe("flow draft save — draft resolution per entry point", () => {
    // First import of the flow store pulls in heavy deps (monaco, element-plus — the latter is
    // inlined for the test transform, see vitest.config.unit.js); warm it so no single test pays
    // that cost and trips the default 5s timeout.
    beforeAll(async () => {
        await import("./flow")
    }, 90000)

    beforeEach(() => {
        localStorage.clear()
        updateFlow.mockReset()
        createFlow.mockClear()
        getFlow.mockClear()
        listFlowRevisions.mockReset()
        generateFlowGraphFromSource.mockClear()
        validateFlows.mockReset()
        validateFlows.mockResolvedValue([{}])
        setActivePinia(createPinia())
    })

    it("exposes the save actions on the flow store", async () => {
        const store = await freshStore()
        expect(typeof store.saveAll).toBe("function")
        expect(typeof store.saveAsDraft).toBe("function")
        expect(typeof store.save).toBe("function")
    })

    it("saveAll(false) publishes (draft=false)", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        await store.saveAll(false)
        expect(lastDraftParam())
            .toBe(false)
    })

    it("saveAsDraft() saves as a draft (draft=true)", async () => {
        const store = await freshStore()
        await store.saveAsDraft()
        expect(lastDraftParam())
            .toBe(true)
    })

    it("saveAll() with no argument preserves the flow's current draft state (draft → draft)", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        await store.saveAll()
        expect(lastDraftParam())
            .toBe(true)
    })

    it("saveAll() with no argument on a published flow stays published (draft=false)", async () => {
        const store = await freshStore()
        store.flow = makeFlow(false)
        await store.saveAll()
        expect(lastDraftParam())
            .toBe(false)
    })

    it("saveAll() sends an invalid published flow to the backend", async () => {
        const store = await freshStore()
        validateFlows.mockResolvedValue([{index: 0, errors: [{detail: "Invalid task configuration"}]}])

        await store.saveAll()

        expect(updateFlow)
            .toHaveBeenCalledTimes(1)
    })

    it("save() sends an invalid published flow to the backend", async () => {
        const store = await freshStore()
        validateFlows.mockResolvedValue([{index: 0, errors: [{detail: "Invalid task configuration"}]}])

        await store.save()

        expect(updateFlow)
            .toHaveBeenCalledTimes(1)
    })

    it.each([
        {result: "succeeds", succeeds: true},
        {result: "fails", succeeds: false},
    ])("keeps the correct saved source when the queued request $result", async ({succeeds}) => {
        const store = await freshStore()
        const firstSource = store.flowYaml
        const secondSource = `${firstSource}# second edit\n`
        const finishFirstSave = deferUpdateFlow()
        const error = new Error("Second save failed")
        if (!succeeds) updateFlow.mockRejectedValueOnce(error)

        const firstSave = store.saveAll()
        await flushPromises()
        expect(lastUpdateFlowCall()?.body).toBe(firstSource)

        store.flowYaml = secondSource
        const secondSave = store.save()
        const secondResult = secondSave.catch((failure: unknown) => failure)
        await flushPromises()
        expect(updateFlow).toHaveBeenCalledTimes(1)

        finishFirstSave({...makeFlow(false), source: firstSource})
        await expect(firstSave).resolves.toBe("saved")
        expect(await secondResult).toBe(succeeds ? "saved" : error)

        expect(updateFlow.mock.calls.map(([request]) => request.body)).toEqual([firstSource, secondSource])
        expect(store.flowYamlOrigin).toBe(succeeds ? secondSource : firstSource)
        expect(store.haveChange).toBe(!succeeds)
        expect(store.saveAttempted).toBe(!succeeds)
    })

    it("saves a revert to the original source requested while another edit is being written", async () => {
        const store = await freshStore()
        store.flowYamlOrigin = VALID_FLOW
        store.flowYaml += "# transient edit\n"
        const finish = deferUpdateFlow()
        const first = store.saveAll()
        await flushPromises()
        store.flowYaml = VALID_FLOW
        const revert = store.saveAll()
        finish(makeFlow(false))

        await expect(Promise.all([first, revert])).resolves.toEqual(["saved", "saved"])
        expect(lastUpdateFlowCall()?.body).toBe(VALID_FLOW)
        expect(store.haveChange).toBe(false)
    })

    it("returns a saved outcome if refreshing validation after the write fails", async () => {
        const store = await freshStore()
        validateFlows.mockResolvedValueOnce([{}]).mockRejectedValueOnce(new Error("Connection lost"))

        await expect(store.saveAll()).resolves.toBe("saved")
        expect(store.flowYamlOrigin).toBe(VALID_FLOW)
        expect(store.haveChange).toBe(false)
    })

    it("does not validate whitespace-only YAML after a write completes", async () => {
        const store = await freshStore()
        const finishSave = deferUpdateFlow()

        const save = store.saveAll()
        await flushPromises()
        store.flowYaml = "   "
        finishSave({...makeFlow(false), source: VALID_FLOW})

        await expect(save).resolves.toBe("saved")
        expect(validateFlows).toHaveBeenCalledTimes(1)
        expect(store.flowValidation?.errors).toEqual([{detail: "flow must not be empty"}])
    })

    it("skips post-save validation when another save is already queued", async () => {
        const store = await freshStore()
        const finishFirstSave = deferUpdateFlow()

        const firstSave = store.saveAll()
        await flushPromises()
        store.flowYaml = `${VALID_FLOW}# queued edit\n`
        const secondSave = store.saveAll()
        await flushPromises()

        finishFirstSave({...makeFlow(false), source: VALID_FLOW})
        await expect(Promise.all([firstSave, secondSave])).resolves.toEqual(["saved", "saved"])
        expect(validateFlows).toHaveBeenCalledTimes(3)
    })

    it("does not swallow a post-toast saveAsDraft while post-save validation is still in flight", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishPublish = deferUpdateFlow()
        let finishPostSaveValidation!: () => void
        validateFlows
            .mockResolvedValueOnce([{}])
            .mockReturnValueOnce(new Promise(resolve => {
                finishPostSaveValidation = () => resolve([{}])
            }))

        const publish = store.publishDraft()
        await flushPromises()
        finishPublish({...makeFlow(false), source: VALID_FLOW})
        await flushPromises()

        await expect(store.saveAsDraft()).resolves.toBe("no_op")
        expect(updateFlow).toHaveBeenCalledTimes(1)

        finishPostSaveValidation()
        await expect(publish).resolves.toBe("saved")
    })

    it("keeps a queued publish when another draft save is requested", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishFirstSave = deferUpdateFlow()

        const firstSave = store.saveAsDraft()
        await flushPromises()
        const publish = store.publishDraft()
        const draftSave = store.saveAsDraft()
        await flushPromises()
        expect(updateFlow).toHaveBeenCalledTimes(1)

        finishFirstSave({...makeFlow(true), source: VALID_FLOW})
        await Promise.all([firstSave, publish, draftSave])

        expect(updateFlow.mock.calls.map(([request]) => request.draft)).toEqual([true, false])
    })

    it.each([true, false])("uses the queued edit's own draft intent during publish (requestDraft=%s)", async requestDraft => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishPublish = deferUpdateFlow()

        const publish = store.publishDraft()
        await flushPromises()
        store.flowYaml = `${VALID_FLOW}# second edit\n`
        const save = store.saveAll()
        const draft = requestDraft ? store.saveAsDraft() : undefined
        await flushPromises()

        finishPublish({...makeFlow(false), source: VALID_FLOW})
        await Promise.all([publish, save, draft])

        expect(updateFlow.mock.calls.map(([{body, draft}]) => ({body, draft}))).toEqual([
            {body: VALID_FLOW, draft: false},
            {body: store.flowYaml, draft: requestDraft},
        ])
    })

    it("saves the queued source and leaves later unsaved edits dirty", async () => {
        const store = await freshStore()
        const finishFirstSave = deferUpdateFlow()
        const firstSave = store.saveAll()
        await flushPromises()

        const secondSource = `${VALID_FLOW}# second edit\n`
        store.flowYaml = secondSource
        const secondSave = store.save()
        await flushPromises()
        const unsavedSource = `${secondSource}# unsaved edit\n`
        store.flowYaml = unsavedSource

        finishFirstSave({...makeFlow(false), source: VALID_FLOW})
        await Promise.all([firstSave, secondSave])

        expect(lastUpdateFlowCall()?.body).toBe(secondSource)
        expect(store.flowYamlOrigin).toBe(secondSource)
        expect(store.flowYaml).toBe(unsavedSource)
        expect(store.haveChange).toBe(true)
    })

    it.each(["validation", "write"])("saves the next edit after the active %s fails", async stage => {
        const store = await freshStore()
        let reject!: (error: Error) => void
        const failure = new Promise<never>((_, fail) => { reject = fail })
        if (stage === "validation") validateFlows.mockReturnValueOnce(failure)
        else updateFlow.mockReturnValueOnce(failure)
        const first = store.saveAll()
        await flushPromises()
        store.flowYaml += "# next edit\n"
        const second = store.saveAll()
        reject(new Error("First save failed"))

        await expect(first).rejects.toThrow("First save failed")
        await expect(second).resolves.toBe("saved")
        expect(store.flowYamlOrigin).toBe(store.flowYaml)
        expect(store.haveChange).toBe(false)
    })

    it("keeps publish priority while its validation is in flight", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishValidation = deferValidation()
        const publish = store.publishDraft()
        await flushPromises()
        expect(updateFlow).not.toHaveBeenCalled()

        const draftSave = store.saveAsDraft()
        await flushPromises()
        finishValidation()
        await Promise.all([publish, draftSave])

        expect(updateFlow.mock.calls.map(([request]) => request.draft)).toEqual([false])
        expect(store.flow?.draft).toBe(false)
    })

    it("shares an in-flight publish with an implicit save followed by a draft of the same source", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishPublish = deferUpdateFlow()
        const publish = store.publishDraft()
        await flushPromises()
        expect(lastUpdateFlowCall()).toMatchObject({body: VALID_FLOW, draft: false})

        const implicitSave = store.saveAll()
        const draftSave = store.saveAsDraft()
        await flushPromises()
        finishPublish({...makeFlow(false), source: VALID_FLOW})
        await expect(Promise.all([publish, implicitSave, draftSave])).resolves.toEqual(["saved", "saved", "saved"])

        expect(updateFlow.mock.calls.map(([request]) => request.draft)).toEqual([false])
        expect(store.flow?.draft).toBe(false)
    })

    it("publishes the queued source before saving a different source as draft", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        const finishFirstSave = deferUpdateFlow()
        const firstSave = store.saveAsDraft()
        await flushPromises()

        const publishSource = `${VALID_FLOW}# publish this edit\n`
        store.flowYaml = publishSource
        const publish = store.publishDraft()
        const draftSource = `${publishSource}# save this edit as draft\n`
        store.flowYaml = draftSource
        const draftSave = store.saveAsDraft()

        finishFirstSave({...makeFlow(true), source: VALID_FLOW})
        await Promise.all([firstSave, publish, draftSave])

        expect(updateFlow.mock.calls.map(([{body, draft}]) => ({body, draft}))).toEqual([
            {body: VALID_FLOW, draft: true},
            {body: publishSource, draft: false},
            {body: draftSource, draft: true},
        ])
        expect(store.flowYamlOrigin).toBe(draftSource)
    })

    it.each(["loadFlow", "initYamlSource"] as const)("drops a queued save when switching flows via %s", async switchVia => {
        const store = await freshStore()
        let finishFirstSave!: (flow: Flow) => void
        if (switchVia === "initYamlSource") {
            store.isCreating = true
            createFlow.mockReturnValueOnce(new Promise<Flow>(resolve => {
                finishFirstSave = resolve
            }))
        } else {
            finishFirstSave = deferUpdateFlow()
        }
        const firstSave = store.saveAll()
        await flushPromises()

        store.flowYaml = `${VALID_FLOW}# queued edit\n`
        const queuedSave = store.saveAll()
        await flushPromises()

        const otherSource = VALID_FLOW.replace("id: f", "id: other")
        const otherFlow: Flow = {id: "other", namespace: "ns", draft: true, revision: 1, source: otherSource}
        if (switchVia === "loadFlow") {
            getFlow.mockResolvedValueOnce(otherFlow)
            await store.loadFlow({namespace: "ns", id: "other"})
        } else {
            store.flow = otherFlow
            await store.initYamlSource()
        }

        finishFirstSave({...makeFlow(false), source: VALID_FLOW})
        await expect(firstSave).resolves.toBe("no_op")
        await expect(queuedSave).resolves.toBe("no_op")

        if (switchVia === "loadFlow") {
            expect(updateFlow).toHaveBeenCalledTimes(1)
            expect(createFlow).not.toHaveBeenCalled()
        } else {
            expect(createFlow).toHaveBeenCalledTimes(1)
            expect(updateFlow).not.toHaveBeenCalled()
            expect(store.isCreating).toBe(true)
        }
        expect(store.flow?.id).toBe("other")
        expect(store.flow?.draft).toBe(true)
        expect(store.flowYaml).toBe(otherSource)
        expect(store.flowYamlOrigin).toBe(otherSource)
        expect(store.haveChange).toBe(false)
    })

    it.each(["clearFlow", "enterCreation"] as const)("drops a queued save when state resets via %s", async resetVia => {
        const store = await freshStore()
        const finishFirstSave = deferUpdateFlow()
        const firstSave = store.saveAll()
        await flushPromises()

        store.flowYaml = `${VALID_FLOW}# queued edit\n`
        const queuedSave = store.saveAll()
        await flushPromises()

        if (resetVia === "clearFlow") {
            store.flow = undefined
        } else {
            store.isCreating = true
        }

        finishFirstSave({...makeFlow(false), source: VALID_FLOW})
        await expect(firstSave).resolves.toBe("no_op")
        await expect(queuedSave).resolves.toBe("no_op")
        expect(updateFlow).toHaveBeenCalledTimes(1)
        expect(createFlow).not.toHaveBeenCalled()
        if (resetVia === "clearFlow") {
            expect(store.flow).toBeUndefined()
        } else {
            expect(store.isCreating).toBe(true)
        }
    })

    it("serializes a post-reload save behind an in-flight write for the same flow", async () => {
        const store = await freshStore()
        const finishFirstSave = deferUpdateFlow()
        const firstSave = store.saveAll()
        await flushPromises()
        expect(updateFlow).toHaveBeenCalledTimes(1)

        getFlow.mockResolvedValueOnce({...makeFlow(false), revision: 1, source: VALID_FLOW})
        await store.loadFlow({namespace: "ns", id: "f"})

        const secondSource = `${VALID_FLOW}# post-reload edit\n`
        store.flowYaml = secondSource
        const secondSave = store.saveAll()
        await flushPromises()
        expect(updateFlow).toHaveBeenCalledTimes(1)

        finishFirstSave({...makeFlow(false), revision: 2, source: VALID_FLOW})
        await expect(firstSave).resolves.toBe("no_op")
        await expect(secondSave).resolves.toBe("saved")
        expect(updateFlow.mock.calls.map(([request]) => request.body)).toEqual([VALID_FLOW, secondSource])
        expect(store.flowYamlOrigin).toBe(secondSource)
        expect(store.haveChange).toBe(false)
    })

    it("returns no_op when switching flows while createFlow is in flight", async () => {
        const store = await freshStore()
        store.isCreating = true
        let finishCreate!: (flow: Flow) => void
        createFlow.mockReturnValueOnce(new Promise<Flow>(resolve => {
            finishCreate = resolve
        }))

        const createSave = store.saveAll()
        await flushPromises()
        expect(createFlow).toHaveBeenCalledTimes(1)

        const otherSource = VALID_FLOW.replace("id: f", "id: other")
        const otherFlow: Flow = {id: "other", namespace: "ns", draft: false, revision: 2, source: otherSource}
        getFlow.mockResolvedValueOnce(otherFlow)
        await store.loadFlow({namespace: "ns", id: "other"})

        finishCreate({...makeFlow(false), revision: 1, source: VALID_FLOW})
        await expect(createSave).resolves.toBe("no_op")
        expect(store.flow?.id).toBe("other")
        expect(store.flowYaml).toBe(otherSource)
        expect(store.flowYamlOrigin).toBe(otherSource)
        expect(store.haveChange).toBe(false)
        expect(store.isCreating).toBe(true)
    })

    it("restores readonly id and namespace on save and warns once", async () => {
        const store = await freshStore()
        store.flowYamlOrigin = VALID_FLOW
        const {useCoreStore} = await import("./core")
        const coreStore = useCoreStore()

        const firstCorrected = VALID_FLOW.replace("message: hi", "message: first")
        store.flowYaml = firstCorrected.replace("id: f", "id: renamed")
        await expect(store.saveAll()).resolves.toBe("saved")
        expect(lastUpdateFlowCall()?.body).toBe(firstCorrected)
        expect(store.flowYaml).toBe(firstCorrected)
        expect(coreStore.message).toEqual({
            variant: "warning",
            title: "readonly property",
            content: "namespace and id readonly",
        })

        coreStore.message = undefined
        const secondCorrected = VALID_FLOW.replace("message: hi", "message: second")
        store.flowYaml = secondCorrected.replace("namespace: ns", "namespace: other")
        await expect(store.saveAll()).resolves.toBe("saved")
        expect(lastUpdateFlowCall()?.body).toBe(secondCorrected)
        expect(store.flowYaml).toBe(secondCorrected)
        expect(coreStore.message).toBeUndefined()
    })

    // FlowRun's executionsStore.flow (the run-panel's flow) has no `source` field: publishDraft(target)
    // must load the flow's source itself instead of silently no-op'ing on the missing source.
    it("publishDraft(target) fetches the target's source via loadFlow(store:false) and publishes it", async () => {
        const store = await freshStore()
        store.flowYaml = ""
        const target = makeFlow(true)

        getFlow.mockResolvedValueOnce({id: "f", namespace: "ns", draft: true, revision: 1, source: VALID_FLOW})

        const outcome = await store.publishDraft(target)

        expect(getFlow).toHaveBeenCalledWith(expect.objectContaining({namespace: "ns", id: "f", source: true}))
        expect(lastUpdateFlowCall())
            .toMatchObject({body: VALID_FLOW, draft: false})
        expect(outcome)
            .toBe("saved")
    })

    // TriggerFlow/FlowRun is embedded in the flow editor's own top bar, so useFlowStore() (a Pinia
    // singleton) is shared with Monaco: publishDraft(target) must publish the last-saved draft
    // source without touching flowYaml/flowYamlOrigin, or it silently wipes unsaved keystrokes.
    it("publishDraft(target) does not clobber unsaved editor buffer content", async () => {
        const store = await freshStore()
        const unsavedEdits = `${VALID_FLOW}  # unsaved local edit\n`
        store.flowYaml = unsavedEdits
        store.flowYamlOrigin = VALID_FLOW
        const target = makeFlow(true)

        const savedDraftSource = VALID_FLOW.replace("hi", "saved draft revision")
        getFlow.mockResolvedValueOnce({id: "f", namespace: "ns", draft: true, revision: 1, source: savedDraftSource})

        expect(store.haveChange).toBe(true)

        const outcome = await store.publishDraft(target)

        expect(store.flowYaml).toBe(unsavedEdits)
        expect(store.flowYamlOrigin).toBe(VALID_FLOW)
        expect(store.haveChange).toBe(true)
        expect(lastUpdateFlowCall())
            .toMatchObject({body: savedDraftSource, draft: false})
        expect(outcome)
            .toBe("saved")
    })

    // The whole point of a draft is to be promoted one day, with or without further edits.
    it("publishDraft() on an unchanged draft still publishes it (draft=false)", async () => {
        const store = await freshStore()
        store.flow = makeFlow(true)
        store.flowYamlOrigin = VALID_FLOW
        expect(store.haveChange).toBe(false)

        const outcome = await store.publishDraft()

        expect(lastUpdateFlowCall())
            .toMatchObject({body: VALID_FLOW, draft: false})
        expect(outcome)
            .toBe("saved")
    })

    it("saveAll() on an unchanged published flow is a no-op", async () => {
        const store = await freshStore()
        store.flowYamlOrigin = VALID_FLOW

        const outcome = await store.saveAll()

        expect(updateFlow).not.toHaveBeenCalled()
        expect(outcome)
            .toBe("no_op")
    })

    it("saveAsDraft() on an unchanged published flow keeps nothing, rather than demoting it to a draft", async () => {
        const store = await freshStore()
        store.flowYamlOrigin = VALID_FLOW

        const outcome = await store.saveAsDraft()

        expect(updateFlow).not.toHaveBeenCalled()
        expect(outcome)
            .toBe("no_op")
    })

    it("treats a first revision saved as a draft as draft-only, without listing revisions", async () => {
        const store = await freshStore()
        store.flow = {...makeFlow(true), revision: 1}

        await store.loadHasPublishedRevision(store.flow)

        expect(listFlowRevisions).not.toHaveBeenCalled()
        expect(store.isDraftOnly).toBe(true)
    })

    it("tells a flow with only drafts from a draft over a published revision, listing revisions once per flow", async () => {
        const store = await freshStore()
        store.flow = {...makeFlow(true), id: "drafts-only", revision: 3}
        listFlowRevisions.mockResolvedValueOnce([{...makeFlow(true), revision: 1}, {...makeFlow(true), revision: 2}, {...makeFlow(true), revision: 3}])
        await store.loadHasPublishedRevision(store.flow)
        expect(store.isDraftOnly).toBe(true)

        store.flow = {...makeFlow(true), revision: 3}
        listFlowRevisions.mockResolvedValueOnce([{...makeFlow(false), revision: 1}, {...makeFlow(true), revision: 2}, {...makeFlow(true), revision: 3}])
        await store.loadHasPublishedRevision(store.flow)
        expect(store.isDraftOnly).toBe(false)

        store.flow = {...makeFlow(true), revision: 4}
        await store.loadHasPublishedRevision(store.flow)
        expect(store.isDraftOnly).toBe(false)
        expect(listFlowRevisions).toHaveBeenCalledTimes(2)
    })

    it("tracks the revision a draft's Execute runs, across a publish and the next draft", async () => {
        const store = await freshStore()
        store.flow = {...makeFlow(true), revision: 3}
        listFlowRevisions.mockResolvedValueOnce([{...makeFlow(false), revision: 1}, {...makeFlow(false), revision: 2}, {...makeFlow(true), revision: 3}])
        await store.loadHasPublishedRevision(store.flow)
        expect(store.publishedRevision).toBe(2)

        store.flow = {...makeFlow(false), revision: 4}
        await store.loadHasPublishedRevision(store.flow)
        store.flow = {...makeFlow(true), revision: 5}
        await store.loadHasPublishedRevision(store.flow)

        expect(store.publishedRevision).toBe(4)
        expect(listFlowRevisions).toHaveBeenCalledOnce()
    })

    it("keeps a draft-only flow draft-only across each further Save draft, without listing revisions again", async () => {
        const store = await freshStore()
        store.flow = {...makeFlow(true), id: "drafts-only", revision: 2}
        listFlowRevisions.mockResolvedValueOnce([{...makeFlow(true), revision: 1}, {...makeFlow(true), revision: 2}])
        await store.loadHasPublishedRevision(store.flow)
        expect(store.hasPublishedRevision).toBe(false)

        store.flow = {...makeFlow(true), id: "drafts-only", revision: 3}
        await store.loadHasPublishedRevision(store.flow)

        expect(store.hasPublishedRevision).toBe(false)
        expect(store.isDraftOnly).toBe(true)
        expect(listFlowRevisions).toHaveBeenCalledTimes(1)
    })

    it("does not call a draft draft-only while its published revisions are unknown or belong to another flow", async () => {
        const store = await freshStore()
        store.flow = {...makeFlow(false), id: "published", revision: 2}
        await store.loadHasPublishedRevision(store.flow)

        store.flow = {...makeFlow(true), id: "never-published", revision: 2}
        expect(store.isPublishedRevisionKnown).toBe(false)
        expect(store.isDraftOnly).toBe(false)

        listFlowRevisions.mockResolvedValueOnce([{...makeFlow(true), revision: 1}, {...makeFlow(true), revision: 2}])
        await store.loadHasPublishedRevision(store.flow)
        expect(store.isPublishedRevisionKnown).toBe(true)
        expect(store.isDraftOnly).toBe(true)

        store.flow = {...makeFlow(true), id: "published-before", revision: 3}
        expect(store.isDraftOnly).toBe(false)
    })

    it("publishDraft() with no target publishes the store's own in-progress source", async () => {
        const store = await freshStore()
        await store.publishDraft()
        expect(getFlow).not.toHaveBeenCalled()
        expect(lastDraftParam())
            .toBe(false)
    })

    it("reports a flow created as a draft as created", async () => {
        const store = await freshStore()
        store.isCreating = true
        const {useApiStore} = await import("./api")
        const posthogEvents = vi.spyOn(useApiStore(), "posthogEvents").mockImplementation(() => {})

        await store.saveAsDraft()

        expect(createFlow.mock.calls.at(-1)?.[0]).toMatchObject({draft: true})
        expect(posthogEvents).toHaveBeenCalledWith(expect.objectContaining({type: "FLOW_CREATED", is_draft: true}))
        localStorage.clear()
    })

    it("reports a 422 problem error when creating a flow fails", async () => {
        const store = await freshStore()
        store.isCreating = true
        const validationError = {
            status: 422,
            response: {
                data: {
                    type: "https://kestra.io/problems/invalid-entity",
                    title: "Unprocessable Entity",
                    status: 422,
                    detail: "Invalid flow",
                },
            },
        }
        createFlow.mockRejectedValueOnce(validationError)
        const {useCoreStore} = await import("./core")

        await expect(store.saveAll()).rejects.toBe(validationError)
        expect(useCoreStore().message).toMatchObject({
            variant: "error",
            status: 422,
            problem: validationError.response.data,
        })
    })
})

describe("flow store: execute request", () => {
    it("drops a pending request once the route changes, so it cannot open the dialog on another page", async () => {
        setActivePinia(createPinia())
        const {useFlowStore} = await import("./flow")
        const store = useFlowStore()
        store.executeFlow = "publish"

        route.path = "/flows/edit/ns/other"
        await nextTick()

        expect(store.executeFlow).toBe(false)
    })
})
