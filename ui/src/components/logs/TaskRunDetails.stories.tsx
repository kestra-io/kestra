import {vueRouter} from "storybook-vue3-router";
import type {Meta, StoryObj} from "@storybook/vue3-vite";
import type {LogEntry, State} from "@kestra-io/kestra-sdk";
import {expect, userEvent, waitFor} from "storybook/test";
import {mockStoryApiRoutes} from "../../../.storybook/apiMock";
import {useExecutionsStore, type Execution} from "../../stores/executions";
import type {Log} from "../../stores/logs";
import TaskRunDetails from "./TaskRunDetails.vue";

const TASK_RUN_ID = "task-run-1";
const SECOND_TASK_RUN_ID = "task-run-2";

const BASE_LOG = {
    namespace: "company.team",
    flowId: "test-flow",
    executionId: "test-exec-id",
    thread: "main",
    attemptNumber: 0,
    executionKind: "NORMAL",
    taskRunId: TASK_RUN_ID,
    taskId: "my-task",
    level: "INFO",
} satisfies Partial<LogEntry>;

// The four "Processed record NNN" lines collapse into ONE group item: normalizeLogTemplate
// (src/utils/logs.ts) masks any run of 3+ digits, so they share a template key, and 4 consecutive
// matches is over COLLAPSE_THRESHOLD (3). The surrounding lines have distinct templates and stay
// ungrouped, which is what makes the group's boundaries observable.
const FAKE_LOGS: Log[] = [
    {...BASE_LOG, index: 0, timestamp: "2025-01-01T00:00:00.000Z", message: "Starting my-task"},
    {...BASE_LOG, index: 1, timestamp: "2025-01-01T00:00:01.000Z", message: "Processed record 100"},
    {...BASE_LOG, index: 2, timestamp: "2025-01-01T00:00:02.000Z", message: "Processed record 200"},
    {...BASE_LOG, index: 3, timestamp: "2025-01-01T00:00:03.000Z", message: "Processed record 300"},
    {...BASE_LOG, index: 4, timestamp: "2025-01-01T00:00:04.000Z", message: "Processed record 400"},
    {...BASE_LOG, index: 5, timestamp: "2025-01-01T00:00:05.000Z", message: "Finished my-task"},
];

type SerializedState = Omit<State, "getDuration" | "getStartDate" | "getEndDate">;

const TASK_RUN_STATE: SerializedState = {
    current: "SUCCESS",
    startDate: "2025-01-01T00:00:00Z",
    endDate: "2025-01-01T00:00:06Z",
    duration: "PT6S",
    histories: [
        {state: "CREATED", date: "2025-01-01T00:00:00Z"},
        {state: "RUNNING", date: "2025-01-01T00:00:00Z"},
        {state: "SUCCESS", date: "2025-01-01T00:00:06Z"},
    ],
};

const SECOND_TASK_RUN_STATE: SerializedState = {
    current: "SUCCESS",
    startDate: "2025-01-01T00:00:00Z",
    endDate: "2025-01-01T00:02:00Z",
    duration: "PT2M",
    histories: [
        {state: "CREATED", date: "2025-01-01T00:00:00Z"},
        {state: "RUNNING", date: "2025-01-01T00:00:00Z"},
        {state: "SUCCESS", date: "2025-01-01T00:02:00Z"},
    ],
};

const FAKE_EXECUTION = {
    id: "test-exec-id",
    flowId: "test-flow",
    namespace: "company.team",
    state: TASK_RUN_STATE,
    taskRunList: [
        {id: TASK_RUN_ID, taskId: "my-task", state: TASK_RUN_STATE, attempts: [{state: TASK_RUN_STATE}]},
        {id: SECOND_TASK_RUN_ID, taskId: "my-longer-task", state: SECOND_TASK_RUN_STATE, attempts: [{state: SECOND_TASK_RUN_STATE}]},
    ],
};

const ROUTER_ROUTES = [
    {path: "/", name: "home", component: {template: "<div/>"}},
    {path: "/executions/:namespace/:flowId/:id/:tab?", name: "executions/update", component: {template: "<div/>"}},
    {path: "/flows/edit/:namespace/:id/:tab?", name: "flows/update", component: {template: "<div/>"}},
];

// Note: mounting this component also triggers useTaskRunOutputs -> OutputsAPI.taskOutputsInformation,
// a generated SDK call, which reaches the dev server and logs one rejection. It deliberately is not
// stubbed here: vi.mock() has no effect on @kestra-io/kestra-sdk/* in a story file, because the SDK
// is a pre-bundled dependency that vitest's browser mocker cannot intercept. The fix belongs at the
// fetch layer, where the Storybook API double (PR #17772) answers that route with an empty list.
const decorators = [
    () => ({
        setup() {
            const executionsStore = useExecutionsStore();
            executionsStore.execution = FAKE_EXECUTION as Execution;
            executionsStore.loadLogs = async () => FAKE_LOGS;
        },
        template: "<div style='padding:1rem'><story /></div>",
    }),
    vueRouter(ROUTER_ROUTES, {initialRoute: "/executions/company.team/test-flow/test-exec-id"}),
];

const meta: Meta<typeof TaskRunDetails> = {
    title: "Components/Logs/TaskRunDetails",
    component: TaskRunDetails,
    parameters: {layout: "fullscreen"},
    decorators,
    beforeEach() {
        mockStoryApiRoutes({
            "GET /executions/flows/company.team/test-flow": {
                id: "test-flow",
                namespace: "company.team",
                tasks: [
                    {id: "my-task", type: "io.kestra.plugin.core.log.Log"},
                    {id: "my-longer-task", type: "io.kestra.plugin.core.log.Log"},
                ],
            },
        });
    },
    // Passing taskRunId renders this taskrun's logs directly, without first expanding an attempt.
    args: {taskRunId: TASK_RUN_ID, showProgressBar: false},
};

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {};

export const KeepsTaskHeadersCompactAndAligned: Story = {
    args: {
        taskRunId: undefined,
        targetFlow: {
            id: "test-flow",
            namespace: "company.team",
            disabled: false,
            draft: false,
            deleted: false,
            tasks: [
                {id: "my-task", type: "io.kestra.plugin.core.log.Log"},
                {id: "my-longer-task", type: "io.kestra.plugin.core.log.Log"},
            ],
        },
    },
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const headers = await waitFor(
            () => {
                const renderedHeaders = Array.from(canvasElement.querySelectorAll<HTMLElement>(".taskrun-header"));
                if (renderedHeaders.length !== 2) {
                    throw new Error(`expected 2 task headers, got ${renderedHeaders.length}`);
                }
                if (renderedHeaders.some(header => !header.querySelector(".ks-duration-value")?.textContent?.trim())) {
                    throw new Error("task duration not rendered yet");
                }
                return renderedHeaders;
            },
            {timeout: 5000},
        );

        const durationRightEdges: number[] = [];
        for (const header of headers) {
            const duration = header.querySelector<HTMLElement>(".ks-duration-value");
            const status = header.querySelector<HTMLElement>(".ks-execution-status");
            const attemptHeader = header.parentElement?.querySelector<HTMLElement>(".attempt-header");
            if (!duration || !status || !attemptHeader) {
                throw new Error("task header controls not rendered");
            }

            const headerRect = header.getBoundingClientRect();
            const attemptHeaderRect = attemptHeader.getBoundingClientRect();
            const durationRect = duration.getBoundingClientRect();
            const statusRect = status.getBoundingClientRect();
            const durationCenter = durationRect.top + durationRect.height / 2;
            const statusCenter = statusRect.top + statusRect.height / 2;

            expect(Math.abs(durationCenter - statusCenter)).toBeLessThanOrEqual(2);
            expect(headerRect.height).toBeLessThanOrEqual(attemptHeaderRect.height + 1);
            durationRightEdges.push(durationRect.right);
        }

        expect(Math.max(...durationRightEdges) - Math.min(...durationRightEdges)).toBeLessThanOrEqual(1);
    },
};

/**
 * Collapsed runs of similar log lines are the one place where an item's height changes WITHOUT its
 * `item` prop changing: toggleGroup() mutates an external expandedGroups set, and the item then
 * renders `members.length` lines instead of one. DynamicScroller re-measures it through its own
 * ResizeObserver.
 *
 * Asserts on aria-expanded and on the member lines appearing rather than on measured heights —
 * heights are unreliable to assert in Storybook's sandboxed iframe, since DynamicScroller only
 * renders what is in the viewport.
 */
export const ExpandsCollapsedLogGroup: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const toggle = await waitFor(
            () => {
                const button = canvasElement.querySelector<HTMLButtonElement>(".log-group-more");
                if (!button) throw new Error("collapsed log group toggle not rendered");
                return button;
            },
            {timeout: 5000},
        );

        // Collapsed: the group shows its first member plus a "×4" summary button.
        expect(toggle.getAttribute("aria-expanded")).toBe("false");
        expect(toggle.textContent).toContain("×4");
        expect(canvasElement.textContent).not.toContain("Processed record 400");

        await userEvent.click(toggle);

        // Expanded: every member is rendered and the toggle reports the new state.
        await waitFor(
            () => {
                expect(toggle.getAttribute("aria-expanded")).toBe("true");
                expect(canvasElement.textContent).toContain("Processed record 400");
            },
            {timeout: 3000},
        );

        // Collapsing puts it back, so the group is not a one-way door.
        await userEvent.click(toggle);
        await waitFor(
            () => {
                expect(toggle.getAttribute("aria-expanded")).toBe("false");
                expect(canvasElement.textContent).not.toContain("Processed record 400");
            },
            {timeout: 3000},
        );
    },
};

const FAILED_TASK_RUN_ID = "failed-task-run";
const ERRORS_TASK_RUN_ID = "errors-task-run";
const FAILED_STATE: SerializedState = {
    current: "FAILED",
    startDate: "2025-01-01T00:00:00Z",
    endDate: "2025-01-01T00:00:06Z",
    duration: "PT6S",
    histories: [
        {state: "CREATED", date: "2025-01-01T00:00:00Z"},
        {state: "RUNNING", date: "2025-01-01T00:00:00Z"},
        {state: "FAILED", date: "2025-01-01T00:00:06Z"},
    ],
};
const FAILED_TASK_LOGS: Log[] = [
    ...Array.from({length: 40}, (_, i) => ({
        ...BASE_LOG,
        taskRunId: FAILED_TASK_RUN_ID,
        taskId: "first",
        index: i,
        timestamp: `2025-01-01T00:00:${String(i).padStart(2, "0")}.000Z`,
        message: `line ${i + 1}`,
    })),
    {
        ...BASE_LOG,
        taskRunId: FAILED_TASK_RUN_ID,
        taskId: "first",
        index: 40,
        level: "ERROR",
        timestamp: "2025-01-01T00:00:41.000Z",
        message: "Command failed with exit code 1",
    },
    {
        ...BASE_LOG,
        taskRunId: ERRORS_TASK_RUN_ID,
        taskId: "second",
        index: 41,
        timestamp: "2025-01-01T00:00:42.000Z",
        message: "done",
    },
];

export const OpensFailedTaskLogsAtTheirLastLine: Story = {
    args: {taskRunId: undefined},
    decorators: [
        () => ({
            setup() {
                const executionsStore = useExecutionsStore();
                executionsStore.execution = {
                    ...FAKE_EXECUTION,
                    state: FAILED_STATE,
                    taskRunList: [
                        {id: FAILED_TASK_RUN_ID, taskId: "first", state: FAILED_STATE, attempts: [{state: FAILED_STATE}]},
                        {id: ERRORS_TASK_RUN_ID, taskId: "second", state: TASK_RUN_STATE, attempts: [{state: TASK_RUN_STATE}]},
                    ],
                } as Execution;
                executionsStore.loadLogs = async () => FAILED_TASK_LOGS;
            },
            template: "<story />",
        }),
    ],
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const scroller = await waitFor(() => {
            const el = canvasElement.querySelector<HTMLElement>(`[data-scroll-key="${FAILED_TASK_RUN_ID}"]`);
            expect(el).not.toBeNull();
            return el!;
        });
        await waitFor(
            () => {
                const errorLine = [...scroller.querySelectorAll<HTMLElement>(".line")].find((line) =>
                    line.textContent?.includes("Command failed with exit code 1"),
                );
                expect(errorLine).toBeDefined();
                const lineBox = errorLine!.getBoundingClientRect();
                const viewport = scroller.getBoundingClientRect();
                expect(scroller.scrollTop).toBeGreaterThan(0);
                expect(lineBox.top).toBeGreaterThanOrEqual(viewport.top - 1);
                expect(lineBox.bottom).toBeLessThanOrEqual(viewport.bottom + 1);
            },
            {timeout: 3000},
        );
        await new Promise((resolve) => setTimeout(resolve, 500));
        await waitFor(() => {
            expect(scroller.scrollTop).toBeGreaterThan(0);
        });
    },
};

const EXECUTION_LEVEL_WARN_LOG: Log = {
    ...BASE_LOG,
    taskRunId: undefined,
    taskId: undefined,
    index: 0,
    level: "WARN",
    timestamp: "2025-01-01T00:00:00.000Z",
    message: "Execution is cancelled because the concurrency limit has been reached",
};

export const KeepsLeftPaddingOnExecutionLevelLogs: Story = {
    args: {taskRunId: undefined},
    decorators: [
        () => ({
            setup() {
                useExecutionsStore().loadLogs = async () => [EXECUTION_LEVEL_WARN_LOG];
            },
            template: "<story />",
        }),
    ],
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const line = await waitFor(
            () => {
                const renderedLine = canvasElement.querySelector<HTMLElement>("[data-test='execution-logs'] .line");
                if (!renderedLine) throw new Error("execution-level log line not rendered");
                return renderedLine;
            },
            {timeout: 5000},
        );

        const levelLeft = line.querySelector<HTMLElement>(".log-level")!.getBoundingClientRect().left;
        const lineLeft = line.getBoundingClientRect().left;
        expect(getComputedStyle(line).paddingLeft).not.toBe("0px");
        expect(levelLeft - lineLeft).toBeGreaterThan(8);
    },
};
