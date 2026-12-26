import {afterEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {defineComponent, h, reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
import {SECTIONS} from "@kestra-io/design-system"

const flowStore = vi.hoisted(() => ({
    current: {} as {flowYaml: string, flow: undefined, onEdit: () => void, loadGraphFromSource: () => Promise<void>},
}))

vi.mock("../../stores/flow", () => ({useFlowStore: () => flowStore.current}))
vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({graphExecutions: {}, progressEvents: [], taskRunSelections: new Map()}),
}))
vi.mock("../../stores/playground", () => ({
    usePlaygroundStore: () => ({available: false, readyToStart: false, runUntilTask: vi.fn()}),
}))
vi.mock("../../stores/core", () => ({useCoreStore: () => ({message: undefined})}))
vi.mock("../../stores/plugins", () => ({
    usePluginsStore: () => ({icons: {}, loadIcon: vi.fn(), fetchIcons: vi.fn(), flowSchema: undefined}),
}))
vi.mock("override/stores/auth", () => ({useAuthStore: () => ({user: undefined})}))
vi.mock("vue-router", () => ({
    useRoute: () => ({params: {}, query: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}))
vi.mock("../../composables/useEditorBindings", () => ({useEditorBindings: () => ({})}))
vi.mock("../../utils/toast", () => ({
    useToast: () => ({confirm: (_message: string, callback: () => unknown) => callback()}),
}))
vi.mock("../no-code/blocks/TaskEditModal.vue", () => ({
    default: defineComponent({name: "TaskEditModal", render: () => h("div", {"data-test": "task-edit-modal"})}),
}))
vi.mock("@kestra-io/topology", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/topology")>()),
    Topology: defineComponent({name: "Topology", emits: ["edit"], render: () => h("div")}),
}))

import LowCodeEditor from "./LowCodeEditor.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const FLOW = `id: shared_id
namespace: company
tasks:
  - id: report
    type: io.kestra.plugin.core.log.Log
    message: report
`

describe("LowCodeEditor task edit modal", () => {
    afterEach(() => {
        localStorage.clear()
    })

    it("closes the task edit modal when Escape is pressed", async () => {
        setActivePinia(createPinia())
        flowStore.current = reactive({flowYaml: FLOW, flow: undefined, onEdit: vi.fn(), loadGraphFromSource: vi.fn(() => Promise.resolve())})
        const wrapper = i18nMount(LowCodeEditor, {
            props: {flowGraph: {nodes: [], edges: [], clusters: []}, isReadOnly: false},
            global: {stubs: {teleport: true}},
        })
        await flushPromises()

        wrapper.findComponent({name: "Topology"}).vm.$emit("edit", {
            task: {id: "report", type: "io.kestra.plugin.core.log.Log"},
            section: SECTIONS.TASKS,
        })
        await flushPromises()
        expect(wrapper.find("[data-test='task-edit-modal']").exists()).toBe(true)

        window.dispatchEvent(new KeyboardEvent("keydown", {key: "Escape", bubbles: true, cancelable: true}))
        await flushPromises()

        expect(wrapper.find("[data-test='task-edit-modal']").exists()).toBe(false)
    })
})
