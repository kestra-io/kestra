import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import type {Flow} from "@kestra-io/kestra-sdk"

const saveAll = vi.fn()
const flowStore: {flow: Partial<Flow>, isCreating: boolean, saveAll: typeof saveAll} = {flow: {draft: true}, isCreating: false, saveAll}
const toastError = vi.fn()
vi.mock("../../utils/toast", async importOriginal => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: () => ({error: toastError, requestError: toastError}),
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
vi.mock("../../stores/flow", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../stores/flow")>(),
    useFlowStore: () => flowStore,
}))

describe("useFlowEditorActions — saving a draft flow", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        saveAll.mockReset()
        toastError.mockClear()
        flowStore.flow = {draft: true}
    })

    it("publishes the editor content directly, without saving a draft first", async () => {
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        await useFlowEditorActions().publish()

        expect(saveAll).toHaveBeenCalledExactlyOnceWith(false)
    })

    it("reports a shared save failure once across editor actions", async () => {
        const {useFlowEditorActions} = await import("./useFlowEditorActions")
        saveAll.mockRejectedValue(new Error("Connection lost"))
        const actions = useFlowEditorActions()

        await Promise.all([actions.publish(), actions.saveAsDraft()])

        expect(toastError).toHaveBeenCalledTimes(1)
    })
})
