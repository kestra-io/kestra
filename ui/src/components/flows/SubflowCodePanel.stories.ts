import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor} from "storybook/test"

import {mockStoryApiRoutes} from "../../../.storybook/apiMock"
import {useFlowStore} from "../../stores/flow"
import SubflowCodePanel from "./SubflowCodePanel.vue"
import {SUBFLOW_CLOSE_TAB_INJECTION_KEY} from "./subflowPanelKeys"

const CHILD_SOURCE = `id: child
namespace: company.team

tasks:
  - id: hello
    type: io.kestra.plugin.core.log.Log
    message: Hello from the subflow
`

const query = (root: HTMLElement, id: string) => root.querySelector<HTMLElement>(`[data-test="${id}"]`)

async function find(root: HTMLElement, id: string) {
    return waitFor(() => {
        const element = query(root, id)
        if (!element) throw new Error(`${id} not rendered`)
        return element
    }, {timeout: 5000})
}

type PanelArgs = {namespace?: string, flowId?: string, revision?: number}

function renderWithFailure(status?: number) {
    return (args: PanelArgs) => ({
        components: {SubflowCodePanel},
        provide: {[SUBFLOW_CLOSE_TAB_INJECTION_KEY as symbol]: () => {}},
        setup() {
            if (status !== undefined) {
                useFlowStore().loadFlow = () => Promise.reject(Object.assign(new Error(), {status}))
            }
            return {args}
        },
        template: "<div style=\"height: 24rem\"><SubflowCodePanel v-bind=\"args\" /></div>",
    })
}

const meta: Meta<typeof SubflowCodePanel> = {
    title: "Components/Flows/SubflowCodePanel",
    component: SubflowCodePanel,
    render: renderWithFailure(),
    beforeEach() {
        mockStoryApiRoutes({
            "GET /flows/company.team/child": ({query}: {query: URLSearchParams}) => ({
                id: "child",
                namespace: "company.team",
                revision: Number(query.get("revision") ?? 7),
                source: CHILD_SOURCE,
            }),
        })
    },
}

export default meta
type Story = StoryObj<typeof meta>

export const Empty: Story = {
    args: {},
    async play({canvasElement}) {
        await expect(await find(canvasElement, "subflow-panel-empty")).toBeVisible()
        expect(query(canvasElement, "subflow-panel-title")).toBeNull()
    },
}

export const LoadedLatest: Story = {
    args: {namespace: "company.team", flowId: "child"},
    async play({canvasElement}) {
        await waitFor(() => expect(query(canvasElement, "subflow-panel-revision")).toHaveTextContent("7"), {timeout: 5000})
        expect(query(canvasElement, "subflow-panel-title")).toHaveTextContent("company.team / child")
        expect(query(canvasElement, "subflow-panel-error")).toBeNull()
        expect(query(canvasElement, "subflow-panel-open")).toBeVisible()
    },
}

export const LoadedPinned: Story = {
    args: {namespace: "company.team", flowId: "child", revision: 3},
    async play({canvasElement}) {
        await expect(await find(canvasElement, "subflow-panel-revision")).toHaveTextContent("3")
        await waitFor(() => expect(query(canvasElement, "subflow-panel-loading")).toBeNull(), {timeout: 5000})
    },
}

export const LoadedDark: Story = {
    ...LoadedLatest,
    parameters: {themes: {themeOverride: "dark"}},
}

export const Forbidden: Story = {
    args: {namespace: "company.team", flowId: "child"},
    render: renderWithFailure(403),
    async play({canvasElement}) {
        await expect(await find(canvasElement, "subflow-panel-forbidden")).toBeVisible()
        expect(query(canvasElement, "subflow-panel-open")).toBeNull()
    },
}

export const NotFound: Story = {
    args: {namespace: "company.team", flowId: "child", revision: 42},
    render: renderWithFailure(404),
    async play({canvasElement}) {
        await expect(await find(canvasElement, "subflow-panel-not-found")).toHaveTextContent("42")
        await expect(query(canvasElement, "subflow-panel-close")).toBeVisible()
    },
}

export const ServerError: Story = {
    args: {namespace: "company.team", flowId: "child"},
    render: renderWithFailure(500),
    async play({canvasElement}) {
        await find(canvasElement, "subflow-panel-error")
        await userEvent.click(await find(canvasElement, "subflow-panel-retry"))
        await expect(await find(canvasElement, "subflow-panel-error")).toBeVisible()
    },
}

export const RetryRecovers: Story = {
    args: {namespace: "company.team", flowId: "child"},
    render: (args: PanelArgs) => ({
        components: {SubflowCodePanel},
        provide: {[SUBFLOW_CLOSE_TAB_INJECTION_KEY as symbol]: () => {}},
        setup() {
            const flowStore = useFlowStore()
            const loadFlow = flowStore.loadFlow
            let attempts = 0
            flowStore.loadFlow = (options) => ++attempts === 1
                ? Promise.reject(Object.assign(new Error(), {status: 500}))
                : loadFlow(options)
            return {args}
        },
        template: "<div style=\"height: 24rem\"><SubflowCodePanel v-bind=\"args\" /></div>",
    }),
    async play({canvasElement}) {
        await userEvent.click(await find(canvasElement, "subflow-panel-retry"))
        await find(canvasElement, "subflow-panel-editor")
        expect(query(canvasElement, "subflow-panel-error")).toBeNull()
    },
}

export const TwoSubflowsKeepTheirOwnSource: Story = {
    render: () => ({
        components: {SubflowCodePanel},
        template: `
            <div style="display: flex; height: 24rem">
                <div data-test="first" style="flex: 1"><SubflowCodePanel namespace="company.team" flowId="first" /></div>
                <div data-test="second" style="flex: 1"><SubflowCodePanel namespace="company.team" flowId="second" /></div>
            </div>`,
    }),
    beforeEach() {
        mockStoryApiRoutes({
            "GET /flows/company.team/first": () => ({id: "first", namespace: "company.team", revision: 1, source: "id: first\nnamespace: company.team\n"}),
            "GET /flows/company.team/second": () => ({id: "second", namespace: "company.team", revision: 1, source: "id: second\nnamespace: company.team\n"}),
        })
    },
    async play({canvasElement}) {
        for (const id of ["first", "second"]) {
            const panel = await find(canvasElement, id)
            await waitFor(() => expect(panel.querySelector(".view-lines")).toHaveTextContent(`id: ${id}`), {timeout: 5000})
        }
    },
}

export const ServerErrorDark: Story = {
    ...ServerError,
    parameters: {themes: {themeOverride: "dark"}},
}
