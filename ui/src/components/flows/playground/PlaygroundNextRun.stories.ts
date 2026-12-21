import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import PlaygroundNextRun from "./PlaygroundNextRun.vue"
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

const meta: Meta<typeof PlaygroundNextRun> = {
    title: "Components/Flows/Playground/PlaygroundNextRun",
    component: PlaygroundNextRun,
    render: () => ({
        components: {PlaygroundNextRun},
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
                "GET /executions/search": {results: [], total: 0},
            })
            return {}
        },
        template: "<PlaygroundNextRun />",
    }),
}

export default meta
type Story = StoryObj<typeof meta>

const summary = (root: HTMLElement) => root.querySelector<HTMLElement>("[data-test='playground-next-run-summary']")

const reuseSelect = (root: HTMLElement) => root.querySelector<HTMLElement>("[data-test='playground-reuse-mode']")

export const Collapsed: Story = {
    async play({canvasElement}) {
        const parts = [...summary(canvasElement)!.children].map(part => part.textContent?.trim())
        expect(parts).toEqual(["revision 4", "rows = 3", "no reuse"])
        expect(reuseSelect(canvasElement)).toBeNull()
    },
}

export const ChangeThenSet: Story = {
    async play({canvasElement}) {
        const canvas = within(canvasElement)

        await userEvent.click(canvas.getByRole("button", {name: "Change"}))
        await waitFor(() => expect(reuseSelect(canvasElement)).toBeVisible())

        const centre = (element: Element) => {
            const box = element.getBoundingClientRect()
            return Math.round(box.top + box.height / 2)
        }
        const set = canvas.getByRole("button", {name: "Set"})
        expect(centre(set)).toBe(centre(reuseSelect(canvasElement)!))
        expect(canvas.queryByRole("spinbutton")).toBeNull()

        await userEvent.click(set)
        await waitFor(() => expect(reuseSelect(canvasElement)).toBeNull())
        expect(canvas.getByRole("button", {name: "Change"})).toBeVisible()
    },
}

export const EditInputs: Story = {
    async play({canvasElement}) {
        const canvas = within(canvasElement)

        await userEvent.click(canvas.getByRole("button", {name: "Edit inputs"}))

        await waitFor(() => expect(usePlaygroundStore().inputsDialog).toEqual({}))
    },
}

export const ReusingAnExecution: Story = {
    async play({canvasElement}) {
        const playgroundStore = usePlaygroundStore()
        playgroundStore.reuseExecution = failed
        playgroundStore.reuseMode = ReuseMode.EXECUTION

        await waitFor(() => expect(summary(canvasElement)).toHaveTextContent("rows = 7"))
        expect(summary(canvasElement)).toHaveTextContent("reuses execution 3fRt9BqL (FAILED)")
    },
}
