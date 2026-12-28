import {describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"
import {defineComponent, nextTick} from "vue"
import KestraDesignSystem, {KsTooltip} from "@kestra-io/design-system"
import en from "../../../../../translations/en.json"
import Restart from "./Restart.vue"
import {useExecutionsStore} from "../../../../../stores/executions"
import {useFlowStore} from "../../../../../stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "executions/update"}),
    useRouter: () => ({push: vi.fn(), resolve: vi.fn(() => ({href: ""})), currentRoute: {value: {params: {}}}}),
}))

function mountRestart(state: string) {
    setActivePinia(createPinia())
    return mount(Restart, {
        props: {
            isReplay: true,
            execution: {id: "exec1", namespace: "tests", flowId: "flow1", state: {current: state}},
        },
        global: {
            plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
        },
    })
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
        const wrapper = mount(Restart, {
            props: {
                isReplay: true,
                taskRun: {id: "tr1", taskId: "<b>transform</b>", attempts: [{}]},
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "SUCCESS"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", messages: en}), KestraDesignSystem],
            },
        })

        // Then
        expect(wrapper.findComponent(KsTooltip).props("content")).toContain("<code>&lt;b&gt;transform&lt;/b&gt;</code>")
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
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}, ReplayWithInputs: ReplayWithInputsStub},
            },
        })

        await wrapper.find("button").trigger("click")
        await vi.waitFor(() => expect(wrapper.findAll("input[type='radio']").length).toBeGreaterThan(radio))
        await wrapper.findAll("input[type='radio']")[radio].setValue(true)
        await nextTick()
        await wrapper.findAll("button").find(button => button.text() === "execute")!.trigger("click")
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
