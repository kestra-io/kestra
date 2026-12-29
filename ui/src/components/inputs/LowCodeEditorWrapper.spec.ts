import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {type Directive, nextTick, reactive} from "vue"
import {createI18n} from "vue-i18n"

const fetchGraph = vi.hoisted(() => vi.fn<() => Promise<void>>())
const onEdit = vi.hoisted(() => vi.fn())
const loadGraphFromSource = vi.hoisted(() => vi.fn())

const flowStoreHolder = vi.hoisted(() => ({
    current: undefined as unknown as {
        flowYaml: string
        flowGraph: {nodes: unknown[]; edges: unknown[]}
        invalidGraph: boolean
        flow: {id?: string; namespace?: string} | undefined
        flowParsed: {id?: unknown; namespace?: unknown} | undefined
        isCreating: boolean
        expandedSubflows: string[]
        isAllowedEdit: boolean
        isReadOnly: boolean
        fetchGraph: typeof fetchGraph
        onEdit: typeof onEdit
        loadGraphFromSource: typeof loadGraphFromSource
    },
}))
const toastError = vi.hoisted(() => vi.fn())

vi.mock("../../stores/flow", () => ({
    useFlowStore: () => flowStoreHolder.current,
}))

vi.mock("../../utils/toast", () => ({
    useToast: () => ({error: toastError}),
}))

vi.mock("./LowCodeEditor.vue", () => ({
    default: {
        name: "LowCodeEditor",
        props: ["flowId", "namespace"],
        emits: ["expand-subflow"],
        template: "<button data-test='expand' @click=\"$emit('expand-subflow', ['child'])\" />",
    },
}))

import LowCodeEditorWrapper from "./LowCodeEditorWrapper.vue"

const i18n = createI18n({
    legacy: false,
    globalInjection: true,
    locale: "en",
    messages: {
        en: {
            "topology-graph": {
                load_error: "Could not load the topology graph. Please try again.",
            },
        },
    },
})

const loadingDirective: Directive<HTMLElement, boolean> = {
    mounted(element, binding) {
        element.dataset.loading = String(binding.value)
    },
    updated(element, binding) {
        element.dataset.loading = String(binding.value)
    },
}

function mountWrapper() {
    return mount(LowCodeEditorWrapper, {
        global: {
            plugins: [i18n],
            directives: {"ks-loading": loadingDirective},
            stubs: {KsAlert: true},
        },
    })
}

describe("LowCodeEditorWrapper", () => {
    beforeEach(() => {
        fetchGraph.mockReset()
        onEdit.mockReset()
        loadGraphFromSource.mockReset()
        toastError.mockReset()
        flowStoreHolder.current = reactive({
            flowYaml: "id: parent\nnamespace: company.team\ntasks: []\n",
            flowGraph: {nodes: [], edges: []},
            invalidGraph: false,
            flow: {id: "parent", namespace: "company.team"},
            flowParsed: undefined,
            isCreating: false,
            expandedSubflows: [],
            isAllowedEdit: true,
            isReadOnly: false,
            fetchGraph,
            onEdit,
            loadGraphFromSource,
        })
        vi.spyOn(console, "error").mockImplementation(() => {})
    })

    afterEach(() => {
        vi.restoreAllMocks()
    })

    it("should refetch the graph when a subflow is expanded", async () => {
        let resolveFetch = () => {}
        fetchGraph.mockImplementation(() => new Promise<void>(resolve => {
            resolveFetch = resolve
        }))

        const wrapper = mountWrapper()

        await wrapper.get("[data-test='expand']").trigger("click")
        await nextTick()

        expect(flowStoreHolder.current.expandedSubflows).toEqual(["child"])
        expect(fetchGraph).toHaveBeenCalledOnce()
        expect(wrapper.get("#topologyWrapper").attributes("data-loading")).toBe("true")

        resolveFetch()
        await flushPromises()

        expect(wrapper.get("#topologyWrapper").attributes("data-loading")).toBe("false")
    })

    it("should restore expanded subflows and show an error when the graph request fails", async () => {
        flowStoreHolder.current.expandedSubflows = ["existing"]
        fetchGraph.mockRejectedValueOnce({status: 500})
        const wrapper = mountWrapper()

        await wrapper.get("[data-test='expand']").trigger("click")
        await flushPromises()

        expect(flowStoreHolder.current.expandedSubflows).toEqual(["existing"])
        expect(toastError).toHaveBeenCalledWith("Could not load the topology graph. Please try again.")
        expect(wrapper.get("#topologyWrapper").attributes("data-loading")).toBe("false")
    })

    it("should flag the canvas as stale when the source stops compiling", async () => {
        flowStoreHolder.current.invalidGraph = true
        const wrapper = mountWrapper()
        await nextTick()

        expect(wrapper.find("[data-test='topology-stale-graph']").exists()).toBe(true)
        expect(wrapper.find("[data-test='expand']").exists()).toBe(true)
    })

    it("should not duplicate the store error when expanding a missing subflow", async () => {
        fetchGraph.mockRejectedValueOnce({status: 404})
        const wrapper = mountWrapper()

        await wrapper.get("[data-test='expand']").trigger("click")
        await flushPromises()

        expect(flowStoreHolder.current.expandedSubflows).toEqual([])
        expect(toastError).not.toHaveBeenCalled()
    })

    it("should track live YAML id and namespace while creating a flow and preserve the last valid values on invalid YAML", async () => {
        flowStoreHolder.current.isCreating = true
        flowStoreHolder.current.flow = {id: "flow_4462019", namespace: "company.team"}
        flowStoreHolder.current.flowParsed = {id: "flow_4462019", namespace: "company.team"}

        const wrapper = mountWrapper()
        const editor = wrapper.findComponent({name: "LowCodeEditor"})

        expect(editor.props("flowId")).toBe("flow_4462019")
        expect(editor.props("namespace")).toBe("company.team")

        flowStoreHolder.current.flowParsed = {id: "getting_started", namespace: "my.team"}
        await nextTick()

        expect(editor.props("flowId")).toBe("getting_started")
        expect(editor.props("namespace")).toBe("my.team")

        flowStoreHolder.current.flowParsed = undefined
        await nextTick()

        expect(editor.props("flowId")).toBe("getting_started")
        expect(editor.props("namespace")).toBe("my.team")

        flowStoreHolder.current.flowParsed = {id: "   ", namespace: ""}
        await nextTick()

        expect(editor.props("flowId")).toBe("getting_started")
        expect(editor.props("namespace")).toBe("my.team")
    })

    it("should keep the persisted flow id and namespace on an existing flow", async () => {
        flowStoreHolder.current.isCreating = false
        flowStoreHolder.current.flow = {id: "saved_flow", namespace: "company.team"}
        flowStoreHolder.current.flowParsed = {id: "other_id", namespace: "other.ns"}

        const wrapper = mountWrapper()
        const editor = wrapper.findComponent({name: "LowCodeEditor"})

        expect(editor.props("flowId")).toBe("saved_flow")
        expect(editor.props("namespace")).toBe("company.team")
    })
})
