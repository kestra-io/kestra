import {ref} from "vue";
import {useRouter} from "vue-router";
import Table from "./Table.vue";
import type {Chart} from "../types.ts";
import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {vueRouter} from "storybook-vue3-router";
import {expect, userEvent, waitFor, within} from "storybook/test";
import {useDashboardStore} from "../../../stores/dashboard";
import {mockStoryApiRoutes, type ApiRouteContext} from "../../../../.storybook/apiMock";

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
].map((row) => ({...row, _execution: {namespace: row.namespace, flowId: row.flow}}));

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
            // pattern as Executions.filter.stories.tsx's useNamespacesStore().loadAutocomplete override).
            useDashboardStore().generate = async () => ({results: MOCK_RESULTS, total: MOCK_RESULTS.length});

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
            };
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
            await expect(await canvas.findByText("2wJlDoXR…")).toBeVisible();
            await expect(await canvas.findByText("2yiYHSqL…")).toBeVisible();
            await expect(await canvas.findByText("2Iq5tjur…")).toBeVisible();
            await expect(await canvas.findByText("69d95APm…")).toBeVisible();
        }, {timeout: 5000, interval: 100});

        await expect((await canvas.findByText("2wJlDoXR…")).closest("a")?.getAttribute("href"))
            .toMatch(/\/executions\/company\.team\/sleep\/2wJlDoXRsMc7jXJfQUWTE7$/);
    }
}

const EXECUTIONS = [
    ...Array.from({length: 40}, (_, i) => ({id: `team-${i + 1}`, namespace: "company.team", run: `team ${i + 1}`, state: "SUCCESS"})),
    ...Array.from({length: 15}, (_, i) => ({id: `ops-${i + 1}`, namespace: "company.ops", run: `ops ${i + 1}`, state: i % 3 ? "SUCCESS" : "FAILED"})),
];

type ChartRequest = {chartId: string; pageNumber?: number; pageSize?: number; filters?: {field: string; value: unknown}[]};

const chartRequests: ChartRequest[] = [];

const parseBody = (body: unknown): Omit<ChartRequest, "chartId"> => typeof body === "string" ? JSON.parse(body) : {};

const matching = ({filters = []}: Omit<ChartRequest, "chartId">) => {
    const namespace = filters.find((filter) => filter.field === "namespace")?.value;
    return namespace ? EXECUTIONS.filter((execution) => execution.namespace === namespace) : EXECUTIONS;
};

const chartRoute = (chartId: string) => ({body}: ApiRouteContext) => {
    const request = parseBody(body);
    chartRequests.push({chartId, ...request});
    const rows = matching(request);
    const from = ((request.pageNumber ?? 1) - 1) * (request.pageSize ?? rows.length);
    return {results: rows.slice(from, from + (request.pageSize ?? rows.length)), total: rows.length};
};

const countsRoute = ({body}: ApiRouteContext) => ({
    counts: matching(parseBody(body)).reduce<Record<string, number>>((counts, {state}) => ({...counts, [state]: (counts[state] ?? 0) + 1}), {}),
});

const paginatedChart = (id: string): Chart => ({
    id,
    type: "io.kestra.plugin.core.dashboard.chart.Table",
    chartOptions: {displayName: id, width: 12, pagination: {enabled: true}},
    data: {
        type: "io.kestra.plugin.core.dashboard.data.Executions",
        columns: {
            run: {field: "LABELS", displayName: "Run"},
            namespace: {field: "NAMESPACE", displayName: "Namespace"},
            state: {field: "STATE", displayName: "State"},
        },
    },
});

const requestedPages = (requests: ChartRequest[]) =>
    requests.map((request) => `${request.chartId}:${request.pageNumber}`).sort();

export const FilterChangeReturnsToFirstPage: StoryObj<typeof Table> = {
    render: () => ({
        setup() {
            chartRequests.length = 0;
            mockStoryApiRoutes({
                "POST /dashboards/custom/charts/runs_a": chartRoute("runs_a"),
                "POST /dashboards/custom/charts/runs_b": chartRoute("runs_b"),
                "POST /dashboards/custom/charts/runs_a/state-counts": countsRoute,
                "POST /dashboards/custom/charts/runs_b/state-counts": countsRoute,
            });

            const router = useRouter();
            const tableA = ref<{refresh: () => unknown}>();
            const tableB = ref<{refresh: () => unknown}>();

            return () => (
                <div>
                    <button data-test="filter-ops" onClick={() => router.push({query: {"filters[namespace][EQUALS]": "company.ops"}})}>company.ops</button>
                    <button data-test="refresh" onClick={() => [tableA.value, tableB.value].forEach((table) => table?.refresh())}>refresh</button>
                    <div data-test="table-a"><Table ref={tableA} chart={paginatedChart("runs_a")} dashboardId="custom" /></div>
                    <div data-test="table-b"><Table ref={tableB} chart={paginatedChart("runs_b")} dashboardId="custom" /></div>
                </div>
            );
        },
    }),
    async play({canvasElement}) {
        const byTest = (root: Element, name: string) => root.querySelector(`[data-test='${name}']`) as HTMLElement;
        const tableA = within(byTest(canvasElement, "table-a"));
        const tableB = within(byTest(canvasElement, "table-b"));
        const goToPage = async (table: HTMLElement, page: string) =>
            userEvent.click(within(byTest(table, "ks-data-table-pagination")).getByText(page));

        await tableA.findByText("team 1", {}, {timeout: 5000});
        await tableB.findByText("team 1", {}, {timeout: 5000});

        await goToPage(byTest(canvasElement, "table-a"), "3");
        await tableA.findByText("ops 11");
        await goToPage(byTest(canvasElement, "table-b"), "2");
        await tableB.findByText("team 26");
        await expect(tableA.getByText("ops 11")).toBeVisible();

        const beforeRefresh = chartRequests.length;
        await userEvent.click(byTest(canvasElement, "refresh"));
        await waitFor(() => expect(chartRequests.length).toBe(beforeRefresh + 2));
        await expect(requestedPages(chartRequests.slice(beforeRefresh))).toEqual(["runs_a:3", "runs_b:2"]);
        await expect(tableA.getByText("ops 11")).toBeVisible();
        await expect(tableB.getByText("team 26")).toBeVisible();

        const beforeFilter = chartRequests.length;
        await userEvent.click(byTest(canvasElement, "filter-ops"));
        await waitFor(() => expect(requestedPages(chartRequests.slice(beforeFilter))).toEqual(["runs_a:1", "runs_b:1"]), {timeout: 3000});
        await tableA.findByText("ops 1", {}, {timeout: 3000});
        await tableB.findByText("ops 15", {}, {timeout: 3000});
        await expect(tableB.queryByText("team 26")).toBeNull();
        await expect(requestedPages(chartRequests.slice(beforeFilter))).toEqual(["runs_a:1", "runs_b:1"]);
    },
};

const tableStory = (data: Chart["data"], results: Record<string, unknown>[]): StoryObj<typeof Table>["render"] => () => ({
    setup() {
        useDashboardStore().generate = async () => ({results, total: results.length});

        const chart: Chart = {id: "table", type: "io.kestra.plugin.core.dashboard.chart.Table", data};
        return () => <Table chart={chart} dashboardId="default" />;
    },
});

export const ExecutionLinksWithoutNamespaceColumn: StoryObj<typeof Table> = {
    render: tableStory(
        {
            type: "io.kestra.plugin.core.dashboard.data.Executions",
            columns: {id: {field: "ID"}, flow: {field: "FLOW_ID"}, state: {field: "STATE"}},
        },
        MOCK_RESULTS.map(({id, flow, state, _execution}) => ({id, flow, state, _execution})),
    ),
    async play({canvasElement}) {
        const canvas = within(canvasElement);
        const id = await canvas.findByText("2wJlDoXR…", {}, {timeout: 5000});

        await expect(id.closest("a")?.getAttribute("href")).toMatch(/\/executions\/company\.team\/sleep\/2wJlDoXRsMc7jXJfQUWTE7$/);
        await expect((await canvas.findAllByText("sleep"))[0].closest("a")?.getAttribute("href")).toMatch(/\/flows\/edit\/company\.team\/sleep$/);
    },
}

export const AggregatedExecutionId: StoryObj<typeof Table> = {
    render: tableStory(
        {
            type: "io.kestra.plugin.core.dashboard.data.Executions",
            columns: {namespace: {field: "NAMESPACE"}, flow: {field: "FLOW_ID"}, total: {field: "ID", agg: "COUNT"}},
        },
        [{namespace: "company.team", flow: "sleep", total: 12}],
    ),
    async play({canvasElement}) {
        const cell = await within(canvasElement).findByText("12", {}, {timeout: 5000});

        await expect(cell.closest("a")).toBeNull();
    },
}

export const TriggerId: StoryObj<typeof Table> = {
    render: tableStory(
        {
            type: "io.kestra.plugin.core.dashboard.data.Triggers",
            columns: {id: {field: "ID"}, namespace: {field: "NAMESPACE"}, flow: {field: "FLOW_ID"}},
        },
        [{id: "main_company.team_sleep_schedule", namespace: "company.team", flow: "sleep"}],
    ),
    async play({canvasElement}) {
        const cell = await within(canvasElement).findByText("main_company.team_sleep_schedule", {}, {timeout: 5000});

        await expect(cell.closest("a")).toBeNull();
    },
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
                chartOptions: {displayName: "Column alignment", pagination: {enabled: true}},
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
            await expect(canvas.getByText("2wJlDoXR…")).toBeVisible();
            const firstRow = canvasElement.querySelector("tbody tr") as HTMLTableRowElement;
            const actual = Object.fromEntries(Object.keys(expected).map((label) => {
                const header = canvas.getByText(label).closest("th") as HTMLTableCellElement;
                return [label, {header: alignmentOf(header), cell: alignmentOf(firstRow.cells[header.cellIndex])}];
            }));
            await expect(actual).toEqual(Object.fromEntries(Object.entries(expected).map(([label, alignment]) => [label, {header: alignment, cell: alignment}])));
        }, {timeout: 5000, interval: 100});
    },
};
