import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {defineComponent, type VNode} from "vue"
import type {StateType} from "@kestra-io/kestra-sdk"

const resubmit = vi.hoisted(() => vi.fn())
const confirm = vi.hoisted(() => vi.fn())
const success = vi.hoisted(() => vi.fn())
const isAllowed = vi.hoisted(() => vi.fn())

vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({
        resubmit,
    }),
}))

vi.mock("../../utils/toast", () => ({
    useToast: () => ({confirm, success}),
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed}}),
}))

import Resubmit from "./Resubmit.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"
import type {Execution} from "../../stores/executions"
import type {ExecutionTaskRun} from "./executionTaskRun"

function mountResubmit(executionState: StateType, taskRunState: StateType) {
    return i18nMount(Resubmit, {
        messages: {
            resubmit: "Re-submit",
            "resubmit confirm": "Re-submit {task} in {id}? Duplicate warning.",
            "resubmit done": "Task run has been re-submitted",
        },
        props: {
            labeled: true,
            execution: {
                id: "exec-1",
                namespace: "company.team",
                state: {current: executionState, histories: []},
            } as unknown as Execution,
            taskRun: {
                id: "tr-1",
                taskId: "my-task",
                state: {current: taskRunState, histories: []},
            } as unknown as ExecutionTaskRun,
        },
    })
}

describe("Resubmit", () => {
    beforeEach(() => {
        resubmit.mockReset().mockResolvedValue({})
        confirm.mockReset()
        success.mockReset()
        isAllowed.mockReset().mockReturnValue(true)
    })

    it("enables resubmit when execution is not terminated and taskRun is SUBMITTED", () => {
        expect((mountResubmit("RUNNING", "SUBMITTED").get("[data-test='task-run-resubmit']").element as HTMLButtonElement).disabled).toBe(false)
        expect((mountResubmit("RUNNING", "RUNNING").get("[data-test='task-run-resubmit']").element as HTMLButtonElement).disabled).toBe(true)
        expect((mountResubmit("SUCCESS", "SUBMITTED").get("[data-test='task-run-resubmit']").element as HTMLButtonElement).disabled).toBe(true)
    })

    it("disables resubmit when user lacks execution update permission", () => {
        isAllowed.mockReturnValue(false)
        const wrapper = mountResubmit("RUNNING", "SUBMITTED")
        expect((wrapper.get("[data-test='task-run-resubmit']").element as HTMLButtonElement).disabled).toBe(true)
    })

    it("shows duplicate execution warning confirmation and resubmits only after confirmation", async () => {
        const wrapper = mountResubmit("RUNNING", "SUBMITTED")

        await wrapper.get("[data-test='task-run-resubmit']").trigger("click")

        expect(confirm).toHaveBeenCalledTimes(1)
        expect(resubmit).not.toHaveBeenCalled()

        const message = i18nMount(defineComponent({render: confirm.mock.calls[0][0] as () => VNode}), {
            messages: {"resubmit confirm": "Re-submit {task} in {id}? Duplicate warning."},
        })
        expect(message.text()).toBe("Re-submit my-task in exec-1? Duplicate warning.")

        await confirm.mock.calls[0][1]()
        await flushPromises()

        expect(resubmit).toHaveBeenCalledWith({executionId: "exec-1", taskRunId: "tr-1"})
        expect(wrapper.emitted("follow")).toHaveLength(1)
        expect(success).toHaveBeenCalledWith("Task run has been re-submitted")
    })
})
