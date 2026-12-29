import {afterEach, describe, expect, it, vi} from "vitest"
import {mount, type VueWrapper} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"
import KestraDesignSystem, {KsTooltip} from "@kestra-io/design-system"
import {i18nMount} from "../../../../../../tests/unit/i18nMount"
import {defineComponent, nextTick} from "vue"
import en from "../../../../../translations/en.json"
import {useExecutionsStore} from "../../../../../stores/executions"
import {useFlowStore} from "../../../../../stores/flow"
import Restart from "./Restart.vue"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "executions/update"}),
    useRouter: () => ({push: vi.fn(), resolve: vi.fn(() => ({href: ""})), currentRoute: {value: {params: {}}}}),
}))

vi.mock("../../../../../utils/toast", () => {
    const toast = () => ({success: vi.fn(), error: vi.fn(), confirm: vi.fn()})
    return {useToast: toast, makeToast: toast}
})

const mounted: VueWrapper[] = []

afterEach(() => mounted.splice(0).forEach((wrapper) => wrapper.unmount()))

function mountRestart(state: string) {
    setActivePinia(createPinia())
    const wrapper = mount(Restart, {
        props: {
            isReplay: true,
            execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: state}},
        },
        global: {
            plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
        },
    })
    mounted.push(wrapper)
    return wrapper
}

describe("Restart (replay)", () => {
    it.each([
        // QUEUED and RETRYING are not running but not terminated either: the API rejects a
        // replay of either with a 409, so the button must stay disabled for them too.
        ["QUEUED", true],
        ["RETRYING", true],
        ["RUNNING", true],
        ["SUCCESS", false],
        ["FAILED", false],
        ["KILLED", false],
    ])("disables replay when execution state is %s: disabled=%s", (state, expectDisabled) => {
        const wrapper = mountRestart(state)

        expect(wrapper.find("button").attributes("disabled") !== undefined).toBe(expectDisabled)
    })
})

describe("Restart (replay from a task)", () => {
    it("shows markup in a task id as text in the tooltip", () => {
        // Given
        setActivePinia(createPinia())

        // When
        const wrapper = i18nMount(Restart, {
            locales: en,
            props: {
                isReplay: true,
                taskRun: {id: "tr1", taskId: "<b>transform</b>", attempts: [{}]},
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "SUCCESS"}},
            },
        })
        mounted.push(wrapper)

        // Then
        expect(wrapper.findComponent(KsTooltip).props("content")).toContain("<code>&lt;b&gt;transform&lt;/b&gt;</code>")
    })
})

describe("Restart (subflow child)", () => {
    const messages = {en: {"restart subflow warning": "Created by a {parent}.", "restart subflow warning link": "parent execution"}}

    function mountChild(trigger: Record<string, unknown> | undefined) {
        setActivePinia(createPinia())
        const wrapper = mount(Restart, {
            props: {
                execution: {id: "child1", namespace: "tests", flowId: "child-flow", flowRevision: 1, state: {current: "FAILED"}, trigger},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /></div>"}, RouterLink: {inheritAttrs: false, props: ["to"], template: "<a data-test='parent-link'><slot /></a>"}},
            },
        })
        mounted.push(wrapper)
        return wrapper
    }

    async function openDialog(wrapper: VueWrapper) {
        await wrapper.find("button").trigger("click")
    }

    it("shouldWarnAboutTheParentWhenExecutionWasCreatedBySubflowTask", async () => {
        const wrapper = mountChild({
            type: "io.kestra.plugin.core.flow.Subflow",
            variables: {executionId: "parent1", namespace: "tests", flowId: "parent-flow"},
        })

        await openDialog(wrapper)

        expect(wrapper.find("[data-test='restart-subflow-warning']").text()).toContain("Created by a")
        expect(wrapper.find("[data-test='parent-link']").text()).toBe("parent execution")
        expect(wrapper.findAll("button").at(-1)!.attributes("disabled")).toBeUndefined()
    })

    it.each([
        ["without a trigger", undefined],
        ["from a schedule", {type: "io.kestra.plugin.core.trigger.Schedule", variables: {}}],
    ])("shouldNotWarnWhenExecutionIsCreated %s", async (_name, trigger) => {
        const wrapper = mountChild(trigger)

        await openDialog(wrapper)

        expect(wrapper.find("[data-test='restart-subflow-warning']").exists()).toBe(false)
    })
})

describe("Restart (replay revision check)", () => {
    const taskRun = {id: "tr1", taskId: "transform", attempts: [{}]}

    async function openReplayDialog(validateReplay: () => Promise<unknown>, radio = 1) {
        setActivePinia(createPinia())
        const executionsStore = useExecutionsStore()
        const flowStore = useFlowStore()
        flowStore.revisions = [{revision: 1}, {revision: 2}] as typeof flowStore.revisions
        flowStore.loadRevisions = vi.fn()
        executionsStore.loadFlowForExecution = vi.fn().mockResolvedValue({inputs: []})
        executionsStore.validateReplay = vi.fn(validateReplay) as typeof executionsStore.validateReplay
        executionsStore.replayExecution = vi.fn().mockResolvedValue({id: "replayed", namespace: "tests", flowId: "flow1"}) as typeof executionsStore.replayExecution

        const wrapper = mount(Restart, {
            props: {
                isReplay: true,
                taskRun,
                attemptIndex: 0,
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "SUCCESS"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: en}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")
        await nextTick()
        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-confirm']").exists()).toBe(true))
        if (radio !== 0) await wrapper.findAll("input[type='radio']")[radio].setValue(true)
        await nextTick()

        return {wrapper, executionsStore}
    }

    it("shouldValidateTheLatestRevisionBeforeReplayingFromTheTask", async () => {
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.resolve())

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-valid']").exists()).toBe(true))

        expect(executionsStore.validateReplay).toHaveBeenCalledWith({executionId: "exec1", taskRunId: "tr1", revision: 2})
        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from transform")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })

    it("shouldBlockTheReplayAndOfferToReplayFromStartWhenTheRevisionIsRefused", async () => {
        const refusal = {problem: {type: "about:blank", status: 409, title: "Conflict", detail: "Input 'name' has been removed."}}
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.reject(Object.assign(new Error("Conflict"), refusal)))

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-refused']").exists()).toBe(true))
        expect(wrapper.find("[data-test='replay-check-refused']").text()).toContain("Input 'name' has been removed.")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeDefined()

        await wrapper.find("[data-test='replay-whole-instead']").trigger("click")

        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from start")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()

        await wrapper.find("[data-test='replay-confirm']").trigger("click")

        expect(executionsStore.replayExecution).toHaveBeenCalledWith(expect.objectContaining({taskRunId: undefined, revision: 2}))
    })

    it("shouldNotBlockTheReplayWhenTheCheckFailsWithoutAVerdict", async () => {
        const {wrapper} = await openReplayDialog(() => Promise.reject(new Error("Network Error")))

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-error']").exists()).toBe(true))

        expect(wrapper.find("[data-test='replay-check-refused']").exists()).toBe(false)
        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from transform")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })

    it("shouldNotValidateWhenTheOriginalRevisionIsSelected", async () => {
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.resolve(), 0)

        expect(executionsStore.validateReplay).not.toHaveBeenCalled()
        expect(wrapper.find("[data-test='replay-check-valid']").exists()).toBe(false)
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })
})

describe("Restart (replay with modified inputs)", () => {
    const ReplayWithInputsStub = defineComponent({
        name: "ReplayWithInputs",
        props: {revision: {type: Number, default: undefined}},
        template: "<div data-test='replay-with-inputs' />",
    })

    async function openModifyInputs(radio: number) {
        setActivePinia(createPinia())
        const executionsStore = useExecutionsStore()
        const flowStore = useFlowStore()
        flowStore.revisions = [{revision: 1}, {revision: 2}] as typeof flowStore.revisions
        flowStore.loadRevisions = vi.fn()
        executionsStore.loadFlowForExecution = vi.fn().mockResolvedValue({inputs: [{id: "name", type: "STRING"}]})

        const wrapper = mount(Restart, {
            props: {
                isReplay: true,
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "FAILED"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: en}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}, ReplayWithInputs: ReplayWithInputsStub},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")
        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-confirm']").exists()).toBe(true))
        await wrapper.findAll("input[type='radio']")[radio].setValue(true)
        await nextTick()
        await wrapper.find("[data-test='replay-confirm']").trigger("click")
        await vi.waitFor(() => expect(wrapper.findComponent(ReplayWithInputsStub).exists()).toBe(true))
        return wrapper.findComponent(ReplayWithInputsStub)
    }

    it("shouldReplayOnTheLatestRevisionWhenLatestIsPicked", async () => {
        const replayWithInputs = await openModifyInputs(1)

        expect(replayWithInputs.props("revision")).toBe(2)
    })

    it("shouldReplayOnTheOriginalRevisionWhenOriginalIsPicked", async () => {
        const replayWithInputs = await openModifyInputs(0)

        expect(replayWithInputs.props("revision")).toBe(1)
    })
})

describe("Restart (confirmation)", () => {
    it("shouldShowTheExecutionRevisionInTheConfirmationDialog", async () => {
        setActivePinia(createPinia())
        const wrapper = i18nMount(Restart, {
            locales: en,
            props: {
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 3, state: {current: "FAILED"}},
            },
            global: {
                stubs: {KsDialog: {template: "<div><slot /></div>"}},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")

        const confirm = wrapper.find("[data-test=restart-confirm]")
        expect(confirm.text()).toBe("Are you sure you want to restart execution exec1? It reruns the failed tasks on revision 3, the revision this execution ran on.")
        expect(confirm.findAll("code").map((node) => node.text())).toEqual(["exec1", "3"])
    })
})
