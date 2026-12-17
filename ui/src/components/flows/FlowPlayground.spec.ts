import {reactive} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"
import {i18nMount} from "../../../tests/unit/i18nMount"

const store = reactive({
    available: true,
    readyToStart: true,
    latestExecution: undefined,
    executions: [],
    showInputPrompt: false,
    runUntilTask: vi.fn(),
    clearExecutions: vi.fn(),
})

vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => store}))
vi.mock("../../stores/executions", () => ({useExecutionsStore: () => ({execution: undefined, closeSSE: vi.fn(), followExecution: vi.fn()})}))

import FlowPlayground from "./FlowPlayground.vue"

const stubs = ["Gantt", "Logs", "ExecutionVariableExplorer", "ExecutionMetric", "PlaygroundLog", "Kill", "FlowRun", "FlowRunActions"]

describe("FlowPlayground", () => {
    beforeEach(() => {
        vi.clearAllMocks()
        store.available = true
        store.readyToStart = true
    })

    it("runs every task from the Run all tasks button", async () => {
        const wrapper = i18nMount(FlowPlayground, {global: {stubs}})

        await wrapper.get("[data-test=playground-run-all]").trigger("click")

        expect(store.runUntilTask).toHaveBeenCalledWith()
    })

    it.each([
        ["a run is in progress", () => store.readyToStart = false],
        ["the playground is unavailable", () => store.available = false],
    ])("disables Run all tasks while %s", (_, arrange) => {
        arrange()

        const wrapper = i18nMount(FlowPlayground, {global: {stubs}})

        expect(wrapper.get("[data-test=playground-run-all]").attributes("disabled")).toBeDefined()
    })
})
