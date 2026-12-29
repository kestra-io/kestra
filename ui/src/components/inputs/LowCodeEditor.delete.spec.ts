import {afterEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {defineComponent, h, reactive} from "vue"
import {createPinia, setActivePinia} from "pinia"
import {SECTIONS} from "@kestra-io/design-system"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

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
const tabTracking = vi.hoisted(() => ({trackAuthoringAction: vi.fn()}))
vi.mock("../../utils/tabTracking", async (importOriginal) => ({
    ...(await importOriginal<typeof import("../../utils/tabTracking")>()),
    trackAuthoringAction: tabTracking.trackAuthoringAction,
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
vi.mock("@kestra-io/topology", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/topology")>()),
    Topology: defineComponent({name: "Topology", emits: ["delete"], render: () => h("div")}),
}))

import LowCodeEditor from "./LowCodeEditor.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const FLOW = `id: shared_id
namespace: company
tasks:
  - id: report
    type: io.kestra.plugin.core.log.Log
    message: report
  - id: notify
    type: io.kestra.plugin.core.log.Log
    message: notify
triggers:
  - id: report
    type: io.kestra.plugin.core.trigger.Webhook
    key: abc
`

interface ParsedIds {
    tasks?: {id: string}[]
    triggers?: {id: string}[]
}

describe("LowCodeEditor delete", () => {
    afterEach(() => {
        vi.useRealTimers()
        localStorage.clear()
    })

    it("shouldRemoveOnlyTheTriggerWhenATaskSharesItsId", async () => {
        // Given
        vi.useFakeTimers()
        setActivePinia(createPinia())
        flowStore.current = reactive({flowYaml: FLOW, flow: undefined, onEdit: vi.fn(), loadGraphFromSource: vi.fn(() => Promise.resolve())})
        const wrapper = i18nMount(LowCodeEditor, {
            props: {flowGraph: {nodes: [], edges: [], clusters: []}, isReadOnly: false},
            global: {stubs: {teleport: true}},
        })
        await flushPromises()

        // When
        wrapper.findComponent({name: "Topology"}).vm.$emit("delete", {id: "report", section: SECTIONS.TRIGGERS})
        await flushPromises()

        // Then
        const parsed = YAML_UTILS.parse<ParsedIds>(flowStore.current.flowYaml)
        expect(parsed?.tasks?.map((task) => task.id)).toEqual(["report", "notify"])
        expect(parsed?.triggers ?? []).toEqual([])
        expect(tabTracking.trackAuthoringAction).toHaveBeenCalledWith("task_deleted", "topology", {task_type: "io.kestra.plugin.core.trigger.Webhook"})
    })
})
