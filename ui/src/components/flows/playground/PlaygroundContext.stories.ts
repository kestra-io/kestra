import {vueRouter} from "storybook-vue3-router"
import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"

import {mockStoryApiRoutes} from "../../../../.storybook/apiMock"
import {useExecutionsStore, type Execution} from "../../../stores/executions"
import PlaygroundContext from "./PlaygroundContext.vue"

const EXECUTION = {
    id: "replay-exec-id",
    flowId: "context_demo",
    namespace: "company.team",
    flowRevision: 2,
    state: {current: "SUCCESS" as const, histories: [], startDate: "2026-01-01T00:00:00Z", duration: "PT1S"},
    taskRunList: [],
}

const CONTEXT = {
    outputs: {
        extract: {value: "rows for acme"},
        "my-stats": {values: {count: 42, nested: {ok: true, tags: ["a", "b"]}}},
        load: {},
    },
    execution: {id: EXECUTION.id, state: "SUCCESS", attemptNumber: 2, startDate: "2026-01-01T00:00:00Z", originalId: "first-exec-id"},
    flow: {id: "context_demo", namespace: "company.team", revision: 2, tenantId: "main"},
    inputs: {customer: "acme", retries: 3},
    vars: {region: "eu-west-1", api_url: "https://api.example.com/{{ inputs.customer }}"},
    labels: {team: "data", system: {correlationId: "first-exec-id"}},
    tasks: {extract: {state: "SUCCESS"}, "my-stats": {state: "SUCCESS"}, load: {state: "SUCCESS"}},
    kestra: {},
    globals: {},
    envs: {},
}

const EVAL_ROUTE = `POST /executions/${EXECUTION.id}/actions/eval`

const meta: Meta<typeof PlaygroundContext> = {
    title: "Components/Flows/Playground/PlaygroundContext",
    component: PlaygroundContext,
    parameters: {layout: "fullscreen"},
    decorators: [
        () => ({
            setup() {
                useExecutionsStore().execution = EXECUTION as Execution
            },
            template: "<div style='height:600px'><story /></div>",
        }),
        vueRouter([{path: "/", name: "home", component: {template: "<div/>"}}]),
    ],
}

export default meta
type Story = StoryObj<typeof meta>;

/**
 * The rendered context is one tree, its roots collapsed, and the outputs of the task runs a replay
 * reused are listed with the ones it produced. Each row offers a copy of its expression and its value.
 */
export const Default: Story = {
    beforeEach() {
        mockStoryApiRoutes({
            [EVAL_ROUTE]: () => ({result: JSON.stringify(CONTEXT)}),
        })
    },
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        const outputs = await canvas.findByText("\"outputs\"", undefined, {timeout: 5000})
        for (const root of ["inputs", "vars", "labels", "execution", "flow", "tasks"]) {
            expect(canvas.getByText(`"${root}"`)).toBeTruthy()
        }
        expect(canvas.queryByText("\"extract\"")).toBeNull()
        expect(canvasElement.querySelector("[data-test=expression-debugger-debug]")).toBeNull()

        await userEvent.click(within(outputs.parentElement!).getByRole("button", {name: "Expand"}))
        for (const task of ["extract", "load", "my-stats"]) {
            await waitFor(() => expect(canvas.getByText(`"${task}"`)).toBeTruthy(), {timeout: 3000})
        }

        const row = canvas.getByText("\"extract\"").closest<HTMLElement>("[data-test=ks-json-tree-row]")!
        expect(within(row).getByRole("button", {name: "Copy pebble expression"})).toBeTruthy()
        expect(within(row).getByRole("button", {name: "Copy value"})).toBeTruthy()
    },
}

/**
 * The evaluation failed: the error is shown in place of the context, and Retry loads it.
 */
export const EvaluationError: Story = {
    beforeEach() {
        let attempts = 0
        mockStoryApiRoutes({
            [EVAL_ROUTE]: () => attempts++ === 0
                ? {error: "Unable to find `secret` used in the expression `{{ printContext() }}` at line 1"}
                : {result: JSON.stringify(CONTEXT)},
        })
    },
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        await waitFor(() => expect(canvas.getByText(/Unable to find `secret`/)).toBeTruthy(), {timeout: 5000})
        expect(canvas.queryByText("\"outputs\"")).toBeNull()

        await userEvent.click(canvasElement.querySelector<HTMLElement>("[data-test=playground-context-retry]")!)
        await waitFor(() => expect(canvas.getByText("\"outputs\"")).toBeTruthy(), {timeout: 5000})
    },
}
