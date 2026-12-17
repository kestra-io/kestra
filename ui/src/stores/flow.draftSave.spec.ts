import {beforeAll, beforeEach, describe, expect, it, vi} from "vitest"
import {nextTick, reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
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

vi.mock("@kestra-io/kestra-sdk", () => ({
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

describe("flow draft save — draft resolution per entry point", () => {
    // First import of the flow store pulls in heavy deps (monaco, element-plus — the latter is
    // inlined for the test transform, see vitest.config.unit.js); warm it so no single test pays
    // that cost and trips the default 5s timeout.
    beforeAll(async () => {
        await import("./flow")
    }, 90000)

    beforeEach(() => {
        localStorage.clear()
        updateFlow.mockClear()
        createFlow.mockClear()
        getFlow.mockClear()
        listFlowRevisions.mockReset()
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
