import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {defineComponent, h} from "vue"
import {createPinia, setActivePinia} from "pinia"

const executionsStore = vi.hoisted(() => ({
    execution: undefined as unknown,
    graphExecutions: {},
    progressEvents: [],
    taskRunSelections: new Map(),
    loadAugmentedGraph: vi.fn(),
}))
const playgroundStore = vi.hoisted(() => ({latestExecution: undefined as object | undefined, readyToStart: false, runUntilTask: vi.fn()}))

vi.mock("../../stores/flow", () => ({
    useFlowStore: () => ({flowYaml: "", flowParsed: undefined, flow: undefined, save: vi.fn(), loadGraphFromSource: vi.fn()}),
}))
vi.mock("../../stores/executions", () => ({useExecutionsStore: () => executionsStore}))
vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => playgroundStore}))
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
vi.mock("@kestra-io/topology", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/topology")>()),
    Topology: defineComponent({name: "Topology", props: ["openingTaskId"], render: () => h("div")}),
}))

import LowCodeEditor from "./LowCodeEditor.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const FAILED_EXECUTION = {
    id: "exec-1",
    namespace: "company",
    flowId: "flow",
    taskRunList: [
        {id: "run-1", taskId: "extract", state: {current: "SUCCESS"}},
        {id: "run-2", taskId: "transform", state: {current: "FAILED"}},
    ],
}

async function openingTaskId(isReadOnly: boolean) {
    const wrapper = i18nMount(LowCodeEditor, {
        props: {flowGraph: {nodes: [], edges: [], clusters: []}, isReadOnly},
        global: {stubs: {teleport: true}},
    })
    await flushPromises()
    return wrapper.findComponent({name: "Topology"}).props("openingTaskId")
}

describe("LowCodeEditor opening task", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        executionsStore.execution = FAILED_EXECUTION
        playgroundStore.latestExecution = undefined
    })

    it("shouldOpenAnExecutionOnItsFirstFailedTask", async () => {
        expect(await openingTaskId(true)).toBe("transform")
    })

    it("shouldOpenTheEditorOnTheStart", async () => {
        expect(await openingTaskId(false)).toBeUndefined()
    })

    it("shouldOpenThePlaygroundOnTheStartEvenAfterAFailure", async () => {
        playgroundStore.latestExecution = {}

        expect(await openingTaskId(true)).toBeUndefined()
    })
})
