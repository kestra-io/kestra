import {describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {defineComponent} from "vue"
import "../../utils/global"
import TaskRunLoopProgress from "./TaskRunLoopProgress.vue"

vi.mock("@kestra-io/design-system", () => ({
    State: {color: () => ({SUCCESS: "green", FAILED: "red"})},
}))

const KsProgressStub = defineComponent({
    name: "KsProgress",
    props: {percentage: {type: Number, default: undefined}},
    template: "<div data-test=\"progress\" :data-percentage=\"percentage\" />",
})

const KsButtonStub = defineComponent({
    name: "KsButton",
    props: {to: {type: Object, default: undefined}},
    template: "<button data-test=\"pill\"><slot /></button>",
})

function mountProgress(loopOutputsByTaskRunId: Record<string, any>, execution: {id: string; state?: {startDate?: string; endDate?: string}} = {id: "exec-1"}) {
    return mount(TaskRunLoopProgress, {
        props: {
            execution,
            currentTaskRunId: "taskrun-1",
            taskId: "loop",
            loopOutputsByTaskRunId,
        },
        global: {
            stubs: {KsProgress: KsProgressStub, KsButton: KsButtonStub},
        },
    })
}

describe("TaskRunLoopProgress", () => {
    it("should hide the progress bar instead of showing NaN% when outputs are not loaded yet", () => {
        const wrapper = mountProgress({})

        expect(wrapper.find("[data-test=progress]").exists()).toBe(false)
        expect(wrapper.text()).not.toContain("NaN")
    })

    it("should show the failed iteration alongside successes once outputs are loaded", () => {
        const wrapper = mountProgress({
            "taskrun-1": {
                iterationCount: 3,
                terminatedIterations: {SUCCESS: 1, FAILED: 1},
            },
        })

        const progress = wrapper.find("[data-test=progress]")
        expect(Number(progress.attributes("data-percentage"))).toBeCloseTo(200 / 3)

        const pills = wrapper.findAll("[data-test=pill]")
        expect(pills).toHaveLength(2)
        expect(pills[0].text()).toBe("1 Success")
        expect(pills[1].text()).toBe("1 Failed")
    })

    it("shouldBoundThePillLinkToTheWindowOfAFinishedParent", () => {
        const wrapper = mountProgress(
            {"taskrun-1": {iterationCount: 1, terminatedIterations: {FAILED: 1}}},
            {id: "exec-1", state: {startDate: "2026-10-05T08:00:00Z", endDate: "2026-10-05T08:03:00Z"}},
        )

        expect(wrapper.findComponent(KsButtonStub).props("to")).toMatchObject({
            name: "executions/list",
            query: {
                "filters[parentId][EQUALS]": "exec-1",
                "filters[state][IN]": "FAILED",
                "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-10-05T08:00:00.000Z",
                "filters[endDate][LESS_THAN_OR_EQUAL_TO]": "2026-10-05T08:03:00.000Z",
            },
        })
    })
})
