import Pie from "./Pie.vue";
import type {Chart} from "../types.ts";
import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {provide} from "vue";
import {vueRouter} from "storybook-vue3-router";
import {expect, waitFor, within} from "storybook/test";
import {CHART_RESULTS_KEY} from "../composables/useDashboards";

const RESULTS: Record<string, Record<string, unknown>[]> = {
    by_flow: [
        {flow: "AB0309", total: 5},
        {flow: "myABC_id", total: 3},
        {flow: "etl.Customers", total: 2},
    ],
    by_state: [
        {state: "SUCCESS", total: 4},
        {state: "FAILED", total: 2},
        {state: "RUNNING", total: 1},
    ],
};

const pieChart = (id: string, column: string, field: string, chartOptions: Chart["chartOptions"] = {}): Chart => ({
    id,
    type: "io.kestra.plugin.core.dashboard.chart.Pie",
    chartOptions: {legend: {enabled: true}, colorByColumn: column, ...chartOptions},
    data: {
        type: "io.kestra.plugin.core.dashboard.data.Executions",
        columns: {[column]: {field}, total: {agg: "COUNT"}},
    },
});

const meta: Meta<typeof Pie> = {
    title: "Dashboard/Sections/Pie",
    component: Pie,
    decorators: [vueRouter([{path: "/", component: {template: "<div></div>"}}])],
};

export default meta;

function hoverFirstSlice(chart: HTMLElement) {
    const canvas = chart.querySelector("canvas")!;
    const rect = canvas.getBoundingClientRect();
    const radius = Math.min(rect.width, rect.height) / 2 * 0.66;
    const init = {
        clientX: rect.left + rect.width / 2 + radius * Math.sin(Math.PI / 9),
        clientY: rect.top + rect.height / 2 - radius * Math.cos(Math.PI / 9),
        bubbles: true,
    };
    canvas.dispatchEvent(new MouseEvent("mousemove", init));
}

export const ValueLabels: StoryObj<typeof Pie> = {
    render: () => ({
        setup() {
            provide(CHART_RESULTS_KEY, (chartId) => ({results: RESULTS[chartId], total: RESULTS[chartId].length}));
            const byFlow = pieChart("by_flow", "flow", "FLOW_ID");
            const byState = pieChart("by_state", "state", "STATE", {colorByValues: [{value: "FAILED", label: "Broken"}]});
            return () => (
                <div style="display: flex; gap: 2rem;">
                    <div data-test="pie-by-flow" style="width: 360px;"><Pie chart={byFlow} /></div>
                    <div data-test="pie-by-state" style="width: 360px;"><Pie chart={byState} /></div>
                </div>
            );
        },
    }),
    async play({canvasElement}) {
        const chart = (name: string) => canvasElement.querySelector<HTMLElement>(`[data-test="${name}"]`)!;
        const legendOf = (name: string) => [...chart(name).querySelectorAll("[data-test='chart-legend']")]
            .map((item) => item.textContent?.replace(/\s+/g, " ").trim());

        await waitFor(() => expect(legendOf("pie-by-flow")).toEqual(["AB0309 (5)", "myABC_id (3)", "etl.Customers (2)"]), {timeout: 5000});
        await expect(legendOf("pie-by-state")).toEqual(["Broken (2)", "Success (4)", "Running (1)"]);

        const byFlow = chart("pie-by-flow");
        await waitFor(() => expect(byFlow.querySelector("canvas")).not.toBeNull());
        await waitFor(async () => {
            hoverFirstSlice(byFlow);
            await expect(within(document.body).getByText("AB0309")).toBeVisible();
        }, {timeout: 5000});
    },
};
