import { vueRouter } from "storybook-vue3-router";
import type { Meta, StoryObj } from "@storybook/vue3-vite";
import { within, expect, waitFor, userEvent } from "storybook/test";
import { configureClient, type FlowForExecution, type StateType } from "@kestra-io/kestra-sdk";
import { mockStoryApiRoutes } from "../../../.storybook/apiMock";
import { useExecutionsStore, type Execution } from "../../stores/executions";
import { useFlowStore, type Flow } from "../../stores/flow";
import Gantt from "./Gantt.vue";

const NAMESPACE = "company.team.qa";
const FLOW_ID = "qa_flow_concurrency";
const EXECUTION_ID = "12HqIIvMvw5K1k5Zksxgus";

// States the Gantt renders an empty view for (an execution with no task runs).
const STATE_OPTIONS: StateType[] = ["CREATED", "RUNNING", "PAUSED", "CANCELLED", "FAILED", "KILLED", "WARNING", "QUEUED"];

const AVERAGE_DURATION_MS = 20 * 60 * 1000;

const FLOW = {
    id: FLOW_ID,
    namespace: NAMESPACE,
    tasks: [{ id: "hold", type: "io.kestra.plugin.core.flow.Sleep" }],
};

// ExecutionProgress renders nothing without a baseline, and its generated SDK call bypasses the axios
// stub, so the fetch override is the only seam that gives the Running story a bar to assert on.
function stubAverageDuration() {
    const realFetch = globalThis.fetch.bind(globalThis);
    configureClient({
        fetch: (input: URL | RequestInfo, init?: RequestInit) => {
            const url = input instanceof Request ? input.url : String(input);
            if (!url.includes("/average-duration")) return realFetch(input, init);
            return Promise.resolve(new Response(JSON.stringify({ avgDurationMs: AVERAGE_DURATION_MS, count: 12 }), {
                status: 200,
                headers: { "Content-Type": "application/json" },
            }));
        },
    });
}

function executionWithState(current: StateType) {
    return {
        id: EXECUTION_ID,
        flowId: FLOW_ID,
        namespace: NAMESPACE,
        state: {
            current,
            startDate: new Date(Date.now() - 5 * 60 * 1000).toISOString(),
            histories: [
                { state: "CREATED" as const, date: "2025-01-01T00:00:00.000Z" },
                { state: current, date: "2025-01-01T00:00:01.000Z" },
            ],
        },
        taskRunList: [] as Execution["taskRunList"],
    };
}

const ROUTER_ROUTES = [
    { path: "/", name: "home", component: { template: "<div/>" } },
    {
        path: "/executions/:namespace/:flowId/:id/:tab?",
        name: "executions/update",
        component: { template: "<div/>" },
    },
    {
        path: "/executions/:namespace/:flowId/:id/logs",
        name: "executions/update/logs",
        component: { template: "<div/>" },
    },
    {
        path: "/flows/edit/:namespace/:id/:tab?",
        name: "flows/update",
        component: { template: "<div/>" },
    },
];

type GanttStoryArgs = { state: StateType };

const meta = {
    title: "Components/Executions/Gantt",
    component: Gantt,
    parameters: { layout: "fullscreen" },
    argTypes: {
        state: {
            control: "select",
            options: STATE_OPTIONS,
            description:
                "Execution state the Gantt renders an empty view for (no task runs ran).",
        },
    },
    args: { state: "CANCELLED" },
    beforeEach() {
        mockStoryApiRoutes({
            [`GET /concurrency-limit/${NAMESPACE}/${FLOW_ID}`]: { tenantId: "main", namespace: NAMESPACE, flowId: FLOW_ID, running: 1 },
        });
    },
    render: () => ({ components: { Gantt }, template: "<Gantt />" }),
    decorators: [
        (_story: unknown, context: { args: GanttStoryArgs }) => ({
            setup() {
                stubAverageDuration();

                const state = context.args.state ?? "CANCELLED";

                const executionsStore = useExecutionsStore();
                executionsStore.execution = executionWithState(state) as Execution;
                executionsStore.flow = FLOW as FlowForExecution;

                const flowStore = useFlowStore();
                flowStore.flow = {
                    ...FLOW,
                    concurrency: { limit: 1, behavior: "QUEUE" },
                } as Flow;
            },
            template: "<div style='height: 100vh'><story /></div>",
        }),
        vueRouter(ROUTER_ROUTES, {
            initialRoute: `/executions/${NAMESPACE}/${FLOW_ID}/${EXECUTION_ID}`,
        }),
    ],
} satisfies Meta<GanttStoryArgs>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Created: Story = {
    args: { state: "CREATED" },
};

export const Cancelled: Story = {
    args: { state: "CANCELLED" },
};

export const Failed: Story = {
    args: { state: "FAILED" },
};

export const Queued: Story = {
    args: { state: "QUEUED" },
};

/** A progressing execution. */
export const Running: Story = {
    args: { state: "RUNNING" },
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const canvas = within(canvasElement);
        await waitFor(() => expect(canvas.getByText("Running")).toBeInTheDocument());
    },
};

/**
 * PAUSED satisfies State.isRunning() but is not progressing.
 */
export const Paused: Story = {
    args: { state: "PAUSED" },
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const canvas = within(canvasElement);
        await waitFor(() => expect(canvas.getByText("Paused")).toBeInTheDocument());
    },
};

const MOBILE_FAILED_TASK_ID = "reconcile_daily_settlement_ledger_records";
const MOBILE_FAILED_EXECUTION = {
    id: "mobile-failed-exec",
    flowId: FLOW_ID,
    namespace: NAMESPACE,
    state: {
        current: "FAILED" as const,
        startDate: "2025-01-01T00:00:00.000Z",
        histories: [
            { state: "CREATED" as const, date: "2025-01-01T00:00:00.000Z" },
            { state: "RUNNING" as const, date: "2025-01-01T00:00:00.100Z" },
            { state: "FAILED" as const, date: "2025-01-01T00:00:04.000Z" },
        ],
    },
    taskRunList: [
        {
            id: "tr-fetch",
            executionId: "mobile-failed-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "fetch_ledger",
            state: {
                current: "SUCCESS" as const,
                histories: [
                    { state: "CREATED" as const, date: "2025-01-01T00:00:00.100Z" },
                    { state: "RUNNING" as const, date: "2025-01-01T00:00:00.200Z" },
                    { state: "SUCCESS" as const, date: "2025-01-01T00:00:01.500Z" },
                ],
            },
        },
        {
            id: "tr-fail",
            executionId: "mobile-failed-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: MOBILE_FAILED_TASK_ID,
            state: {
                current: "FAILED" as const,
                histories: [
                    { state: "CREATED" as const, date: "2025-01-01T00:00:01.500Z" },
                    { state: "RUNNING" as const, date: "2025-01-01T00:00:01.600Z" },
                    { state: "FAILED" as const, date: "2025-01-01T00:00:04.000Z" },
                ],
            },
        },
    ],
} as unknown as Execution;

const MOBILE_FAILED_FLOW = {
    id: FLOW_ID,
    namespace: NAMESPACE,
    tasks: [
        { id: "fetch_ledger", type: "io.kestra.plugin.core.log.Log" },
        { id: MOBILE_FAILED_TASK_ID, type: "io.kestra.plugin.core.execution.Fail" },
    ],
} as unknown as FlowForExecution;

/** Failed execution at phone width (390px): rows stay visible, task names wrap without clipping or overlapping duration, and tapping a row opens the stacked run panel. */
export const MobileFailedExecution: Story = {
    args: { state: "FAILED" },
    parameters: {
        viewport: {
            options: {
                mobile: { name: "Mobile", styles: { width: "390px", height: "844px" } },
            },
        },
    },
    globals: {
        viewport: { value: "mobile", isRotated: false },
    },
    beforeEach() {
        mockStoryApiRoutes({
            [`GET /logs/${MOBILE_FAILED_EXECUTION.id}`]: [
                {
                    timestamp: "2025-01-01T00:00:03.900Z",
                    level: "ERROR",
                    taskId: MOBILE_FAILED_TASK_ID,
                    taskRunId: "tr-fail",
                    message: "Refusing to close the period: 3 unmatched ledger entries",
                },
            ],
        });
    },
    decorators: [
        () => ({
            setup() {
                const executionsStore = useExecutionsStore();
                executionsStore.execution = MOBILE_FAILED_EXECUTION;
                executionsStore.flow = MOBILE_FAILED_FLOW;
            },
            template: "<div style='padding: 8px'><story /></div>",
        }),
    ],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const canvas = within(canvasElement);

        await waitFor(() => expect(canvas.getAllByRole("row")).toHaveLength(2));

        const stage = canvasElement.querySelector("[data-test='gantt-stage']") as HTMLElement;
        const failedRow = canvasElement.querySelector("[data-row-key='tr:tr-fail']") as HTMLElement;
        const label = failedRow.querySelector("[data-test='gantt-task-label']") as HTMLElement;
        const taskName = failedRow.querySelector("[data-test='gantt-task-name']") as HTMLElement;
        const duration = failedRow.querySelector(".row-duration") as HTMLElement;

        await waitFor(() => {
            expect(stage.getBoundingClientRect().height).toBeGreaterThan(80);
            expect(failedRow.getBoundingClientRect().width).toBeGreaterThan(300);
            expect(failedRow.getBoundingClientRect().height).toBeGreaterThan(40);
            expect(taskName.clientWidth).toBeGreaterThan(100);
            expect(taskName.scrollWidth).toBeLessThanOrEqual(taskName.clientWidth + 1);
            expect(label.getBoundingClientRect().right).toBeLessThanOrEqual(duration.getBoundingClientRect().left + 1);
        });

        await waitFor(() => expect(failedRow.querySelector("[data-test='gantt-row-failure']")).not.toBeNull());
        expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);

        await userEvent.click(failedRow);
        await waitFor(() => expect(canvasElement.querySelector("[data-test='gantt-run-panel']")).not.toBeNull());

        const panel = canvasElement.querySelector("[data-test='gantt-run-panel']") as HTMLElement;
        const card = canvasElement.querySelector("#gantt") as HTMLElement;
        const panelSlot = canvasElement.querySelector(".gantt-run-panel-slot") as HTMLElement;
        expect(panel.getBoundingClientRect().height).toBeGreaterThan(80);
        expect(getComputedStyle(card).marginRight).toBe("0px");
        expect(getComputedStyle(panelSlot).paddingLeft).toBe("0px");
        expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
    },
};

const resumedAt = (offsetMs: number) => new Date(Date.parse("2026-01-01T00:00:00Z") + offsetMs).toISOString();

const RESUMED_EXECUTION = {
    id: "resumed-exec",
    flowId: FLOW_ID,
    namespace: NAMESPACE,
    state: {
        current: "SUCCESS" as const,
        startDate: resumedAt(0),
        histories: [
            { state: "CREATED" as const, date: resumedAt(0) },
            { state: "RUNNING" as const, date: resumedAt(0) },
            { state: "BREAKPOINT" as const, date: resumedAt(1_000) },
            { state: "RUNNING" as const, date: resumedAt(601_000) },
            { state: "SUCCESS" as const, date: resumedAt(604_000) },
        ],
    },
    taskRunList: [
        {
            id: "tr-group",
            executionId: "resumed-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "group",
            state: {
                current: "SUCCESS" as const,
                histories: [
                    { state: "CREATED" as const, date: resumedAt(0) },
                    { state: "RUNNING" as const, date: resumedAt(0) },
                    { state: "SUCCESS" as const, date: resumedAt(604_000) },
                ],
            },
        },
        {
            id: "tr-extract",
            parentTaskRunId: "tr-group",
            executionId: "resumed-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "extract",
            state: {
                current: "SUCCESS" as const,
                histories: [
                    { state: "CREATED" as const, date: resumedAt(0) },
                    { state: "RUNNING" as const, date: resumedAt(0) },
                    { state: "SUCCESS" as const, date: resumedAt(1_000) },
                ],
            },
        },
        {
            id: "tr-check-volume",
            parentTaskRunId: "tr-group",
            executionId: "resumed-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "check_volume",
            state: {
                current: "SUCCESS" as const,
                histories: [
                    { state: "CREATED" as const, date: resumedAt(1_000) },
                    { state: "BREAKPOINT" as const, date: resumedAt(1_000) },
                    { state: "CREATED" as const, date: resumedAt(601_000) },
                    { state: "RUNNING" as const, date: resumedAt(601_000) },
                    { state: "SUCCESS" as const, date: resumedAt(604_000) },
                ],
            },
        },
    ],
} as unknown as Execution;

const RESUMED_FLOW = {
    id: FLOW_ID,
    namespace: NAMESPACE,
    tasks: [
        {
            id: "group",
            type: "io.kestra.plugin.core.flow.Sequential",
            tasks: [
                { id: "extract", type: "io.kestra.plugin.core.log.Log" },
                { id: "check_volume", type: "io.kestra.plugin.core.log.Log" },
            ],
        },
    ],
} as unknown as FlowForExecution;

/** A run resumed after 10 minutes at a breakpoint before `check_volume`: each task's duration, and its parent group's, leaves the stop out, while the timeline keeps clock time. */
export const ResumedFromBreakpoint: Story = {
    args: { state: "SUCCESS" },
    decorators: [
        () => ({
            setup() {
                const executionsStore = useExecutionsStore();
                executionsStore.execution = RESUMED_EXECUTION;
                executionsStore.flow = RESUMED_FLOW;
            },
            template: "<story />",
        }),
    ],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const canvas = within(canvasElement);

        await waitFor(() => expect(canvas.getAllByRole("row")).toHaveLength(3));

        const duration = (rowKey: string) =>
            canvasElement.querySelector(`[data-row-key='${rowKey}'] [data-test='duration-value']`)?.textContent?.trim();

        await waitFor(() => expect(duration("tr:tr-extract")).toBe("1.00s"));
        expect(duration("tr:tr-check-volume")).toBe("3.00s");
        expect(duration("tr:tr-group")).toBe("4.00s");
        expect(canvasElement.querySelector("[data-test='gantt-scale']")).toHaveTextContent("10m 4s");
    },
};
