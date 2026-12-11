import {describe, test, expect, vi, beforeEach} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import type {FlowPreviewBanner} from "../../stores/flow"

vi.mock("../../stores/flow", async () => {
    const {reactive} = await import("vue")
    const store = reactive({
        flowYaml: "",
        flowYamlOrigin: "",
        previewSource: undefined as string | undefined,
        declinePreview: null as (() => void) | null,
        previewBanner: undefined as FlowPreviewBanner | undefined,
        flow: {namespace: "company.team", id: "flow_1"},
        isReadOnly: false,
        readOnlySystemLabel: false,
        isCreating: false,
        executeFlow: false,
        onEdit: vi.fn(),
        saveAll: vi.fn(),
    })
    return {useFlowStore: () => store}
})

vi.mock("../../composables/useEditorBindings", () => ({
    useEditorBindings: () => ({}),
}))

vi.mock("../../composables/playground/useFlowEditorRunTaskButton", async () => {
    const {ref} = await import("vue")
    return {
        default: () => ({
            playgroundStore: {enabled: false},
            highlightHoveredTask: vi.fn(),
            highlightedLines: ref(undefined),
        }),
    }
})

vi.mock("../../stores/plugins", () => ({
    usePluginsStore: () => ({
        allTypes: [],
        editorPlugin: undefined,
        lazyLoadSchemaType: vi.fn(),
        updateDocumentation: vi.fn(),
    }),
}))

vi.mock("../../stores/productTour", () => ({useProductTourStore: () => ({isGuidedActive: false})}))
vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({triggerExecution: vi.fn(), execution: undefined}),
}))
vi.mock("../../stores/playground", () => ({
    usePlaygroundStore: () => ({enabled: false}),
}))
vi.mock("override/stores/namespaces", () => ({
    useNamespacesStore: () => ({
        readFile: vi.fn().mockResolvedValue({content: ""}),
        fileMetadata: vi.fn().mockResolvedValue({size: 0}),
    }),
}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {}, openCopilot: vi.fn()})}))

vi.mock("@kestra-io/topology", () => ({
    flowYamlUtils: {getTypeAtPosition: vi.fn(), getVersionAtPosition: vi.fn(), parse: vi.fn()},
}))

vi.mock("./FileExplorer.vue", () => ({
    FILES_CLOSE_TAB_INJECTION_KEY: Symbol("files-close-tab-injection-key"),
}))

vi.mock("@kestra-io/design-system", async (importOriginal) => {
    const actual = await importOriginal() as Record<string, unknown>
    return {
        ...actual,
        KsEditor: {
            name: "KsEditor",
            template: "<div data-test=\"ks-editor\" />",
            props: ["modelValue", "original", "readOnly", "lang", "schemaType", "navbar", "path", "options"],
            emits: ["update:modelValue"],
        },
    }
})

vi.mock("vue-router", () => ({
    useRouter: () => ({push: vi.fn()}),
    useRoute: () => ({query: {}, params: {}}),
}))

import {useFlowStore} from "../../stores/flow"
import FlowFileEditorTab, {FILES_SET_DIRTY_INJECTION_KEY, FILES_UPDATE_CONTENT_INJECTION_KEY} from "./FlowFileEditorTab.vue"

const BUFFER = "id: flow_1\nnamespace: company.team\ntasks:\n  - id: hello\n    type: io.kestra.plugin.core.log.Log\n"
const MUTATED = `${BUFFER}labels:\n  managed-by: governance\n`

function mountTab(flow = true) {
    return i18nMount(FlowFileEditorTab, {
        props: {name: "Flow.yaml", extension: "yaml", path: "Flow.yaml", flow, dirty: false},
        global: {
            provide: {
                [FILES_SET_DIRTY_INJECTION_KEY as symbol]: vi.fn(),
                [FILES_UPDATE_CONTENT_INJECTION_KEY as symbol]: vi.fn(),
            },
        },
    })
}

function editor(wrapper: ReturnType<typeof mountTab>) {
    return wrapper.findComponent({name: "KsEditor"})
}

describe("FlowFileEditorTab policy mutation preview", () => {
    let flowStore: {
        flowYaml: string
        flowYamlOrigin: string
        previewSource: string | undefined
        declinePreview: (() => void) | null
        previewBanner: FlowPreviewBanner | undefined
        isReadOnly: boolean
        readOnlySystemLabel: boolean
    }

    beforeEach(() => {
        flowStore = useFlowStore() as unknown as typeof flowStore
        flowStore.flowYaml = BUFFER
        flowStore.flowYamlOrigin = BUFFER
        flowStore.previewSource = undefined
        flowStore.declinePreview = null
        flowStore.previewBanner = undefined
        flowStore.isReadOnly = false
        flowStore.readOnlySystemLabel = false
    })

    test("shouldEditTheBufferDirectlyWhenNoPreviewSource", () => {
        const wrapper = mountTab()

        expect(editor(wrapper).props("modelValue")).toBe(BUFFER)
        expect(editor(wrapper).props("original")).toBeUndefined()
        expect(editor(wrapper).props("readOnly")).toBe(false)
    })

    test("shouldDiffPreviewAgainstBufferWhenPreviewSourceIsSet", async () => {
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        await flushPromises()

        // `original` is what makes KsEditor build a Monaco diff editor, so the mutated
        // lines are what the user actually sees.
        expect(editor(wrapper).props("original")).toBe(BUFFER)
        expect(editor(wrapper).props("modelValue")).toBe(MUTATED)
        expect(editor(wrapper).props("readOnly")).toBe(true)
    })

    test("shouldRestoreTheBufferWhenPreviewSourceIsCleared", async () => {
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        await flushPromises()
        flowStore.previewSource = undefined
        await flushPromises()

        expect(editor(wrapper).props("original")).toBeUndefined()
        expect(editor(wrapper).props("modelValue")).toBe(BUFFER)
        expect(editor(wrapper).props("readOnly")).toBe(false)
    })

    test("shouldKeepBufferUntouchedWhenEditorEmitsWhilePreviewing", async () => {
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        await flushPromises()
        await editor(wrapper).vm.$emit("update:modelValue", MUTATED)

        expect(flowStore.flowYaml).toBe(BUFFER)
    })

    test("shouldStayReadOnlyForPreviewWhenFlowIsAlreadyReadOnly", async () => {
        flowStore.isReadOnly = true
        const wrapper = mountTab()

        expect(editor(wrapper).props("readOnly")).toBe(true)

        flowStore.previewSource = MUTATED
        await flushPromises()

        expect(editor(wrapper).props("readOnly")).toBe(true)
    })

    test("shouldIgnorePreviewSourceForNamespaceFilesWhenTabIsNotTheFlow", async () => {
        const wrapper = mountTab(false)

        flowStore.previewSource = MUTATED
        await flushPromises()

        expect(editor(wrapper).props("original")).toBeUndefined()
        expect(editor(wrapper).props("modelValue")).toBe("")
    })

    // Bug 1 (kestra-io/kestra#19330 review): the read-only lock must explain itself and offer a way
    // out, rather than reading as a dead end.
    test("shouldShowNoBannerWhenNotPreviewing", () => {
        const wrapper = mountTab()

        expect(wrapper.find("[data-test=\"flow-preview-banner\"]").exists()).toBe(false)
    })

    test("shouldShowTheDismissBannerWhilePreviewing", async () => {
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        await flushPromises()

        expect(wrapper.find("[data-test=\"flow-preview-banner\"]").text()).toContain("ai.copilot.draft.previewBanner")
        expect(wrapper.find("[data-test=\"flow-preview-dismiss\"]").text()).toBe("ai.copilot.draft.dismiss")
    })

    test("shouldCallDeclinePreviewWhenTheBannerDismissIsClicked", async () => {
        const decline = vi.fn()
        flowStore.declinePreview = decline
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        await flushPromises()
        await wrapper.find("[data-test=\"flow-preview-dismiss\"]").trigger("click")

        expect(decline).toHaveBeenCalled()
    })

    test("shouldShowTheBannerSetWithThePreviewAndRunItsActionInsteadOfDecliningCopilot", async () => {
        const decline = vi.fn()
        const onAction = vi.fn()
        flowStore.declinePreview = decline
        const wrapper = mountTab()

        flowStore.previewSource = MUTATED
        flowStore.previewBanner = {message: "Previewing policy changes", actionLabel: "Turn off preview", onAction}
        await flushPromises()
        const banner = wrapper.find("[data-test=\"flow-preview-banner\"]")
        expect(banner.text()).toContain("Previewing policy changes")
        expect(banner.text()).not.toContain("ai.copilot")

        await wrapper.find("[data-test=\"flow-preview-dismiss\"]").trigger("click")

        expect(onAction).toHaveBeenCalled()
        expect(decline).not.toHaveBeenCalled()
    })

    // kestra-io/kestra#19811: a flow labelled system.readOnly is locked, so the editor says where to change it.
    test("shouldExplainTheLockWhenTheFlowIsLabelledReadOnly", () => {
        flowStore.isReadOnly = true
        flowStore.readOnlySystemLabel = true
        const wrapper = mountTab()

        const banner = wrapper.find("[data-test=\"flow-read-only-banner\"]")
        expect(banner.text()).toContain("flow_read_only_banner.managed_outside")
        expect(banner.text()).toContain("flow_read_only_banner.how_to_edit")
        expect(editor(wrapper).props("readOnly")).toBe(true)
    })

    test("shouldShowNoReadOnlyBannerForAFlowLockedForAnotherReason", () => {
        flowStore.isReadOnly = true
        const wrapper = mountTab()

        expect(wrapper.find("[data-test=\"flow-read-only-banner\"]").exists()).toBe(false)
    })

    test("shouldShowNoReadOnlyBannerForANamespaceFile", () => {
        flowStore.readOnlySystemLabel = true
        const wrapper = mountTab(false)

        expect(wrapper.find("[data-test=\"flow-read-only-banner\"]").exists()).toBe(false)
    })
})
