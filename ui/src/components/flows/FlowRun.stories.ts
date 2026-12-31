import {ref} from "vue"
import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import {KsDialog} from "@kestra-io/design-system"
import PlayBoxMultiple from "vue-material-design-icons/PlayBoxMultiple.vue"
import FlowRun from "./FlowRun.vue"
import {useExecutionsStore, type InputMetaData} from "../../stores/executions"
import {useMiscStore} from "override/stores/misc"
import {flattenInputs} from "../../utils/inputs"
import {mockStoryApiRoutes} from "../../../.storybook/apiMock"

const inputs = [
    {id: "env", type: "FORM", displayName: "Environment", inputs: [{id: "region", type: "STRING", defaults: "eu-west-1"}]},
    {id: "top", type: "STRING", defaults: "hello"},
] satisfies InputMetaData[]

const meta: Meta<typeof FlowRun> = {
    title: "Components/Flows/FlowRun",
    component: FlowRun,
    render: () => ({
        components: {FlowRun, KsDialog},
        setup() {
            const store = useExecutionsStore()
            store.flow = {
                id: "replay_form_silent",
                namespace: "company.bughunt",
                disabled: false,
                draft: false,
                deleted: false,
                inputs,
                tasks: [],
                triggers: [{id: "webhook", type: "io.kestra.plugin.core.trigger.Webhook"}],
            }
            store.execution = {
                id: "previous",
                namespace: store.flow.namespace,
                flowId: store.flow.id,
                flowRevision: 1,
                state: {current: "SUCCESS", histories: []},
                inputs: {env: {region: "us-east-2"}, top: "custom"},
            }
            mockStoryApiRoutes({
                "GET /flows/company.bughunt/replay_form_silent": store.flow,
                "POST /flows/validate": [],
                "POST /executions/company.bughunt/replay_form_silent/validate": {
                    inputs: flattenInputs(inputs).map(input => ({
                        input,
                        enabled: true,
                        errors: [],
                        isDefault: false,
                    })),
                },
            })
            return {open: ref(true), PlayBoxMultiple}
        },
        template: `<KsDialog v-model="open" :title="$t('replay execution title')">
            <FlowRun autoPrefill buttonText="replay" :buttonIcon="PlayBoxMultiple" buttonTestId="replay-dialog-button" />
        </KsDialog>`,
    }),
}

export default meta
type Story = StoryObj<typeof meta>

async function reviewInputs(body: ReturnType<typeof within>) {
    await body.findByTestId("input-form-env.region", {}, {timeout: 15000})
    await userEvent.click(body.getByRole("button", {name: "Next"}))
    await body.findByTestId("input-form-top")
    await userEvent.click(body.getByRole("button", {name: "Next"}))
    await body.findByTestId("inputs-wizard-recap")
}

export const ReplayReview: Story = {
    async play({canvasElement}) {
        const body = within(canvasElement.ownerDocument.body)
        await reviewInputs(body)
        await waitFor(() => {
            const back = body.getByRole("button", {name: "Back"}).getBoundingClientRect()
            const prefill = body.getByRole("button", {name: "Prefill"}).getBoundingClientRect()
            const replay = body.getByRole("button", {name: "Replay"}).getBoundingClientRect()
            expect(Math.abs(back.y - prefill.y)).toBeLessThan(1)
            expect(Math.abs(back.y - replay.y)).toBeLessThan(1)
            expect(Math.abs(back.width - prefill.width)).toBeLessThan(1)
        })
        await userEvent.click(body.getByRole("button", {name: "Back"}))
        await body.findByTestId("input-form-top")
        expect(body.queryByRole("button", {name: "Replay"})).toBeNull()
        await userEvent.click(body.getByRole("button", {name: "Next"}))
        await body.findByTestId("inputs-wizard-recap")
        expect(body.getByTestId("inputs-wizard-recap")).toHaveTextContent("us-east-2")
        expect(body.getByTestId("inputs-wizard-recap")).toHaveTextContent("custom")
    },
}

export const ReplayReviewDark: Story = {
    ...ReplayReview,
    parameters: {themes: {themeOverride: "dark"}},
}

export const CommandTabs: Story = {
    async play({canvasElement}) {
        const body = within(canvasElement.ownerDocument.body)
        await reviewInputs(body)
        for (const name of ["cURL command", "Webhook cURL command"]) {
            await userEvent.click(body.getByRole("tab", {name}))
            await waitFor(() => expect(body.queryByRole("button", {name: "Prefill"})).toBeNull())
            expect(body.queryByRole("button", {name: "Back"})).toBeNull()
        }
        await userEvent.click(body.getByRole("tab", {name: "Other properties"}))
        expect(body.getByRole("button", {name: "Prefill"})).toBeVisible()
    },
}

export const SubmitsOnceAndSkipsTheExecutionWhenBeforeExecuteFails: Story = {
    render: () => ({
        components: {FlowRun},
        setup() {
            const store = useExecutionsStore()
            store.execution = undefined
            store.flow = {id: "no_inputs", namespace: "company.team", disabled: false, draft: true, deleted: false, inputs: [], tasks: []}
            const calls = ref(0)
            const executions = ref(0)
            mockStoryApiRoutes({
                "POST /executions/company.team/no_inputs/validate": {inputs: []},
                "POST /executions/company.team/no_inputs": () => {
                    executions.value++
                    return {id: "exec", namespace: "company.team", flowId: "no_inputs"}
                },
            })
            const beforeExecute = async () => {
                calls.value++
                await new Promise(resolve => setTimeout(resolve, 500))
                return false
            }
            return {beforeExecute, calls, executions}
        },
        template: "<div><FlowRun :beforeExecute=\"beforeExecute\" buttonTestId=\"execute-dialog-button\" /><output data-test=\"calls\">{{ calls }}</output><output data-test=\"executions\">{{ executions }}</output></div>",
    }),
    async play({canvasElement}) {
        const button = await waitFor(() => {
            const found = canvasElement.querySelector<HTMLButtonElement>("[data-test='execute-dialog-button']")
            expect(found).toBeEnabled()
            return found!
        }, {timeout: 10000})
        button.click()
        button.click()
        const calls = canvasElement.querySelector("[data-test='calls']")
        await waitFor(() => expect(calls).toHaveTextContent("1"))
        await new Promise(resolve => setTimeout(resolve, 700))
        expect(calls).toHaveTextContent("1")
        expect(canvasElement.querySelector("[data-test='executions']")).toHaveTextContent("0")
    },
}

export const ReplayHidesLabelsAndScheduleDate: Story = {
    render: () => ({
        components: {FlowRun},
        setup() {
            const store = useExecutionsStore()
            useMiscStore().configs = {}
            const flowInputs = [{id: "top", type: "STRING", defaults: "hello"}] satisfies InputMetaData[]
            store.flow = {
                id: "replay_props",
                namespace: "company.team",
                disabled: false,
                draft: false,
                deleted: false,
                inputs: flowInputs,
                tasks: [{id: "log", type: "io.kestra.plugin.core.log.Log"}],
            }
            store.execution = {
                id: "previous",
                namespace: "company.team",
                flowId: "replay_props",
                flowRevision: 1,
                state: {current: "SUCCESS", histories: []},
                inputs: {top: "custom"},
                labels: [{key: "system.from", value: "ui"}, {key: "env", value: "prod"}],
            }
            mockStoryApiRoutes({
                "POST /executions/company.team/replay_props/validate": {
                    inputs: flattenInputs(flowInputs).map(input => ({
                        input,
                        enabled: true,
                        errors: [],
                        isDefault: false,
                    })),
                },
            })
            const labelUpdates = ref(0)
            const onUpdateLabels = () => {
                labelUpdates.value++
            }
            return {labelUpdates, onUpdateLabels, PlayBoxMultiple}
        },
        template: `<div>
            <FlowRun autoPrefill :replay="{executionId: 'previous'}" buttonText="replay" :buttonIcon="PlayBoxMultiple" buttonTestId="replay-dialog-button" @update-labels="onUpdateLabels" />
            <output data-test="label-updates">{{ labelUpdates }}</output>
        </div>`,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const topInput = await canvas.findByTestId("input-form-top", {}, {timeout: 15000})
        await waitFor(() => {
            const synced = topInput.querySelector<HTMLTextAreaElement>("[data-testid=monaco-editor-hidden-synced-textarea]")
            expect(synced).toHaveValue("custom")
        }, {timeout: 10000})

        const prefill = canvasElement.querySelector<HTMLElement>("[data-test='flow-run-fill-inputs-from-execution']")
        expect(prefill).toBeVisible()
        await userEvent.click(prefill!)
        expect(canvasElement.querySelector("[data-test='label-updates']")).toHaveTextContent("0")
        expect(canvasElement.querySelector("[data-test='replay-dialog-button']")).toBeEnabled()

        await userEvent.click(canvas.getByRole("tab", {name: "Other properties"}))
        await waitFor(() => expect(canvasElement.querySelector("[data-test='flow-run-breakpoints-field']")).toBeVisible())
        expect(canvasElement.querySelector("[data-test='flow-run-execution-labels-field']")).toBeNull()
        expect(canvasElement.querySelector("[data-test='flow-run-schedule-date-field']")).toBeNull()
        expect(canvasElement.querySelector("[data-test='flow-run-fill-inputs-from-execution']")).toBeNull()
        expect(canvasElement.querySelector("[data-test='replay-dialog-button']")).toBeEnabled()
    },
}

export const ReplayHidesPrefillForLabelsOnlyExecution: Story = {
    render: () => ({
        components: {FlowRun},
        setup() {
            const store = useExecutionsStore()
            useMiscStore().configs = {}
            store.flow = {
                id: "replay_no_inputs",
                namespace: "company.team",
                disabled: false,
                draft: false,
                deleted: false,
                inputs: [],
                tasks: [],
            }
            store.execution = {
                id: "previous",
                namespace: "company.team",
                flowId: "replay_no_inputs",
                flowRevision: 1,
                state: {current: "SUCCESS", histories: []},
                labels: [{key: "env", value: "prod"}],
            }
            return {PlayBoxMultiple}
        },
        template: `<FlowRun
            :replay="{executionId: 'previous'}"
            buttonText="replay"
            :buttonIcon="PlayBoxMultiple"
            buttonTestId="replay-dialog-button"
        />`,
    }),
    async play({canvasElement}) {
        await waitFor(() => expect(canvasElement.querySelector("[data-test='replay-dialog-button']")).toBeVisible())
        expect(canvasElement.querySelector("[data-test='flow-run-fill-inputs-from-execution']")).toBeNull()
    },
}

export const ExecuteShowsLabelsScheduleDateAndBreakpoints: Story = {
    render: () => ({
        components: {FlowRun},
        setup() {
            const store = useExecutionsStore()
            useMiscStore().configs = {}
            store.flow = {
                id: "execute_props",
                namespace: "company.team",
                disabled: false,
                draft: false,
                deleted: false,
                inputs: [],
                tasks: [{id: "log", type: "io.kestra.plugin.core.log.Log"}],
            }
            store.execution = {
                id: "previous",
                namespace: "company.team",
                flowId: "execute_props",
                flowRevision: 1,
                state: {current: "SUCCESS", histories: []},
                labels: [{key: "env", value: "prod"}],
            }
            return {}
        },
        template: `
            <FlowRun buttonTestId="execute-dialog-button" />
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await userEvent.click(canvas.getByRole("tab", {name: "Other properties"}))
        await waitFor(() => expect(canvasElement.querySelector("[data-test='flow-run-execution-labels-field']")).toBeVisible())
        expect(canvasElement.querySelector("[data-test='flow-run-schedule-date-field']")).toBeVisible()
        expect(canvasElement.querySelector("[data-test='flow-run-breakpoints-field']")).toBeVisible()
        expect(canvasElement.querySelector("[data-test='flow-run-fill-inputs-from-execution']")).toBeVisible()
    },
}
