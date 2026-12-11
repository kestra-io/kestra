import {beforeEach, describe, expect, it, vi} from "vitest"
import {reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
import type {Flow} from "@kestra-io/kestra-sdk"

const saveAll = vi.fn()
const flowStore: {
    flow: Partial<Flow>,
    isDraftOnly: boolean,
    isCreating: boolean,
    haveChange: boolean,
    flowErrors: string[],
    executeFlow: boolean | "publish",
    saveAll: typeof saveAll,
} = reactive({flow: {}, isDraftOnly: false, isCreating: false, haveChange: false, flowErrors: [], executeFlow: false, saveAll})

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
        Object.assign(flowStore, {flow: {}, isDraftOnly: false, haveChange: false, flowErrors: [], executeFlow: false})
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

    it.each([
        {errors: [], saved: [[true]], ready: true},
        {errors: ["Unknown task type"], saved: [], ready: false},
    ])("saves unsaved edits as a draft before the dialog opens, unless the flow has errors ($errors)", async ({errors, saved, ready}) => {
        Object.assign(flowStore, {flow: {draft: true}, haveChange: true, flowErrors: errors})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        expect(await useFlowEditorActions().saveDraftForExecution()).toBe(ready)
        expect(saveAll.mock.calls).toEqual(saved)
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
