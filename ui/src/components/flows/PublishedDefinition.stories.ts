import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import {vueRouter} from "storybook-vue3-router"
import {onUnmounted} from "vue"
import {configureClient} from "@kestra-io/kestra-sdk"

import {apiFetch, mockStoryApiRoutes} from "../../../.storybook/apiMock"
import PublishedDefinition from "./PublishedDefinition.vue"
import {useFlowStore, type FlowRevision} from "../../stores/flow"
import {storageKeys} from "../../utils/constants"

const NAMESPACE = "company.team"
const FLOW_ID = "orders"

function revision(revisionNumber: number, marker: string, draft = false): FlowRevision {
    return {
        id: FLOW_ID,
        namespace: NAMESPACE,
        revision: revisionNumber,
        tasks: [],
        disabled: false,
        deleted: false,
        draft,
        source: `id: ${FLOW_ID}\nnamespace: ${NAMESPACE}\ndescription: ${marker}\ntasks: []\n`,
    }
}

let revisions: FlowRevision[]
let graphFails: boolean

function byTest(root: HTMLElement, name: string) {
    return root.querySelector<HTMLElement>(`[data-test=${name}]`)
}

const meta: Meta<typeof PublishedDefinition> = {
    title: "Components/Flows/PublishedDefinition",
    component: PublishedDefinition,
    loaders: [async () => {
        await import("@kestra-io/design-system/components/Form/KsEditor.vue")
        return {}
    }],
    decorators: [
        vueRouter([
            {path: "/flows/edit/:namespace/:id/edit", name: "flows/update/edit", component: {template: "<div />"}},
            {path: "/flows/edit/:namespace/:id/overview", component: {template: "<div />"}},
        ], {initialRoute: `/flows/edit/${NAMESPACE}/${FLOW_ID}/overview`}),
    ],
    beforeEach() {
        localStorage.setItem(storageKeys.FLOW_OVERVIEW_DEFINITION_VIEW, "source")
        graphFails = false
        revisions = [revision(1, "PUBLISHED_ONE"), revision(2, "PUBLISHED_TWO"), revision(3, "DRAFT_THREE", true)]
        mockStoryApiRoutes({
            [`GET /flows/${NAMESPACE}/${FLOW_ID}/revisions`]: () => revisions,
            "POST /flows/graph": {nodes: [], edges: [], clusters: []},
        })
    },
    render: (args) => ({
        components: {PublishedDefinition},
        setup() {
            configureClient({fetch: async (input, init) => {
                const url = input instanceof Request ? input.url : String(input)
                if (graphFails && url.includes("/flows/graph")) {
                    return Response.json({type: "about:blank", title: "Error", status: 422, detail: "Invalid flow"}, {status: 422})
                }
                return apiFetch(input, init)
            }})
            onUnmounted(() => configureClient({fetch: apiFetch}))
            const head = revisions[revisions.length - 1]
            useFlowStore().flow = {...head, source: head.source!}
            return {args}
        },
        template: "<div style=\"height: 30rem\"><PublishedDefinition v-bind=\"args\" /></div>",
    }),
}

export default meta
type Story = StoryObj<typeof meta>

export const DraftOverPublished: Story = {
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await waitFor(() => expect(byTest(canvasElement, "published-definition-revision")).toHaveTextContent("Revision 2"))
        await expect(byTest(canvasElement, "published-definition-draft")).toHaveTextContent("keep running revision 2")
        await waitFor(() => expect(canvas.getByText(/PUBLISHED_TWO/)).toBeVisible(), {timeout: 10000})
        await expect(canvas.queryByText(/DRAFT_THREE/)).not.toBeInTheDocument()
    },
}

export const PublishedHead: Story = {
    beforeEach() {
        revisions = revisions.slice(0, 2)
    },
    async play({canvasElement}) {
        await waitFor(() => expect(byTest(canvasElement, "published-definition-revision")).toHaveTextContent("Revision 2"))
        await expect(byTest(canvasElement, "published-definition-draft")).toBeNull()
    },
}

export const NeverPublished: Story = {
    beforeEach() {
        revisions = [revision(1, "DRAFT_ONE", true)]
    },
    async play({canvasElement}) {
        await waitFor(() => expect(useFlowStore().flow?.draft).toBe(true))
        await expect(byTest(canvasElement, "published-definition")).toBeNull()
    },
}

export const Collapsed: Story = {
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await waitFor(() => expect(canvas.getByText(/PUBLISHED_TWO/)).toBeVisible(), {timeout: 10000})
        await userEvent.click(byTest(canvasElement, "published-definition-toggle")!)
        await waitFor(() => expect(canvas.queryByText(/PUBLISHED_TWO/)).not.toBeInTheDocument())
        await expect(byTest(canvasElement, "published-definition-draft")).toBeVisible()
    },
}

export const SideBySide: Story = {
    args: {side: true},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await waitFor(() => expect(canvas.getByText(/PUBLISHED_TWO/)).toBeVisible(), {timeout: 10000})
        await expect(byTest(canvasElement, "published-definition-toggle")).toBeNull()
    },
}

export const GraphError: Story = {
    beforeEach() {
        localStorage.setItem(storageKeys.FLOW_OVERVIEW_DEFINITION_VIEW, "topology")
        graphFails = true
    },
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await waitFor(() => expect(canvas.getByText(/The graph could not be drawn/)).toBeVisible(), {timeout: 10000})
    },
}

export const DarkMode: Story = {
    ...DraftOverPublished,
    parameters: {themes: {themeOverride: "dark"}},
}
