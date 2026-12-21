import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import PlaygroundReuseSource from "./PlaygroundReuseSource.vue"
import {useFlowStore, type Flow} from "../../../stores/flow"
import {usePlaygroundStore} from "../../../stores/playground"
import {ReuseMode} from "../../../stores/playgroundReuse"
import {mockStoryApiRoutes} from "../../../../.storybook/apiMock"

const flow = {
    id: "etl",
    namespace: "company.team",
    revision: 3,
    disabled: false,
    draft: true,
    deleted: false,
    inputs: [],
    labels: [],
    variables: {table: "orders"},
    tasks: [],
} as unknown as Flow

const taskRun = (id: string, taskId: string, current: string) =>
    ({id, taskId, state: {current, startDate: "2026-11-30T11:29:00Z", histories: []}})

const failed = {
    id: "3fRt9BqLx2", namespace: flow.namespace, flowId: flow.id, flowRevision: 2,
    state: {current: "FAILED", startDate: "2026-11-30T11:29:00Z", histories: []},
    taskRunList: [taskRun("tr-1", "extract", "SUCCESS"), taskRun("tr-2", "assert", "FAILED")],
}
const running = {
    id: "7hYp2LmQa1", namespace: flow.namespace, flowId: flow.id, flowRevision: 3,
    state: {current: "RUNNING", startDate: "2026-11-30T11:40:00Z", histories: []},
    taskRunList: [taskRun("tr-3", "extract", "RUNNING")],
}
const olderRevision = {
    id: "9kWe4NvRt0", namespace: flow.namespace, flowId: flow.id, flowRevision: 1,
    state: {current: "SUCCESS", startDate: "2026-11-29T08:00:00Z", histories: []},
    taskRunList: [taskRun("tr-4", "extract", "SUCCESS")],
}

const renderWith = (listed: typeof failed[]) => () => ({
        components: {PlaygroundReuseSource},
        setup() {
            useFlowStore().flow = flow
            usePlaygroundStore().reuseMode = ReuseMode.NONE
            usePlaygroundStore().reuseExecution = undefined
            const light = (execution: typeof failed) => ({...execution, taskRunList: undefined})
            mockStoryApiRoutes({
                "GET /executions/search": {results: listed.map(light), total: listed.length},
                [`GET /executions/${failed.id}`]: failed,
                [`GET /executions/${running.id}`]: running,
                [`GET /executions/${olderRevision.id}`]: olderRevision,
                "GET /flows/company.team/etl": ({query}: {query: URLSearchParams}) =>
                    query.get("revision") === "1" ? {...flow, revision: 1, variables: {table: "customers"}} : flow,
                "GET /flows/company.team/etl/graph": {nodes: [], edges: [], clusters: []},
            })
            return {}
        },
        template: "<PlaygroundReuseSource />",
})

const meta: Meta<typeof PlaygroundReuseSource> = {
    title: "Components/Flows/Playground/PlaygroundReuseSource",
    component: PlaygroundReuseSource,
    render: renderWith([running, failed, olderRevision]),
}

export default meta
type Story = StoryObj<typeof meta>

const byTest = (root: ParentNode, id: string) => root.querySelector<HTMLElement>(`[data-test='${id}']`)

const openSelect = async (canvasElement: HTMLElement) => {
    await userEvent.click(within(canvasElement).getByRole("combobox"))
    return within(canvasElement.ownerDocument.body)
}

export const PickARecentExecution: Story = {
    async play({canvasElement}) {
        const body = await openSelect(canvasElement)

        // Only the reusable execution is offered: one is still running, the other ran with other variables.
        const recent = await body.findByRole("option", {name: /Execution 3fRt9BqL, FAILED at assert/})
        expect(body.queryByRole("option", {name: /7hYp2LmQ/})).toBeNull()
        expect(body.queryByRole("option", {name: /9kWe4NvR/})).toBeNull()

        await userEvent.click(recent)

        await waitFor(() => expect(usePlaygroundStore().reuseExecution?.id).toBe(failed.id))
        expect(usePlaygroundStore().reuseMode).toBe(ReuseMode.EXECUTION)
    },
}

export const BrowseAllExecutions: Story = {
    async play({canvasElement}) {
        const body = await openSelect(canvasElement)
        await userEvent.click(await body.findByRole("option", {name: "Browse all executions..."}))

        await waitFor(() => expect(byTest(canvasElement.ownerDocument.body, "playground-reuse-picker")).not.toBeNull())
        const picker = byTest(canvasElement.ownerDocument.body, "playground-reuse-picker")!
        const rows = () => [...picker.querySelectorAll("tbody tr")]
        await waitFor(() => expect(rows()).toHaveLength(3))
        await waitFor(() => expect(byTest(rows()[0], "playground-reuse-blocker")).toHaveTextContent("has not ended"))
        expect(byTest(rows()[0], "playground-reuse-use")).toBeDisabled()
        expect(byTest(rows()[2], "playground-reuse-blocker")).toHaveTextContent("variables of the flow changed")
        expect(byTest(rows()[1], "playground-reuse-blocker")).toBeNull()
        expect(rows().map(row => row.classList.contains("disabled"))).toEqual([true, false, true])
        expect(byTest(canvasElement.ownerDocument.body, "playground-reuse-none-reusable")).toBeNull()

        await userEvent.hover(byTest(rows()[0], "playground-reuse-use")!)
        expect(await within(canvasElement.ownerDocument.body).findByRole("tooltip")).toHaveTextContent("has not ended")

        await userEvent.click(byTest(rows()[1], "playground-reuse-use")!)

        await waitFor(() => expect(usePlaygroundStore().reuseExecution?.id).toBe(failed.id))
        expect(usePlaygroundStore().reuseMode).toBe(ReuseMode.EXECUTION)
    },
}

export const NoReusableExecution: Story = {
    render: renderWith([running, olderRevision]),
    async play({canvasElement}) {
        usePlaygroundStore().reuseMode = ReuseMode.LAST_RUN
        const body = await openSelect(canvasElement)
        await userEvent.click(await body.findByRole("option", {name: "Browse all executions..."}))

        const alert = await waitFor(() => {
            const found = byTest(canvasElement.ownerDocument.body, "playground-reuse-none-reusable")
            expect(found).not.toBeNull()
            return found!
        })
        expect(alert).toHaveTextContent("None of the executions on this page can be reused.")

        await userEvent.click(byTest(alert, "playground-reuse-run-every-task")!)

        expect(usePlaygroundStore().reuseMode).toBe(ReuseMode.NONE)
        await waitFor(() => expect(byTest(canvasElement.ownerDocument.body, "playground-reuse-picker")).toBeNull())
    },
}

export const NoPreviousRun: Story = {
    async play({canvasElement}) {
        usePlaygroundStore().reuseMode = ReuseMode.LAST_RUN

        await waitFor(() => expect(byTest(canvasElement, "playground-reuse-no-last-run")).toHaveTextContent("every task runs"))
    },
}
