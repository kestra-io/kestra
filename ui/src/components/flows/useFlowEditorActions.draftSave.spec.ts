import {beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import type {Flow} from "@kestra-io/kestra-sdk"

const saveAll = vi.fn()
const triggerExecution = vi.fn()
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
vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({triggerExecution}),
}))

describe("useFlowEditorActions — saving a draft flow", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        saveAll.mockReset()
        triggerExecution.mockReset()
        toastError.mockClear()
        flowStore.flow = {draft: true}
    })

    it("publishes the editor content directly, without saving a draft first", async () => {
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        await useFlowEditorActions().publish()

        expect(saveAll).toHaveBeenCalledExactlyOnceWith(false)
    })

    it("publishes the editor content on Save & Execute and runs the revision it published", async () => {
        saveAll.mockImplementation(async (draft?: boolean) => {
            flowStore.flow = {draft: draft ?? true, revision: 3, id: "hello", namespace: "company.team"}
            return "saved"
        })
        triggerExecution.mockResolvedValue({id: "exec", namespace: "company.team", flowId: "hello"})
        const {useFlowEditorActions} = await import("./useFlowEditorActions")

        await useFlowEditorActions().saveAndExecute()

        expect(saveAll).toHaveBeenCalledExactlyOnceWith(false)
        expect(triggerExecution).toHaveBeenCalledWith(expect.objectContaining({revision: 3}))
    })

    it("reports a shared save failure once across editor actions", async () => {
        const {useFlowEditorActions} = await import("./useFlowEditorActions")
        saveAll.mockRejectedValue(new Error("Connection lost"))
        const actions = useFlowEditorActions()

        await Promise.all([actions.publish(), actions.saveAsDraft()])

        expect(toastError).toHaveBeenCalledTimes(1)
    })
})
