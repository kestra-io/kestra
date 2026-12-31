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

const BREAKPOINT_RUN_START = Date.now() - 4_000;
const breakpointAt = (offsetMs: number) => new Date(BREAKPOINT_RUN_START + offsetMs).toISOString();

const BREAKPOINT_EXECUTION = {
    id: "breakpoint-exec",
    flowId: FLOW_ID,
    namespace: NAMESPACE,
    state: {
        current: "BREAKPOINT" as const,
        startDate: breakpointAt(0),
        histories: [
            { state: "CREATED" as const, date: breakpointAt(0) },
            { state: "RUNNING" as const, date: breakpointAt(100) },
            { state: "BREAKPOINT" as const, date: breakpointAt(2000) },
        ],
    },
    taskRunList: [
        {
            id: "tr-group",
            executionId: "breakpoint-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "group",
            state: {
                current: "RUNNING" as const,
                histories: [
                    { state: "CREATED" as const, date: breakpointAt(50) },
                    { state: "RUNNING" as const, date: breakpointAt(100) },
                ],
            },
        },
        {
            id: "tr-aggregate",
            parentTaskRunId: "tr-group",
            executionId: "breakpoint-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "aggregate",
            state: {
                current: "SUCCESS" as const,
                histories: [
                    { state: "CREATED" as const, date: breakpointAt(100) },
                    { state: "RUNNING" as const, date: breakpointAt(200) },
                    { state: "SUCCESS" as const, date: breakpointAt(2000) },
                ],
            },
        },
        {
            id: "tr-check-volume",
            parentTaskRunId: "tr-group",
            executionId: "breakpoint-exec",
            namespace: NAMESPACE,
            flowId: FLOW_ID,
            taskId: "check_volume",
            state: {
                current: "BREAKPOINT" as const,
                histories: [
                    { state: "CREATED" as const, date: breakpointAt(2000) },
                    { state: "BREAKPOINT" as const, date: breakpointAt(2000) },
                ],
            },
        },
    ],
} as unknown as Execution;

const BREAKPOINT_FLOW = {
    id: FLOW_ID,
    namespace: NAMESPACE,
    tasks: [
        {
            id: "group",
            type: "io.kestra.plugin.core.flow.Sequential",
            tasks: [
                { id: "aggregate", type: "io.kestra.plugin.core.log.Log" },
                { id: "check_volume", type: "io.kestra.plugin.core.log.Log" },
            ],
        },
    ],
} as unknown as FlowForExecution;

/** A run stopped on a breakpoint: the timeline ends where the run stopped, the waiting task has a marker and no duration, and its still-running parent counts up to the stop only. */
export const StoppedOnBreakpoint: Story = {
    args: { state: "RUNNING" },
    decorators: [
        () => ({
            setup() {
                const executionsStore = useExecutionsStore();
                executionsStore.execution = BREAKPOINT_EXECUTION;
                executionsStore.flow = BREAKPOINT_FLOW;
            },
            template: "<story />",
        }),
    ],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const canvas = within(canvasElement);

        await waitFor(() => expect(canvas.getAllByRole("row")).toHaveLength(3));

        const parentRow = canvasElement.querySelector("[data-row-key='tr:tr-group']") as HTMLElement;
        const finishedRow = canvasElement.querySelector("[data-row-key='tr:tr-aggregate']") as HTMLElement;
        const waitingRow = canvasElement.querySelector("[data-row-key='tr:tr-check-volume']") as HTMLElement;
        const barWidth = (row: HTMLElement) =>
            (row.querySelector("[data-test='gantt-task-bar']") as HTMLElement).getBoundingClientRect().width;

        await waitFor(() => expect(finishedRow.querySelector("[data-test='duration-value']")).not.toBeNull());
        expect(within(waitingRow).getAllByText("Breakpoint").length).toBeGreaterThan(0);
        expect(waitingRow.querySelector("[data-test='duration-value']")).toBeNull();
        expect(barWidth(waitingRow)).toBeLessThan(barWidth(finishedRow));
        expect(parentRow.querySelector("[data-test='duration-value']")).toHaveTextContent("1.95s");
        expect(canvasElement.querySelector("[data-test='gantt-scale']")).toHaveTextContent("0s2s");
    },
};

function failedExecutionAtWidth(width: string) {
    return () => ({
        setup() {
            const executionsStore = useExecutionsStore();
            executionsStore.execution = MOBILE_FAILED_EXECUTION;
            executionsStore.flow = MOBILE_FAILED_FLOW;
        },
        template: `<div style='width: ${width}'><story /></div>`,
    });
}

function expectScaleOverBars(canvasElement: HTMLElement, row: HTMLElement) {
    const scale = canvasElement.querySelector("[data-test='gantt-scale']") as HTMLElement;
    const bar = (row.querySelector("[data-test='gantt-task-bar']") as HTMLElement).parentElement as HTMLElement;
    const centre = (element: HTMLElement) => element.getBoundingClientRect().left + element.getBoundingClientRect().width / 2;
    expect(Math.abs(centre(scale) - centre(bar))).toBeLessThanOrEqual(2);
}

// The splitter sizes its panel one tick after mount, so wait for the card to fill the wrapper.
async function failedRowOnceSized(canvasElement: HTMLElement, minCardWidth: number) {
    const card = canvasElement.querySelector("#gantt") as HTMLElement;
    await waitFor(() => {
        expect(within(canvasElement).getAllByRole("row")).toHaveLength(2);
        expect(card.getBoundingClientRect().width).toBeGreaterThan(minCardWidth);
    });
    return canvasElement.querySelector("[data-row-key='tr:tr-fail']") as HTMLElement;
}

/** Playground panel width (~600px on a 14-inch screen): the task id stays on one line with an ellipsis and the status shrinks to its icon. */
export const NarrowPanel: Story = {
    args: { state: "FAILED" },
    decorators: [failedExecutionAtWidth("37.5rem")],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const failedRow = await failedRowOnceSized(canvasElement, 500);
        const taskName = failedRow.querySelector("[data-test='gantt-task-name']") as HTMLElement;
        const lineHeight = parseFloat(getComputedStyle(taskName).lineHeight);

        expect(taskName.getBoundingClientRect().height).toBeLessThan(lineHeight * 1.5);
        expect(taskName.clientWidth).toBeGreaterThan(100);
        expect(taskName.scrollWidth).toBeGreaterThan(taskName.clientWidth);
        expect(getComputedStyle(taskName).textOverflow).toBe("ellipsis");

        const stateIcon = within(failedRow).getByRole("button", { name: "Failed" });
        expect(stateIcon.innerText.trim()).toBe("");
        stateIcon.focus();
        await waitFor(() => expect(within(document.body).getByRole("tooltip", { name: "Failed" })).toBeVisible());
        expect(failedRow.querySelector("[data-test='gantt-row-state-label']")?.checkVisibility()).toBe(false);
        expect(failedRow.querySelector(".task-icon-box")?.checkVisibility() ?? false).toBe(false);
        expect(failedRow.querySelector(".chevron-spacer")?.checkVisibility()).toBe(false);
        expect(failedRow.scrollWidth).toBeLessThanOrEqual(failedRow.clientWidth);
        expectScaleOverBars(canvasElement, failedRow);
    },
};

/** Execution page width: the row keeps the full status tag and the chevron spacer. */
export const WideCard: Story = {
    args: { state: "FAILED" },
    decorators: [failedExecutionAtWidth("75rem")],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const failedRow = await failedRowOnceSized(canvasElement, 1000);

        expect(failedRow.querySelector("[data-test='gantt-row-state-icon']")?.checkVisibility()).toBe(false);
        expect(failedRow.querySelector("[data-test='gantt-row-state-label']")?.checkVisibility()).toBe(true);
        expect(failedRow.querySelector(".chevron-spacer")?.checkVisibility()).toBe(true);
        expectScaleOverBars(canvasElement, failedRow);
    },
};

/** A card squeezed to ~330px by the run panel: every column still fits, with the status icon clear of the actions. */
export const NarrowestPanel: Story = {
    args: { state: "FAILED" },
    decorators: [failedExecutionAtWidth("20.5rem")],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const failedRow = await failedRowOnceSized(canvasElement, 300);
        const stateIcon = failedRow.querySelector("[data-test='gantt-row-state-icon']") as HTMLElement;
        const actions = failedRow.querySelector("[data-test='gantt-row-actions']") as HTMLElement;
        const duration = failedRow.querySelector(".row-duration") as HTMLElement;

        expect(failedRow.scrollWidth).toBeLessThanOrEqual(failedRow.clientWidth);
        expect(stateIcon.checkVisibility()).toBe(true);
        expect(stateIcon.getBoundingClientRect().right).toBeLessThanOrEqual(actions.getBoundingClientRect().left);
        expect(duration.getBoundingClientRect().right).toBeLessThanOrEqual(stateIcon.getBoundingClientRect().left);
        expect(failedRow.querySelector("[data-test='gantt-task-offset']")?.checkVisibility()).toBe(false);
        expectScaleOverBars(canvasElement, failedRow);
    },
};

/** Below the width the columns need, the name gives way instead of pushing the status under the actions. */
export const SqueezedPastTheColumns: Story = {
    args: { state: "FAILED" },
    decorators: [failedExecutionAtWidth("16rem")],
    play: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
        const failedRow = await failedRowOnceSized(canvasElement, 200);
        const stateIcon = failedRow.querySelector("[data-test='gantt-row-state-icon']") as HTMLElement;
        const actions = failedRow.querySelector("[data-test='gantt-row-actions']") as HTMLElement;

        expect(failedRow.scrollWidth).toBeLessThanOrEqual(failedRow.clientWidth);
        expect(stateIcon.getBoundingClientRect().right).toBeLessThanOrEqual(actions.getBoundingClientRect().left);
        expectScaleOverBars(canvasElement, failedRow);
    },
};
