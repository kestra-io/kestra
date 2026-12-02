import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import {vueRouter} from "storybook-vue3-router"
import PlaygroundFlowTriggers from "./PlaygroundFlowTriggers.vue"
import {mockStoryApiRoutes} from "../../../../.storybook/apiMock"
import type {Execution} from "../../../stores/executions"
import type {FlowTriggerPreview} from "../../../composables/playground/usePlaygroundFlowTriggers"

function run(state: Execution["state"]["current"]): Execution {
    return {
        id: "run-1",
        namespace: "company.sales",
        flowId: "daily_report",
        flowRevision: 3,
        kind: "PLAYGROUND",
        state: {current: state, histories: []},
    }
}

const ended: FlowTriggerPreview = {
    evaluated: true,
    listeners: 6,
    flows: [
        {
            namespace: "company.finance",
            flowId: "daily_invoice",
            triggerId: "after_daily_report",
            outcome: "WOULD_START",
            waitsFor: [],
            inputs: [
                {id: "date", type: "STRING", value: "2026-11-30", source: "TRIGGER", expression: "{{ trigger.outputs.date }}"},
                {id: "report", type: "FILE", value: "kestra:///company/sales/daily_report/executions/run-1/report.pdf", source: "TRIGGER", expression: "{{ trigger.outputs.report }}"},
                {id: "region", type: "STRING", value: "emea", source: "DEFAULT"},
                {id: "api_token", type: "SECRET", source: "DEFAULT"},
                {id: "webhook", type: "STRING", source: "DEFAULT", expression: "{{ kv('webhook') }}"},
                {id: "comment", type: "STRING", source: "NONE"},
            ],
        },
        {namespace: "company.sales", flowId: "weekly_rollup", triggerId: "on_report", outcome: "WOULD_START", waitsFor: [], inputs: []},
        {
            namespace: "company.ops",
            flowId: "archive_exports",
            triggerId: "after_exports",
            outcome: "MAY_START",
            uncertainty: "OTHER_FLOWS",
            waitsFor: [{namespace: "company.sales", flowId: "refunds_export"}],
            inputs: [{id: "day", source: "TRIGGER", expression: "{{ trigger.outputs.date }}"}],
        },
        {namespace: "company.ops", flowId: "nightly_cleanup", triggerId: "when_enabled", outcome: "MAY_START", uncertainty: "CONDITION", waitsFor: [], inputs: []},
        {
            namespace: "company.crm",
            flowId: "sync_customers",
            triggerId: "on_report_done",
            outcome: "WOULD_FAIL",
            waitsFor: [],
            inputs: [
                {id: "total", type: "INT", source: "TRIGGER", expression: "{{ trigger.outputs.total }}", error: "Unable to find `total` used in the expression `{{ trigger.outputs.total }}` at line 1"},
                {id: "segment", type: "STRING", value: "retail", source: "DEFAULT"},
            ],
        },
    ],
}

const meta: Meta<typeof PlaygroundFlowTriggers> = {
    title: "Components/Flows/Playground/PlaygroundFlowTriggers",
    component: PlaygroundFlowTriggers,
    args: {execution: run("SUCCESS")},
    decorators: [
        vueRouter([
            {path: "/", name: "home", component: {template: "<div />"}},
            {path: "/flows/edit/:namespace/:id", name: "flows/update/edit", component: {template: "<div />"}},
            {path: "/flows/edit/:namespace/:id/dependencies", name: "flows/update/dependencies", component: {template: "<div />"}},
        ]),
        () => ({template: "<div style='max-width: 36rem'><story /></div>"}),
    ],
    beforeEach() {
        mockStoryApiRoutes({"GET /executions/run-1/flow-triggers": ended})
    },
}

export default meta
type Story = StoryObj<typeof meta>

export const Ended: Story = {
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(await canvas.findByText("Would start 2 flows")).toBeVisible()
        await expect(canvas.getByText("2 may start")).toBeVisible()
        await expect(canvas.getByText("1 would fail to start")).toBeVisible()
        await expect(canvas.getByText("1 more flow listens for another result.", {exact: false})).toBeVisible()
        await waitFor(() => expect(canvas.getByText(/Unable to find `total`/)).toBeVisible())
        await expect(canvas.queryByText("2026-11-30")).not.toBeVisible()
        const conditional = canvasElement.querySelector<HTMLElement>("[data-test='playground-flow-trigger-nightly_cleanup']")!
        await userEvent.click(within(conditional).getByRole("button"))
        await expect(await canvas.findByText("Whether it starts depends on a condition this preview does not evaluate.")).toBeVisible()
    },
}

export const StoppedBeforeTheEnd: Story = {
    args: {execution: run("BREAKPOINT")},
    beforeEach() {
        mockStoryApiRoutes({"GET /executions/run-1/flow-triggers": {evaluated: false, listeners: 3, flows: []}})
    },
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(await canvas.findByText("3 flows listen to this flow")).toBeVisible()
        await expect(canvas.getByRole("button", {name: "Run whole flow"})).toBeVisible()
        await expect(canvas.queryByText("Not started")).toBeNull()
    },
}

export const NoneWouldStart: Story = {
    args: {execution: run("FAILED")},
    beforeEach() {
        mockStoryApiRoutes({"GET /executions/run-1/flow-triggers": {evaluated: true, listeners: 2, flows: []}})
    },
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(await canvas.findByText("No flow would start")).toBeVisible()
        await expect(canvas.getByText("2 more flows listen for another result.", {exact: false})).toBeVisible()
    },
}

export const NoListener: Story = {
    beforeEach() {
        mockStoryApiRoutes({"GET /executions/run-1/flow-triggers": {evaluated: true, listeners: 0, flows: []}})
    },
    async play({canvasElement}) {
        await new Promise(resolve => setTimeout(resolve, 200))
        await expect(canvasElement.querySelector("[data-test='playground-flow-triggers']")).toBeNull()
    },
}

export const Killed: Story = {
    args: {execution: run("KILLED")},
    async play({canvasElement}) {
        await new Promise(resolve => setTimeout(resolve, 200))
        await expect(canvasElement.querySelector("[data-test='playground-flow-triggers']")).toBeNull()
    },
}

export const Unavailable: Story = {
    beforeEach() {
        mockStoryApiRoutes({"GET /executions/run-1/flow-triggers": () => { throw new Error("unavailable") }})
    },
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(await canvas.findByText("Could not check which flows a normal execution would start.")).toBeVisible()
        await expect(canvas.getByRole("button", {name: "Retry"})).toBeVisible()
    },
}
