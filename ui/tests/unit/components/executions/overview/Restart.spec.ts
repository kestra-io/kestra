import {describe, expect, it, vi} from "vitest"
import {shallowMount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import en from "../../../../../src/translations/en.json"
import Restart from "../../../../../src/components/executions/overview/components/actions/Restart.vue"

vi.mock("vue-router", () => ({useRouter: () => ({})}))
vi.mock("../../../../../src/stores/flow", () => ({useFlowStore: () => ({})}))
vi.mock("../../../../../src/stores/executions", () => ({useExecutionsStore: () => ({})}))
vi.mock("override/stores/auth", () => ({useAuthStore: () => ({})}))
vi.mock("../../../../../src/utils/toast", () => ({useToast: () => ({})}))
vi.mock("../../../../../src/utils/axios", () => ({useAxios: () => ({})}))

describe("Restart (replay from a task)", () => {
    it("shows markup in a task id as text in the tooltip", () => {
        const wrapper = shallowMount(Restart, {
            props: {
                isReplay: true,
                taskRun: {id: "tr1", taskId: "<b>transform</b>", attempts: [{}]},
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", state: {current: "SUCCESS"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", messages: en})],
                renderStubDefaultSlot: true,
            },
        })

        expect(wrapper.find("el-tooltip").attributes("content")).toContain("<code>&lt;b&gt;transform&lt;/b&gt;</code>")
    })
})
