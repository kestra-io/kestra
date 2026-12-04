import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, fn, userEvent, waitFor} from "storybook/test"
import DagCanvas from "./DagCanvas.vue"
import DagToolbar from "./DagToolbar.vue"
import type {Element} from "../../utils/types"

const TABLE = "io.kestra.plugin.ee.assets.Table"

const flow = (id: string): Element => ({data: {id, type: "NODE", flow: id, namespace: "company.team", metadata: {subtype: "FLOW"}}})
const asset = (id: string, status: string): Element => ({data: {id, type: "NODE", flow: id, metadata: {subtype: "ASSET", assetType: TABLE, status}}})
const edge = (source: string, target: string): Element => ({data: {id: `${source}|${target}`, type: "EDGE", source, target}})

const LINEAGE: Element[] = [
    flow("ingest"),
    asset("raw.orders", "fresh"),
    flow("transform"),
    asset("mart.orders", "stale"),
    asset("mart.customers", "failed"),
    edge("ingest", "raw.orders"),
    edge("raw.orders", "transform"),
    edge("transform", "mart.orders"),
    edge("transform", "mart.customers"),
]

const meta: Meta<typeof DagCanvas> = {
    title: "Dependencies/DagCanvas",
    component: DagCanvas,
    parameters: {layout: "fullscreen"},
    args: {onSelect: fn(), onOpen: fn(), onHover: fn()},
    render: (args) => ({
        components: {DagCanvas},
        setup: () => ({args}),
        template: "<div style=\"height: 600px\"><DagCanvas v-bind=\"args\" /></div>",
    }),
}
export default meta

type Story = StoryObj<typeof DagCanvas>

const node = (canvas: HTMLElement, id: string) => canvas.querySelector<HTMLElement>(`.vue-flow__node[data-id="${id}"]`)!

export const Lineage: Story = {
    args: {elements: LINEAGE},
    play: async ({canvasElement, args}) => {
        await waitFor(() => expect(canvasElement.querySelectorAll(".vue-flow__node")).toHaveLength(5))
        await waitFor(() => expect(canvasElement.querySelectorAll(".vue-flow__edge path[marker-end]")).toHaveLength(4))
        await expect(canvasElement.querySelector(".vue-flow__attribution")).toBeNull()

        await userEvent.click(node(canvasElement, "raw.orders"))
        await expect(args.onSelect).toHaveBeenCalledWith("raw.orders")

        await userEvent.dblClick(node(canvasElement, "transform"))
        await expect(args.onOpen).toHaveBeenCalledWith("transform")

        await userEvent.hover(node(canvasElement, "mart.orders"))
        await expect(args.onHover).toHaveBeenCalledWith("mart.orders")
    },
}

export const TracedFromSelection: Story = {
    args: {elements: LINEAGE, selected: "transform"},
    play: async ({canvasElement}) => {
        await waitFor(() => expect(canvasElement.querySelectorAll(".vue-flow__node")).toHaveLength(5))
    },
}

export const Empty: Story = {
    args: {elements: []},
    play: async ({canvasElement}) => {
        await waitFor(() => expect(canvasElement.querySelector(".vue-flow")).not.toBeNull())
        await expect(canvasElement.querySelectorAll(".vue-flow__node")).toHaveLength(0)
    },
}

const kindEdge = (source: string, target: string, kind: string): Element =>
    ({data: {id: `${source}|${target}`, type: "EDGE", source, target, kind, directed: kind !== "RELATED"}})

export const RelationKinds: Story = {
    args: {
        elements: [
            flow("ingest"),
            asset("orders_raw", "fresh"),
            asset("orders_clean", "fresh"),
            asset("customers", "stale"),
            asset("warehouse", "fresh"),
            flow("report"),
            kindEdge("ingest", "orders_raw", "PRODUCES"),
            kindEdge("orders_raw", "orders_clean", "UPSTREAM_OF"),
            kindEdge("orders_raw", "customers", "UPSTREAM_OF"),
            kindEdge("orders_clean", "customers", "RELATED"),
            kindEdge("orders_clean", "warehouse", "UPSTREAM_OF"),
            kindEdge("customers", "warehouse", "PART_OF"),
            kindEdge("customers", "report", "CONSUMED_BY"),
        ],
    },
    render: (args) => ({
        components: {DagCanvas, DagToolbar},
        setup: () => ({args, kinds: new Set(["PRODUCES", "CONSUMED_BY", "UPSTREAM_OF", "PART_OF", "RELATED"])}),
        template: "<div style=\"height: 600px; display: flex; flex-direction: column\"><DagToolbar :nodes=\"[]\" :groupFields=\"[]\" :groupChips=\"[]\" layoutMode=\"dag\" groupField=\"\" :relationKinds=\"kinds\" /><div style=\"flex: 1\"><DagCanvas v-bind=\"args\" /></div></div>",
    }),
    play: async ({canvasElement}) => {
        await waitFor(() => expect(canvasElement.querySelectorAll(".vue-flow__node")).toHaveLength(6))
    },
}
