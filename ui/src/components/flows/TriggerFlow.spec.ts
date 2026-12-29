import {afterEach, describe, it, expect, vi} from "vitest"
const loadFlowForExecution = vi.fn().mockResolvedValue(undefined)
const validateExecution = vi.fn().mockResolvedValue({checks: [], inputs: []})
const executionsStore: {flow?: object} = {}

const posthogEvents = vi.fn()
vi.mock("../../stores/api", () => ({
    useApiStore: () => ({posthogEvents}),
}))

vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => Object.assign(executionsStore, {loadFlowForExecution, validateExecution, loadNamespaces: vi.fn(), flowsExecutable: [], namespaces: []}),
}))


const flowStore: {executeFlow: boolean | "publish"} = {executeFlow: false}
vi.mock("../../stores/flow", () => ({
    useFlowStore: () => flowStore,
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
    Object.assign(flowStore, {executeFlow: false})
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

    it("loads the revision it runs, so the dialog shows that revision's inputs", () => {
        loadFlowForExecution.mockClear()
        mountTriggerFlow({revision: 4})

        expect(loadFlowForExecution).toHaveBeenCalledWith({flowId: "my_flow", namespace: "company.team", revision: 4, store: true})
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

describe("TriggerFlow — execution requested before it mounted", () => {
    it.each([
        {when: "a request", disabled: false, opens: true},
        {when: "a request on a disabled button", disabled: true, opens: false},
    ])("consumes $when, so the next one is not swallowed", async ({disabled, opens}) => {
        posthogEvents.mockClear()
        flowStore.executeFlow = true

        mountTriggerFlow({disabled, answersExecuteRequest: true})
        await flushPromises()

        expect(posthogEvents.mock.calls.some(([event]) => event.action === "open_modal")).toBe(opens)
        expect(flowStore.executeFlow).toBe(false)
    })

    it("leaves a request to the button meant to answer it", async () => {
        posthogEvents.mockClear()
        flowStore.executeFlow = "publish"

        mountTriggerFlow()
        await flushPromises()

        expect(posthogEvents.mock.calls.some(([event]) => event.action === "open_modal")).toBe(false)
        expect(flowStore.executeFlow).toBe("publish")
    })
})

describe("TriggerFlow — label", () => {
    it("replaces the Execute text with the given label", () => {
        const wrapper = i18nMount(TriggerFlow, {
            props: {flowId: "my_flow", namespace: "company.team", label: "Execute revision 4"},
            global: {stubs: {KsDialog: true}},
        })

        expect(wrapper.get("#execute-button").text()).toBe("Execute revision 4")
    })
})

describe("TriggerFlow — publishing a draft from the dialog", () => {
    const publish = vi.fn().mockResolvedValue(true)

    it.each([
        {request: "publish" as const, saved: true, publishes: true},
        {request: "publish" as const, saved: false, publishes: undefined},
        {request: true, saved: true, publishes: false},
    ])("on a $request request with the draft saved: $saved, the dialog publishes on submit: $publishes", async ({request, saved, publishes}) => {
        posthogEvents.mockClear()
        validateExecution.mockClear()
        const saveDraft = vi.fn().mockResolvedValue(saved)
        Object.assign(flowStore, {executeFlow: request})

        const wrapper = mountTriggerFlow({saveDraft, publish, answersExecuteRequest: true})
        await flushPromises()

        const opened = posthogEvents.mock.calls.some(([event]) => event.action === "open_modal")
        expect(opened).toBe(publishes !== undefined)
        expect(saveDraft).toHaveBeenCalledTimes(request === "publish" ? 1 : 0)
        if (!opened) return
        const flowRun = wrapper.findComponent(FlowRun)
        expect(flowRun.props("beforeExecute")).toBe(publishes ? publish : undefined)
        expect(flowRun.props("buttonText")).toBe(publishes ? "publish_and_execute" : "launch execution")
    })

    it("refuses a publish request when it was given no way to publish", async () => {
        posthogEvents.mockClear()
        const saveDraft = vi.fn().mockResolvedValue(true)
        Object.assign(flowStore, {executeFlow: "publish"})

        mountTriggerFlow({saveDraft, answersExecuteRequest: true})
        await flushPromises()

        expect(saveDraft).not.toHaveBeenCalled()
        expect(posthogEvents.mock.calls.some(([event]) => event.action === "open_modal")).toBe(false)
    })

    it("validates the inputs against the saved draft revision, not the published one", async () => {
        validateExecution.mockClear()
        executionsStore.flow = {id: "my_flow", namespace: "company.team", revision: 2, draft: true}
        Object.assign(flowStore, {executeFlow: "publish"})

        const wrapper = mountTriggerFlow({saveDraft: vi.fn().mockResolvedValue(true), publish, answersExecuteRequest: true})
        await flushPromises()
        await wrapper.findComponent(FlowRun).props("validate")!()

        expect(validateExecution).toHaveBeenCalledWith(expect.objectContaining({revision: 2}))
    })

    it.each([
        {request: "publish" as const, focuses: 1},
        {request: true, focuses: 0},
    ])("focuses the dialog's main button only when it publishes ($request request)", async ({request, focuses}) => {
        const focusExecute = vi.fn()
        Object.assign(flowStore, {executeFlow: request})
        const wrapper = i18nShallowMount(TriggerFlow, {
            props: {flowId: "my_flow", namespace: "company.team", saveDraft: vi.fn().mockResolvedValue(true), publish, answersExecuteRequest: true},
            global: {stubs: {
                KsDialog: {name: "KsDialog", template: "<div><slot /><slot name=\"footer\" /></div>"},
                FlowRunActions: {template: "<div />", props: ["flowRun", "onCancel"], methods: {focusExecute}},
            }},
        })
        await flushPromises()

        wrapper.findAllComponents({name: "KsDialog"})[0].vm.$emit("opened")

        expect(focusExecute).toHaveBeenCalledTimes(focuses)
    })

    it("saves the draft once when the button is clicked again while it saves", async () => {
        let finishSave: (saved: boolean) => void = () => {}
        const saveDraft = vi.fn(() => new Promise<boolean>(resolve => finishSave = resolve))

        const wrapper = mountTriggerFlow({saveDraft, publish, publishFirst: true})
        const flowRun = wrapper.findComponent(FlowRun)
        const button = wrapper.findComponent({name: "KsButton"})
        button.vm.$emit("click")
        button.vm.$emit("click")
        finishSave(true)
        await flushPromises()

        expect(saveDraft).toHaveBeenCalledTimes(1)
        expect(flowRun.exists()).toBe(true)
    })
})
