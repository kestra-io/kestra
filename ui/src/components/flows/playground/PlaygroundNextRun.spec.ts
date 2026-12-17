import {reactive} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"
import {i18nMount} from "../../../../tests/unit/i18nMount"

const store = reactive({
    available: true,
    readyToStart: true,
    latestExecution: undefined,
    runUntilTask: vi.fn(),
})

vi.mock("../../../stores/playground", () => ({usePlaygroundStore: () => store}))
vi.mock("../../../stores/flow", () => ({useFlowStore: () => ({flow: undefined})}))

import PlaygroundNextRun from "./PlaygroundNextRun.vue"

const stubs = ["PlaygroundReuseSource", "PlaygroundInputs"]

describe("PlaygroundNextRun", () => {
    beforeEach(() => {
        vi.clearAllMocks()
        store.available = true
        store.readyToStart = true
    })

    it("runs every task from the Run all tasks button", async () => {
        const wrapper = i18nMount(PlaygroundNextRun, {global: {stubs}})

        await wrapper.get("[data-test=playground-run-all]").trigger("click")

        expect(store.runUntilTask).toHaveBeenCalledWith()
    })

    it.each([
        ["a run is in progress", () => store.readyToStart = false],
        ["the playground is unavailable", () => store.available = false],
    ])("disables Run all tasks while %s", (_, arrange) => {
        arrange()

        const wrapper = i18nMount(PlaygroundNextRun, {global: {stubs}})

        expect(wrapper.get("[data-test=playground-run-all]").attributes("disabled")).toBeDefined()
    })
})
