import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, spyOn, userEvent, waitFor, within} from "storybook/test"
import PlaygroundInputsDialog from "./PlaygroundInputsDialog.vue"
import {useFlowStore, type Flow} from "../../../stores/flow"
import {usePlaygroundStore} from "../../../stores/playground"
import {ReuseMode} from "../../../stores/playgroundReuse"
import type {Execution} from "../../../stores/executions"
import {mockStoryApiRoutes} from "../../../../.storybook/apiMock"

const flow = {
    id: "etl",
    namespace: "company.team",
    revision: 4,
    disabled: false,
    deleted: false,
    inputs: [{id: "rows", type: "INT", defaults: 3}],
    tasks: [],
} as unknown as Flow

const failed = {
    id: "3fRt9BqLx2", namespace: flow.namespace, flowId: flow.id, flowRevision: 4,
    inputs: {rows: 7},
    state: {current: "FAILED", startDate: "2026-11-30T11:29:00Z", histories: []},
    taskRunList: [],
} as unknown as Execution

const meta: Meta<typeof PlaygroundInputsDialog> = {
    title: "Components/Flows/Playground/PlaygroundInputsDialog",
    component: PlaygroundInputsDialog,
    render: () => ({
        components: {PlaygroundInputsDialog},
        setup() {
            useFlowStore().flow = flow
            const playgroundStore = usePlaygroundStore()
            playgroundStore.reuseMode = ReuseMode.NONE
            playgroundStore.reuseExecution = undefined
            playgroundStore.inputsOverride = undefined
            playgroundStore.inputsDialog = undefined
            mockStoryApiRoutes({
                "POST /executions/company.team/etl/validate": {
                    id: flow.id,
                    namespace: flow.namespace,
                    inputs: [{input: flow.inputs![0], value: 3, enabled: true, errors: []}],
                    checks: [],
                },
            })
            return {}
        },
        template: "<PlaygroundInputsDialog />",
    }),
}

export default meta
type Story = StoryObj<typeof meta>

const body = () => within(document.body)

async function typeRows(value: string) {
    await waitFor(() => expect(body().getByRole("button", {name: /Execute|Save/})).toBeEnabled())
    const rows = body().getByRole("spinbutton")
    await userEvent.clear(rows)
    await userEvent.type(rows, value)
    await userEvent.tab()
}

export const SaveEditedInputs: Story = {
    async play() {
        const playgroundStore = usePlaygroundStore()
        playgroundStore.inputsDialog = {}

        await typeRows("9")
        await userEvent.click(body().getByRole("button", {name: "Save"}))

        await waitFor(() => expect(playgroundStore.inputsDialog).toBeUndefined())
        expect(playgroundStore.inputsOverride).toEqual({rows: 9})
    },
}

export const ExecuteFirstRun: Story = {
    async play() {
        const playgroundStore = usePlaygroundStore()
        const run = spyOn(playgroundStore, "runUntilTask").mockResolvedValue(undefined)
        playgroundStore.inputsDialog = {run: {taskId: "extract", runDownstreamTasks: false}}

        await waitFor(() => expect(body().getByRole("button", {name: "Execute"})).toBeEnabled())
        await userEvent.click(body().getByRole("button", {name: "Execute"}))

        await waitFor(() => expect(run).toHaveBeenCalledWith("extract", false, {rows: 3}))
        expect(playgroundStore.inputsOverride).toBeUndefined()
        run.mockRestore()
    },
}

export const RequiredInputLeftEmpty: Story = {
    async play() {
        const playgroundStore = usePlaygroundStore()
        const run = spyOn(playgroundStore, "runUntilTask").mockResolvedValue(undefined)
        playgroundStore.inputsDialog = {run: {runDownstreamTasks: false}}

        await waitFor(() => expect(body().getByRole("button", {name: "Execute"})).toBeEnabled())
        const rows = body().getByRole("spinbutton")
        await userEvent.clear(rows)
        await userEvent.tab()
        await userEvent.click(body().getByRole("button", {name: "Execute"}))

        await body().findByText("rows is required")
        expect(run).not.toHaveBeenCalled()
        expect(playgroundStore.inputsDialog).toBeDefined()
        run.mockRestore()
    },
}

export const RefusedRunKeepsTheValues: Story = {
    async play() {
        const playgroundStore = usePlaygroundStore()
        const run = spyOn(playgroundStore, "runUntilTask").mockRejectedValue({response: {status: 422}})
        playgroundStore.inputsDialog = {run: {runDownstreamTasks: false}}

        await typeRows("9")
        await userEvent.click(body().getByRole("button", {name: "Execute"}))

        await waitFor(() => expect(run).toHaveBeenCalled())
        expect(playgroundStore.inputsDialog).toEqual({run: {runDownstreamTasks: false}})
        expect(body().getByRole("spinbutton")).toHaveValue(9)
        run.mockRestore()
    },
}

export const EditingAReusedExecution: Story = {
    async play() {
        const playgroundStore = usePlaygroundStore()
        playgroundStore.reuseExecution = failed
        playgroundStore.reuseMode = ReuseMode.EXECUTION
        playgroundStore.inputsDialog = {}

        await waitFor(() => expect(body().getByRole("spinbutton")).toHaveValue(7))
        expect(document.querySelector("[data-test='playground-inputs-edited']")).toBeNull()

        await typeRows("8")

        await waitFor(() => expect(document.querySelector("[data-test='playground-inputs-edited']")).not.toBeNull())
    },
}
