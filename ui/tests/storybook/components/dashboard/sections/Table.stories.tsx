import Table from "../../../../../src/components/dashboard/sections/Table.vue";
import type {Chart} from "../../../../../src/components/dashboard/types.ts";
import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {vueRouter} from "storybook-vue3-router";
import {expect, waitFor, within} from "storybook/test";
import {useDashboardStore} from "../../../../../src/stores/dashboard";

const MOCK_RESULTS = [
    {
        "namespace": "company.team",
        "id": "2wJlDoXRsMc7jXJfQUWTE7",
        "state": "RUNNING",
        "flow": "sleep",
        "start_date": "2025-11-25T09:28:00.000+00:00",
    },
    {
        "namespace": "company.team",
        "id": "2yiYHSqLwNbocm9FB8qK5L",
        "state": "RUNNING",
        "flow": "sleep",
        "start_date": "2025-11-25T09:28:00.000+00:00"
    },
    {
        "duration": 6,
        "namespace": "company.team",
        "id": "2Iq5tjur4bB9fRYYazstV4",
        "state": "SUCCESS",
        "flow": "sleep",
        "end_date": "2025-11-25T09:27:00.000+00:00",
        "start_date": "2025-11-25T09:27:00.000+00:00",
    },
    {
        "namespace": "company.team",
        "id": "69d95APmpdw94OkaMduCep",
        "state": "RUNNING",
        "flow": "sleep",
        "start_date": "2025-11-25T09:27:00.000+00:00"
    }
];

const meta: Meta<typeof Table> = {
    title: "Dashboard/Sections/Table",
    component: Table,
    decorators: [
        vueRouter([
            {
                path: "/",
                component: {template: "<div></div>"}
            },
            {
                path: "/:tenant?/flows/edit/:namespace/:id/:tab?",
                name: "flows/update",
                component: {template: "<div></div>"}
            },
            {
                path: "/:tenant?/executions/:namespace/:flowId/:id/:tab?",
                name: "executions/update",
                component: {template: "<div></div>"}
            },
            {
                path: "/:tenant?/namespaces/edit/:id/:tab?",
                name: "namespaces/update",
                component: {template: "<div></div>"}
            },
        ])
    ]
}

export default meta;

export const SimpleExecutionsCase: StoryObj<typeof Table> = {
    render: () => ({
        setup() {
            // dashboardStore.generate() calls DashboardsAPI.dashboardChartData() directly,
            // which goes through the SDK's own internal client rather than the axios instance
            // setMockClient() swaps - so the store method itself is stubbed instead (same
            // pattern as KSFilter.stories.tsx's useNamespacesStore().loadAutocomplete override).
            useDashboardStore().generate = async () => ({results: MOCK_RESULTS, total: MOCK_RESULTS.length}) as any;

            const chart: Chart = {
                "id": "executions_finished",
                "type": "io.kestra.plugin.core.dashboard.chart.Table",
                "chartOptions": {

                            "displayName": "Executions Finished",
                            "width": 12,
                            "header": {"enabled": true},
                            "pagination": {"enabled": true}
                },
                "data": {
                    "columns": {
                        "id": {"field": "ID", "displayName": "Execution ID", "columnAlignment": "LEFT"},
                        "flow": {"field": "FLOW_ID", "displayName": "Flow", "columnAlignment": "LEFT"},
                        "state": {"field": "STATE", "displayName": "State", "columnAlignment": "LEFT"},
                        "duration": {"field": "DURATION", "displayName": "Duration", "columnAlignment": "LEFT"},
                        "end_date": {"field": "END_DATE", "displayName": "End date", "columnAlignment": "LEFT"},
                        "namespace": {
                            "field": "NAMESPACE",
                            "displayName": "Namespace",
                            "columnAlignment": "LEFT"
                        },
                        "start_date": {
                            "field": "START_DATE",
                            "displayName": "Start date",
                            "columnAlignment": "LEFT"
                        }
                    }
                },
            } as any;
            return () => (
                <div style="padding: 20px; background: #f5f5f5; border-radius: 8px;">
                    <Table chart={chart} dashboardId="default" />
                </div>
            );
        }
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement);
        // Default waitFor timeout (1000ms) is too tight here: each findByText call below has
        // its own nested default-timeout wait, so a single outer retry can itself take longer
        // than the outer waitFor's own budget before the mocked chart data finishes rendering.
        await waitFor(async () => {
            await expect(await canvas.findByText("2wJlDoXR")).toBeVisible();
            await expect(await canvas.findByText("2yiYHSqL")).toBeVisible();
            await expect(await canvas.findByText("2Iq5tjur")).toBeVisible();
            await expect(await canvas.findByText("69d95APm")).toBeVisible();
        }, {timeout: 5000, interval: 100});
    }
}

const ALIGNMENT_RESULTS = MOCK_RESULTS.map((row, index) => ({...row, total: (index + 1) * 120}));

type Alignment = "left" | "center" | "right" | "unaligned";

const alignmentOf = (cell: HTMLTableCellElement): Alignment => {
    const content = cell.firstElementChild as HTMLElement;
    const rects = [...content.childNodes].flatMap((node) => {
        if (node instanceof Element) return [node.getBoundingClientRect()];
        if (node instanceof Text && node.textContent?.trim()) {
            const range = document.createRange();
            range.selectNodeContents(node);
            return [range.getBoundingClientRect()];
        }
        return [];
    });
    const box = content.getBoundingClientRect();
    const style = getComputedStyle(content);
    const start = Math.min(...rects.map((rect) => rect.left)) - box.left - parseFloat(style.paddingLeft);
    const end = box.right - parseFloat(style.paddingRight) - Math.max(...rects.map((rect) => rect.right));
    if (start <= 2) return "left";
    if (end <= 2) return "right";
    return Math.abs(start - end) <= 2 ? "center" : "unaligned";
};

export const ColumnAlignment: StoryObj<typeof Table> = {
    render: () => ({
        setup() {
            useDashboardStore().generate = async () => ({results: ALIGNMENT_RESULTS, total: ALIGNMENT_RESULTS.length});

            const chart: Chart = {
                id: "column_alignment",
                type: "io.kestra.plugin.core.dashboard.chart.Table",
                data: {
                    columns: {
                        id: {field: "ID", displayName: "Execution ID"},
                        flow: {field: "FLOW_ID", displayName: "Flow", columnAlignment: "LEFT"},
                        state: {field: "STATE", displayName: "State", columnAlignment: "CENTER"},
                        namespace: {field: "NAMESPACE", displayName: "Namespace", columnAlignment: "RIGHT"},
                        start_date: {field: "START_DATE", displayName: "Start date", columnAlignment: "CENTER"},
                        duration: {field: "DURATION", displayName: "Duration", columnAlignment: "RIGHT"},
                        total: {agg: "COUNT", displayName: "Total", columnAlignment: "RIGHT"},
                    },
                },
            };
            return () => <div style="width: 1600px"><Table chart={chart} dashboardId="default" /></div>;
        },
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement);
        const expected: Record<string, Alignment> = {
            "Execution ID": "left",
            "Flow": "left",
            "State": "center",
            "Namespace": "right",
            "Start date": "center",
            "Duration": "right",
            "Total": "right",
        };

        await waitFor(async () => {
            await expect(canvas.getByText("2wJlDoXR")).toBeVisible();
            const firstRow = canvasElement.querySelector("tbody tr") as HTMLTableRowElement;
            const actual = Object.fromEntries(Object.keys(expected).map((label) => {
                const header = canvas.getByText(label).closest("th") as HTMLTableCellElement;
                return [label, {header: alignmentOf(header), cell: alignmentOf(firstRow.cells[header.cellIndex])}];
            }));
            await expect(actual).toEqual(Object.fromEntries(Object.entries(expected).map(([label, alignment]) => [label, {header: alignment, cell: alignment}])));
        }, {timeout: 5000, interval: 100});
    },
};
