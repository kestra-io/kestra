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
const routeParams = vi.hoisted(() => ({value: {} as Record<string, string>}))
const playgroundStore = vi.hoisted(() => ({enabled: false, readyToStart: false, runUntilTask: vi.fn()}))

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
    useRoute: () => ({params: routeParams.value, query: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}))
vi.mock("../../composables/useEditorBindings", () => ({useEditorBindings: () => ({})}))
vi.mock("@kestra-io/topology", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/topology")>()),
    Topology: defineComponent({name: "Topology", props: ["lanesStorageKey"], render: () => h("div")}),
}))

import LowCodeEditor from "./LowCodeEditor.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

async function lanesStorageKey(props: {namespace?: string, flowId?: string, remembersLanes?: boolean}) {
    const wrapper = i18nMount(LowCodeEditor, {
        props: {flowGraph: {nodes: [], edges: [], clusters: []}, isReadOnly: true, remembersLanes: true, ...props},
        global: {stubs: {teleport: true}},
    })
    await flushPromises()
    return wrapper.findComponent({name: "Topology"}).props("lanesStorageKey")
}

describe("LowCodeEditor collapsed lanes storage key", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        routeParams.value = {}
    })

    it("shouldScopeTheCollapsedLanesToTheTenantNamespaceAndFlow", async () => {
        routeParams.value = {tenant: "acme"}

        expect(await lanesStorageKey({namespace: "company.team", flowId: "etl"}))
            .toBe("topology-collapsed-lanes:acme:company.team:etl")
    })

    it("shouldLeaveTheTenantEmptyWhenTheRouteHasNone", async () => {
        expect(await lanesStorageKey({namespace: "company.team", flowId: "etl"}))
            .toBe("topology-collapsed-lanes::company.team:etl")
    })

    it("shouldNotRememberLanesOfAFlowPreview", async () => {
        expect(await lanesStorageKey({namespace: "company.team", flowId: "etl", remembersLanes: false})).toBeUndefined()
    })

    it("shouldNotRememberLanesWithoutAFlow", async () => {
        expect(await lanesStorageKey({namespace: "company.team"})).toBeUndefined()
    })
})
