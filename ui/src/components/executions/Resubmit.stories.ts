import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import {Me, useAuthStore} from "override/stores/auth"
import {mockStoryApiRoutes, type ApiRouteContext} from "../../../.storybook/apiMock"
import Resubmit from "./Resubmit.vue"
import type {Execution} from "../../stores/executions"
import type {ExecutionTaskRun} from "./executionTaskRun"

function executionFor(state: string) {
    return {
        id: "exec-1",
        namespace: "company.team",
        state: {current: state, histories: []},
    } as unknown as Execution
}

function taskRunFor(state: string) {
    return {
        id: "tr-1",
        taskId: "my-task",
        state: {current: state, histories: []},
    } as unknown as ExecutionTaskRun
}

let resubmitCalls: {taskRunId: string | null}[] = []
let followEmitted = 0

const meta: Meta<typeof Resubmit> = {
    title: "executions/actions/Resubmit",
    component: Resubmit,
    beforeEach() {
        resubmitCalls = []
        followEmitted = 0
        mockStoryApiRoutes({
            "POST /executions/:executionId/actions/resubmit": ({query}: ApiRouteContext) => {
                resubmitCalls.push({taskRunId: query.get("taskRunId")})
                return executionFor("RUNNING")
            },
        })
    },
    decorators: [
        (story) => ({
            components: {story},
            setup() {
                useAuthStore().user = new Me()
            },
            template: "<story />",
        }),
    ],
}

export default meta
type Story = StoryObj<typeof Resubmit>

export const Submitted: Story = {
    args: {
        labeled: true,
        execution: executionFor("RUNNING"),
        taskRun: taskRunFor("SUBMITTED"),
    },
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeEnabled()
    },
}

export const KillingExecution: Story = {
    args: {
        labeled: true,
        execution: executionFor("KILLING"),
        taskRun: taskRunFor("SUBMITTED"),
    },
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeDisabled()
    },
}

export const TerminatedExecution: Story = {
    args: {
        labeled: true,
        execution: executionFor("SUCCESS"),
        taskRun: taskRunFor("SUBMITTED"),
    },
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeDisabled()
    },
}

export const TerminatedExecutionAfterExecution: Story = {
    args: {
        labeled: true,
        execution: executionFor("SUCCESS"),
        taskRun: taskRunFor("SUBMITTED"),
        flow: {
            afterExecution: [{id: "my-task", type: "io.kestra.plugin.core.log.Log"}],
        },
    },
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeEnabled()
    },
}

export const TerminatedExecutionOtherAfterExecution: Story = {
    args: {
        labeled: true,
        execution: executionFor("SUCCESS"),
        taskRun: taskRunFor("SUBMITTED"),
        flow: {
            afterExecution: [{id: "other-task", type: "io.kestra.plugin.core.log.Log"}],
        },
    },
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeDisabled()
    },
}

export const Unauthorized: Story = {
    render: () => ({
        components: {Resubmit},
        setup() {
            const authStore = useAuthStore()
            authStore.user = Object.assign(new Me(), {isAllowed: () => false})
            return {
                execution: executionFor("RUNNING"),
                taskRun: taskRunFor("SUBMITTED"),
            }
        },
        template: "<Resubmit labeled :execution=\"execution\" :taskRun=\"taskRun\" />",
    }),
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await expect(button).toBeDisabled()
    },
}

export const ConfirmAndResubmit: Story = {
    render: () => ({
        components: {Resubmit},
        setup() {
            return {
                execution: executionFor("RUNNING"),
                taskRun: taskRunFor("SUBMITTED"),
                onFollow() {
                    followEmitted++
                },
            }
        },
        template: "<Resubmit labeled :execution=\"execution\" :taskRun=\"taskRun\" @follow=\"onFollow\" />",
    }),
    async play({canvasElement}) {
        const button = within(canvasElement).getByRole("button", {name: /Re-submit/i})
        await userEvent.click(button)
        await expect(button).toBeDisabled()
        await userEvent.click(button)

        const body = within(document.body)
        await waitFor(() => expect(body.getByText(/duplicate task execution if the already submitted task is still in the Worker queue/i)).toBeVisible())
        await expect(resubmitCalls).toHaveLength(0)

        await userEvent.click(body.getByRole("button", {name: /^OK$/i}))

        await waitFor(() => expect(resubmitCalls).toEqual([{taskRunId: "tr-1"}]))
        await expect(followEmitted).toBe(1)
        await waitFor(() => expect(body.getByText(/Task run has been re-submitted/i)).toBeVisible())
    },
}
