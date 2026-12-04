import {beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import * as OutputsAPI from "@kestra-io/kestra-sdk/outputs"
import ExecutionVariableExplorer from "./ExecutionVariableExplorer.vue"
import type {ExplorerSection} from "./SidebarList.vue"
import {useExecutionsStore, type Execution} from "../../../stores/executions"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import {routedPinia} from "../../../../tests/unit/memoryRouter"

vi.mock("@kestra-io/kestra-sdk/outputs", () => ({
    taskOutputsInformation: vi.fn().mockResolvedValue([]),
    taskRunOutputs: vi.fn().mockResolvedValue({}),
    executionOutputs: vi.fn().mockResolvedValue({}),
}))

const globalConfig = {
    stubs: {
        KsEditor: true,
        KsNoData: true,
        KsSplitter: {template: "<div><slot /></div>"},
        KsSplitterPanel: {template: "<div><slot /></div>"},
        ExpressionDebugger: true,
    },
}

function mountWithContext(context: Record<string, unknown>) {
    useExecutionsStore().execution = {id: "run", namespace: "company", flowId: "flow", flowRevision: 1, state: {current: "SUCCESS"}} as unknown as Execution
    return i18nMount(ExecutionVariableExplorer, {props: {context}, global: globalConfig})
}

function sections(wrapper: ReturnType<typeof mountWithContext>) {
    return wrapper.findComponent({name: "SidebarList"}).props("sections") as ExplorerSection[]
}

describe("ExecutionVariableExplorer fed a rendered context", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
        vi.clearAllMocks()
    })

    test("lists one section per context root with the Pebble path of each entry", async () => {
        const wrapper = mountWithContext({
            tasks: {extract: {state: "SUCCESS"}},
            outputs: {extract: {value: "rows"}, "my-stats": {values: {count: 42}}},
            flow: {revision: 3},
            inputs: {customer: "acme"},
        })
        await flushPromises()

        expect(sections(wrapper).map((section) => section.key)).toEqual(["inputs", "outputs", "flow", "tasks"])
        expect(sections(wrapper).flatMap((section) => section.items.map((item) => item.expression)))
            .toEqual(["inputs.customer", "outputs.extract", "outputs[\"my-stats\"]", "flow.revision", "tasks.extract"])
        expect(OutputsAPI.taskOutputsInformation).not.toHaveBeenCalled()
        expect(OutputsAPI.executionOutputs).not.toHaveBeenCalled()
    })

    test("shows the new value of the selected entry when the context is rendered again, and drops it once it is gone", async () => {
        const wrapper = mountWithContext({outputs: {extract: {rows: 1, uri: "kestra:///a.csv"}}})
        await flushPromises()
        await wrapper.findComponent({name: "SidebarList"}).vm.$emit("select", sections(wrapper)[0].items[0])
        await flushPromises()

        await wrapper.setProps({context: {outputs: {extract: {rows: 2, uri: "kestra:///b.csv"}}}})
        await flushPromises()
        expect(wrapper.findComponent({name: "KsJsonTree"}).props("value")).toEqual({rows: 2, uri: "kestra:///b.csv"})

        await wrapper.setProps({context: {outputs: {}}})
        await flushPromises()
        expect(wrapper.findComponent({name: "KsJsonTree"}).exists()).toBe(false)
    })
})
