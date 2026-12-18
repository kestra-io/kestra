import {reactive} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"
import {i18nMount} from "../../../tests/unit/i18nMount"

const playgroundStore = reactive({
    latestExecution: undefined as {id: string} | undefined,
    executions: [] as {id: string}[],
    reuseBlocked: undefined,
    showInputPrompt: false,
    panelOpen: false,
})

const followExecution = vi.fn()

vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => playgroundStore}))
vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({
        execution: undefined,
        followExecution,
        closeSSE: vi.fn(),
        reusedTaskRunIdsOf: () => new Map(),
    }),
}))
vi.mock("../../stores/playgroundReuse", () => ({runSummary: () => ({state: "RUNNING", ran: 0, reused: 0})}))

import FlowPlayground from "./FlowPlayground.vue"

const stubs = {
    Gantt: true,
    Logs: true,
    ExecutionVariableExplorer: true,
    ExecutionMetric: true,
    PlaygroundContext: true,
    PlaygroundLog: true,
    PlaygroundFlowTriggers: true,
    PlaygroundNextRun: true,
    Kill: true,
    FlowRun: true,
    FlowRunActions: true,
}

const activeTab = (wrapper: ReturnType<typeof i18nMount>) =>
    wrapper.get("[data-test=flow-playground-active-tab].activeTab").attributes("data-value")

describe("FlowPlayground", () => {
    beforeEach(() => vi.clearAllMocks())

    it("goes back to the Gantt tab and follows the run when a new run starts, not when the same run updates", async () => {
        playgroundStore.latestExecution = {id: "first"}
        const wrapper = i18nMount(FlowPlayground, {global: {stubs}})
        await wrapper.get("[data-test=flow-playground-active-tab][data-value=outputs]").trigger("click")

        playgroundStore.latestExecution = {id: "first"}
        await wrapper.vm.$nextTick()
        expect(activeTab(wrapper)).toBe("outputs")
        expect(followExecution).not.toHaveBeenCalled()

        playgroundStore.latestExecution = {id: "second"}
        await wrapper.vm.$nextTick()
        expect(activeTab(wrapper)).toBe("gantt")
        expect(followExecution).toHaveBeenCalledOnce()
        expect(followExecution.mock.calls[0][0]).toEqual({id: "second"})
    })
})
