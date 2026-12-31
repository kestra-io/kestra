import {beforeEach, describe, expect, it, vi} from "vitest"
import {reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
import type {Flow} from "@kestra-io/kestra-sdk"

const saveAll = vi.fn()
const flowStore: {
    flow: Partial<Flow>,
    isDraftOnly: boolean,
    isPublishedRevisionKnown: boolean,
    isAllowedExecute: boolean,
    isReadOnly: boolean,
    isCreating: boolean,
    haveChange: boolean,
    flowErrors: string[],
    executeFlow: boolean | "publish",
    saveAll: typeof saveAll,
} = reactive({flow: {}, isDraftOnly: false, isPublishedRevisionKnown: true, isAllowedExecute: true, isReadOnly: false, isCreating: false, haveChange: false, flowErrors: [], executeFlow: false, saveAll})

const toastWarning = vi.fn()
vi.mock("../../utils/toast", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: () => ({warning: toastWarning, error: vi.fn(), requestError: vi.fn()}),
}))
vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}}),
    useRouter: () => ({push: vi.fn()}),
}))
vi.mock("vue-i18n", () => ({
    useI18n: () => ({t: (key: string) => key}),
}))
vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {}}),
}))
const autosaveSync = vi.fn(async () => {
    flowStore.haveChange = false
})
vi.mock("../../stores/flowAutosave", () => ({
    useFlowAutosaveStore: () => ({sync: autosaveSync, settle: async () => {}, notePublished: () => {}, status: "idle"}),
}))
vi.mock("../../stores/flow", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../stores/flow")>(),
    useFlowStore: () => flowStore,
}))

describe("useFlowEditorActions: executing a draft", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        saveAll.mockReset().mockImplementation(async () => {
            flowStore.haveChange = false
            return "saved"
        })
        toastWarning.mockReset()
        autosaveSync.mockClear()
        Object.assign(flowStore, {flow: {}, isDraftOnly: false, isPublishedRevisionKnown: true, isAllowedExecute: true, isReadOnly: false, haveChange: false, flowErrors: [], executeFlow: false})
    })

    it.each([
        {why: "cannot execute it", flow: {}, draftOnly: false, isAllowedExecute: false, isReadOnly: false},
        {why: "is looking at a deleted flow", flow: {deleted: true}, draftOnly: false, isAllowedExecute: true, isReadOnly: false},
        {why: "cannot publish the read-only draft", flow: {draft: true}, draftOnly: true, isAllowedExecute: true, isReadOnly: true},
    ])("raises no request with Ctrl/Cmd+E when the user $why", async ({flow, draftOnly, isAllowedExecute, isReadOnly}) => {
        Object.assign(flowStore, {flow, isDraftOnly: draftOnly, isAllowedExecute, isReadOnly})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        useFlowEditorActions().executeShortcut()

        expect(flowStore.executeFlow).toBe(false)
    })

    it.each([
        {state: "published", draft: false, draftOnly: false, request: true},
        {state: "draft over a published revision", draft: true, draftOnly: false, request: true},
        {state: "never published", draft: true, draftOnly: true, request: "publish"},
    ])("opens the execute dialog of a $state flow with Ctrl/Cmd+E as $request", async ({draft, draftOnly, request}) => {
        Object.assign(flowStore, {flow: {draft}, isDraftOnly: draftOnly})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        useFlowEditorActions().executeShortcut()

        expect(flowStore.executeFlow).toBe(request)
    })

    it("does nothing on a draft until it is known whether a revision was published", async () => {
        Object.assign(flowStore, {flow: {draft: true}, isPublishedRevisionKnown: false})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        useFlowEditorActions().executeShortcut()

        expect(flowStore.executeFlow).toBe(false)
        expect(saveAll).not.toHaveBeenCalled()
    })

    it.each([
        {errors: [], saved: 1, ready: true},
        {errors: ["Unknown task type"], saved: 0, ready: false},
    ])("saves unsaved edits as a draft before the dialog opens, unless the flow has errors ($errors)", async ({errors, saved, ready}) => {
        Object.assign(flowStore, {flow: {draft: true}, haveChange: true, flowErrors: errors})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        expect(await useFlowEditorActions().saveDraftForExecution()).toBe(ready)
        expect(autosaveSync).toHaveBeenCalledTimes(saved)
        expect(toastWarning).toHaveBeenCalledTimes(ready ? 0 : 1)
    })

    it("tells why Ctrl/Cmd+E does nothing on a never-published draft with errors", async () => {
        Object.assign(flowStore, {flow: {draft: true}, isDraftOnly: true, flowErrors: ["Unknown task type"]})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        useFlowEditorActions().executeShortcut()

        expect(flowStore.executeFlow).toBe(false)
        expect(toastWarning).toHaveBeenCalledWith("publish_and_execute_blocked")
    })

    it.each([
        {published: true, executes: true},
        {published: false, executes: false},
    ])("lets the execution start only once the publish succeeded ($published)", async ({published, executes}) => {
        saveAll.mockImplementation(async (draft: boolean) => {
            if (published) flowStore.flow = {draft}
            return published ? "saved" : "no_op"
        })
        flowStore.flow = {draft: true}
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        expect(await useFlowEditorActions().publishForExecution()).toBe(executes)
        expect(saveAll).toHaveBeenCalledWith(false)
    })
})
