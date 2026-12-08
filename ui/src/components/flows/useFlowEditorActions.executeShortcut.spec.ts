import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import type {Flow} from "@kestra-io/kestra-sdk"

const saveAll = vi.fn()
const confirm = vi.fn()
const flowStore: {
    flow: Partial<Flow>,
    isCreating: boolean,
    isReadOnly: boolean,
    isAllowedExecute: boolean,
    executeFlow: boolean,
    saveAll: typeof saveAll,
} = {flow: {}, isCreating: false, isReadOnly: false, isAllowedExecute: true, executeFlow: false, saveAll}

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
vi.mock("@kestra-io/design-system", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/design-system")>(),
    KsMessageBox: {confirm},
}))
vi.mock("../../stores/flow", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../stores/flow")>(),
    useFlowStore: () => flowStore,
}))

describe("useFlowEditorActions: the Ctrl/Cmd+E shortcut", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        saveAll.mockReset().mockResolvedValue("saved")
        confirm.mockReset()
        flowStore.executeFlow = false
    })

    it("opens the execute dialog on a published flow, without publishing", async () => {
        flowStore.flow = {draft: false}
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        await useFlowEditorActions().executeShortcut()

        expect(flowStore.executeFlow).toBe(true)
        expect(confirm).not.toHaveBeenCalled()
        expect(saveAll).not.toHaveBeenCalled()
    })

    it.each([
        {answer: "confirmed", reply: () => Promise.resolve(), published: true},
        {answer: "cancelled", reply: () => Promise.reject(new Error("cancel")), published: false},
    ])("publishes a draft only once the user has $answer", async ({reply, published}) => {
        flowStore.flow = {draft: true, id: "hello"}
        confirm.mockImplementation(reply)
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        await useFlowEditorActions().executeShortcut()

        expect(confirm).toHaveBeenCalledOnce()
        expect(saveAll.mock.calls).toEqual(published ? [[false]] : [])
    })
})
