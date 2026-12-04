import {afterEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"
import KestraDesignSystem from "@kestra-io/design-system"
import ErrorAlert from "./ErrorAlert.vue"
import {useExecutionsStore, type Execution} from "../../../../../stores/executions"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "executions/update"}),
    useRouter: () => ({push: vi.fn(), resolve: vi.fn(() => ({href: ""})), currentRoute: {value: {params: {}}}}),
}))

const execution = {id: "e1", namespace: "ns", flowId: "flow", kind: "NORMAL", state: {current: "FAILED"}} as unknown as Execution

const mountAlert = () => mount(ErrorAlert, {
    props: {execution},
    global: {
        plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
        stubs: {LogLine: true, RouterLink: true},
    },
})

describe("ErrorAlert", () => {
    afterEach(() => localStorage.clear())

    it("quotes the error of the execution on screen after switching to another one", async () => {
        setActivePinia(createPinia())
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(async ({executionId}) =>
            [{level: "ERROR", taskId: "fail", message: `${executionId} failure reason`}] as never,
        )
        const wrapper = mountAlert()
        await flushPromises()
        expect(wrapper.find(".error-preview").text()).toContain("e1 failure reason")

        await wrapper.setProps({execution: {...execution, id: "e2"} as Execution})
        await flushPromises()

        expect(wrapper.find(".error-preview").text()).toContain("e2 failure reason")
    })

    it("ignores the previous execution's errors when they arrive after the switch", async () => {
        setActivePinia(createPinia())
        let resolveE1!: (value: unknown) => void
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(({executionId}) =>
            executionId === "e1"
                ? new Promise(resolve => resolveE1 = resolve) as never
                : Promise.resolve([{level: "ERROR", taskId: "fail", message: "e2 failure reason"}] as never),
        )
        const wrapper = mountAlert()
        await wrapper.setProps({execution: {...execution, id: "e2"} as Execution})
        await flushPromises()

        resolveE1([{level: "ERROR", taskId: "fail", message: "e1 failure reason"}])
        await flushPromises()

        expect(wrapper.find(".error-preview").text()).toContain("e2 failure reason")
    })

    it("quotes the error of the task that failed first rather than a later error handler's log", async () => {
        setActivePinia(createPinia())
        const failed = (id: string, date: string) => ({id, state: {current: "FAILED", histories: [{state: "RUNNING", date: "2026-10-14T11:55:00Z"}, {state: "FAILED", date}]}})
        const execution = {
            id: "e1",
            namespace: "ns",
            flowId: "flow",
            kind: "NORMAL",
            state: {current: "FAILED"},
            taskRunList: [
                failed("parent", "2026-10-14T11:55:03Z"),
                failed("boom", "2026-10-14T11:55:01Z"),
                {id: "on_error", state: {current: "SUCCESS", histories: [{state: "SUCCESS", date: "2026-10-14T11:55:02Z"}]}},
            ],
        } as unknown as Execution
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(async ({params}) =>
            (params?.["filters[taskRunId][EQUALS]"] === "boom"
                ? [{level: "ERROR", taskId: "boom", message: "The real reason it failed"}]
                : [{level: "ERROR", taskId: "on_error", message: "error branch ran"}]) as never,
        )

        const wrapper = mount(ErrorAlert, {
            props: {execution},
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
                stubs: {LogLine: true, RouterLink: true},
            },
        })
        await flushPromises()

        expect(wrapper.text()).toContain("The real reason it failed")
        expect(wrapper.text()).not.toContain("error branch ran")
    })
})
