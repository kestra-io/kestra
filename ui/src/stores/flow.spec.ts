import {beforeEach, describe, expect, it, vi} from "vitest"
import {nextTick} from "vue"
import {createPinia, setActivePinia} from "pinia"
import type {ValidateConstraintViolation} from "@kestra-io/kestra-sdk"
import {generateFlowGraphFromSource, validateFlows} from "@kestra-io/kestra-sdk/flows"
import {useFlowStore} from "./flow"
import {useCoreStore} from "./core"
import {useUnsavedChangesStore} from "./unsavedChanges"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}}),
}))
const auth = await vi.hoisted(async () => {
    const {reactive} = await import("vue")
    return reactive({user: undefined as {isAllowed: () => boolean} | undefined})
})
vi.mock("override/stores/auth", () => ({
    useAuthStore: () => auth,
}))
vi.mock("@kestra-io/kestra-sdk/flows", () => ({
    validateFlows: vi.fn(() => Promise.resolve([{}])),
    generateFlowGraphFromSource: vi.fn(),
}))

describe("flow store", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        auth.user = undefined
    })

    it("should warn before leaving while a namespace file tab has unsaved edits", async () => {
        const store = useFlowStore()
        const unsavedChanges = useUnsavedChangesStore()

        store.hasDirtyEditorFiles = true
        await nextTick()
        expect(unsavedChanges.unsavedChange).toBe(true)

        store.hasDirtyEditorFiles = false
        await nextTick()
        expect(unsavedChanges.unsavedChange).toBe(false)
    })

    it("should report a single error when its detail contains commas", () => {
        const store = useFlowStore()

        store.flowValidation = {
            errors: [{
                detail: "Unrecognized field \"expiredOnly\" (class io.kestra.plugin.core.kv.PurgeKV), not marked as ignorable",
                pointer: "/tasks/0/expiredOnly",
                path: "tasks[0].expiredOnly",
            }],
        }

        expect(store.flowErrors).toHaveLength(1)
        expect(store.flowErrors?.[0]).toContain("expiredOnly")
    })

    it("should report one error per entry, prefixed with its path when it has one", () => {
        const store = useFlowStore()

        store.flowValidation = {
            errors: [
                {detail: "must not be null", pointer: "/tasks/0/type", path: "tasks[first].type"},
                {detail: "Unable to validate the flow: boom"},
            ],
        }

        expect(store.flowErrors).toEqual([
            "tasks[first].type: must not be null",
            "Unable to validate the flow: boom",
        ])
    })

    it("should report the namespace creation denial as an error", async () => {
        const store = useFlowStore()
        store.isCreating = true
        auth.user = {isAllowed: () => false}

        await store.validateFlow({flow: "id: hello\nnamespace: company.team\n"})

        expect(store.flowErrors).toHaveLength(1)
    })

    it("should drop the creation denial once the user's roles allow it, without an edit", async () => {
        const store = useFlowStore()
        store.isCreating = true
        store.flowYaml = "id: hello\nnamespace: company.team\n"
        auth.user = {isAllowed: () => false}
        await store.validateFlow({flow: store.flowYaml})
        expect(store.flowErrors).toHaveLength(1)

        auth.user = {isAllowed: () => true}

        await vi.waitFor(() => expect(store.flowErrors).toBeUndefined())
    })

    it("should keep the newest validation when an older response lands last", async () => {
        const store = useFlowStore()
        let resolveOld: (value: ValidateConstraintViolation[]) => void = () => {}
        vi.mocked(validateFlows)
            .mockReturnValueOnce(new Promise(resolve => { resolveOld = resolve }) as ReturnType<typeof validateFlows>)
            .mockResolvedValueOnce([{index: 0, errors: [{detail: "new"}]}])

        const old = store.validateFlow({flow: "id: old"})
        await store.validateFlow({flow: "id: new"})
        resolveOld([{index: 0, errors: [{detail: "old"}]}])
        await old

        expect(store.flowErrors).toEqual(["new"])
    })

    it("should use a translated title when expanding a subflow fails", async () => {
        const store = useFlowStore()
        vi.mocked(generateFlowGraphFromSource).mockRejectedValueOnce(Object.assign(new Error("not found"), {status: 404}))

        await expect(store.loadGraphFromSource({
            flow: "id: parent\nnamespace: company.team\ntasks: []\n",
            config: {params: {subflows: "child"}},
        })).rejects.toThrow()

        const title = useCoreStore().message?.title
        expect(title).toBe("topology-graph.expand_subflow_error")
    })
})
