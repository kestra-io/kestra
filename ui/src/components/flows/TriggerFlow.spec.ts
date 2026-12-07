import {afterEach, describe, it, expect, vi} from "vitest"
const loadFlowForExecution = vi.fn().mockResolvedValue(undefined)
const validateExecution = vi.fn().mockResolvedValue({checks: [], inputs: []})
const executionsStore: {flow?: object} = {}

vi.mock("../../stores/api", () => ({
    useApiStore: () => ({posthogEvents: vi.fn()}),
}))

vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => Object.assign(executionsStore, {loadFlowForExecution, validateExecution, loadNamespaces: vi.fn(), flowsExecutable: [], namespaces: []}),
}))


vi.mock("../../stores/flow", () => ({
    useFlowStore: () => ({executeFlow: false}),
}))

const toastSuccess = vi.fn()
vi.mock("../../utils/toast", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: () => ({success: toastSuccess, error: vi.fn(), confirm: vi.fn()}),
}))

import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import TriggerFlow from "./TriggerFlow.vue"
import FlowRun from "./FlowRun.vue"
import {i18nMount, i18nShallowMount} from "../../../tests/unit/i18nMount"
import {routedPinia} from "../../../tests/unit/memoryRouter"

afterEach(() => {
    executionsStore.flow = undefined
})

function mountTriggerFlow(props: Record<string, unknown> = {}, slots: Record<string, string> = {}) {
    return i18nShallowMount(TriggerFlow, {
        props: {flowId: "my_flow", namespace: "company.team", ...props},
        slots,
        // The real dialog keeps its content unmounted until opened, hiding the FlowRun these
        // tests reach for, so it renders its default slot instead.
        global: {stubs: {KsDialog: {template: "<div><slot /></div>"}}},
    })
}

describe("TriggerFlow — submit override", () => {
    it("forwards the submit prop to FlowRun as replaySubmit", () => {
        const submit = vi.fn()
        const wrapper = mountTriggerFlow({submit})

        expect(wrapper.findComponent(FlowRun).props("replaySubmit")).toBe(submit)
    })

    it("validates the inputs through the validate prop instead of the flow's endpoint", async () => {
        setActivePinia(routedPinia())
        executionsStore.flow = {id: "my_flow", namespace: "company.team", inputs: [{id: "reason", type: "STRING"}]}
        const validate = vi.fn().mockResolvedValue({checks: [], inputs: []})

        i18nMount(TriggerFlow, {
            props: {flowId: "my_flow", namespace: "company.team", validate},
            global: {
                stubs: {
                    KsDialog: {template: "<div><slot /></div>"},
                    KsMarkdown: {template: "<div />"},
                    KsEditor: {template: "<div />"},
                    Curl: true,
                    WebhookCurl: true,
                    LabelInput: true,
                    FlowRunActions: true,
                },
            },
        })
        await flushPromises()

        expect(validate).toHaveBeenCalled()
        expect(validateExecution).not.toHaveBeenCalled()
    })

    it("defaults to the normal execute path (replaySubmit unset) when no submit override is given", () => {
        const wrapper = mountTriggerFlow()

        expect(wrapper.findComponent(FlowRun).props("replaySubmit")).toBeFalsy()
    })
})

describe("TriggerFlow — lazy loading", () => {
    it("does not load the flow on mount when lazy", () => {
        loadFlowForExecution.mockClear()
        mountTriggerFlow({lazy: true})

        expect(loadFlowForExecution).not.toHaveBeenCalled()
    })

    it("loads the flow on click when lazy", async () => {
        loadFlowForExecution.mockClear()
        const wrapper = mountTriggerFlow({lazy: true})

        await wrapper.find("#execute-button").trigger("click")

        expect(loadFlowForExecution).toHaveBeenCalledWith({flowId: "my_flow", namespace: "company.team", store: true})
    })

    it("loads the flow on mount when not lazy (default, unchanged behavior)", () => {
        loadFlowForExecution.mockClear()
        mountTriggerFlow()

        expect(loadFlowForExecution).toHaveBeenCalledWith({flowId: "my_flow", namespace: "company.team", store: true})
    })
})

describe("TriggerFlow — #button slot", () => {
    it("renders the slot content instead of the default button, and its execute opens the dialog", async () => {
        loadFlowForExecution.mockClear()
        const wrapper = mountTriggerFlow({lazy: true}, {
            button: "<template #button=\"{execute}\"><button class=\"custom-trigger\" @click=\"execute()\">Run it</button></template>",
        })

        expect(wrapper.find("#execute-button").exists()).toBe(false)
        const custom = wrapper.find(".custom-trigger")
        expect(custom.exists()).toBe(true)

        await custom.trigger("click")

        expect(loadFlowForExecution).toHaveBeenCalledWith({flowId: "my_flow", namespace: "company.team", store: true})
    })
})

describe("TriggerFlow — execution-started feedback", () => {
    it("toasts on its own when it owns the submission", async () => {
        toastSuccess.mockClear()
        const wrapper = mountTriggerFlow()

        wrapper.findComponent(FlowRun).vm.$emit("executionTrigger")
        await wrapper.vm.$nextTick()

        expect(toastSuccess).toHaveBeenCalledTimes(1)
    })

    it("stays silent when a submit override owns the feedback, so the caller's toast is not duplicated", async () => {
        toastSuccess.mockClear()
        const wrapper = mountTriggerFlow({submit: vi.fn()})

        wrapper.findComponent(FlowRun).vm.$emit("executionTrigger")
        await wrapper.vm.$nextTick()

        expect(toastSuccess).not.toHaveBeenCalled()
    })
})

describe("TriggerFlow — blocked by unpublished changes", () => {
    it("explains instead of executing, and stays greyed rather than disabled", async () => {
        loadFlowForExecution.mockClear()
        const wrapper = mountTriggerFlow({blockedReason: "Publish first", lazy: true})
        const button = wrapper.findComponent({name: "KsButton"})

        expect(button.props("softDisabled")).toBe(true)
        expect(button.props("tooltip")).toBe("Publish first")
        await wrapper.find("#execute-button").trigger("click")

        expect(wrapper.emitted("blocked")).toHaveLength(1)
        expect(loadFlowForExecution).not.toHaveBeenCalled()
    })
})
