import {markRaw, type Component} from "vue";
import {vueRouter} from "storybook-vue3-router";
import type {Meta, StoryObj} from "@storybook/vue3-vite";
import type {ExecutionTrigger} from "@kestra-io/kestra-sdk";
import CodeTags from "vue-material-design-icons/CodeTags.vue";
import FlaskOutline from "vue-material-design-icons/FlaskOutline.vue";
import {waitFor, within, userEvent, expect} from "storybook/test";

import {mockStoryApiRoutes} from "../../../../.storybook/apiMock";
import {useExecutionsStore, type Execution} from "../../../stores/executions";
import ExecutionVariableExplorer from "./ExecutionVariableExplorer.vue";
import MultiPanelTabs from "../../MultiPanelTabs.vue";

// Task-output payloads served through the fetch-layer API double (see meta.beforeEach below):
// `vi.mock("@kestra-io/kestra-sdk/outputs")` would be a silent no-op here, because the SDK is a
// pre-bundled dependency the vitest browser mocker cannot intercept.
const OUTPUTS_INFORMATION = [
    {taskId: "extract", taskRunId: "run-extract", value: null, iteration: null, inline: false},
    {taskId: "http_request", taskRunId: "run-http", value: null, iteration: null, inline: false},
    {taskId: "check_status", taskRunId: "run-check", value: null, iteration: null, inline: false},
];

const OUTPUTS_BY_TASK_RUN_ID: Record<string, Record<string, unknown>> = {
    "run-extract": {
        uri: "kestra:///company/team/executions/test-exec-id/file.json",
        code: 201,
        length: 44090,
        headers: {"content-type": "application/json"},
    },
    "run-http": {code: 200, body: "healthy"},
    "run-check": {passed: true},
};

/**
 * The explorer reads everything but task outputs straight from the active
 * execution in the executions store: `variables` → Variables, `trigger` →
 * Triggers, `inputs` → Flow Inputs. Task outputs are fetched from the outputs
 * API, which is mocked here so stories can exercise the search flow.
 */
const VARIABLES: Record<string, unknown> = {
    Api_endpoint: "http://api.kestra.io/v1",
    environment: {name: "production", region: "eu-west-1", tier: "gold"},
    allowedDomains: ["acme.io", "partner.io", "training.acme.io"],
    smtpHost: "smtp.acme.io",
    smtpPort: 587,
    replyTo: "noreply@acme.io",
    maxRetries: 3,
    featureFlags: {betaUi: true, newScheduler: false},
    largeValue: Object.fromEntries(Array.from({length: 100}, (_, index) => [`key${index}`, `value${index}`])),
};

const TRIGGER: ExecutionTrigger = {
    id: "schedule",
    type: "io.kestra.plugin.core.trigger.Schedule",
    variables: {cron: "0 9 * * *", timezone: "UTC", next: "2025-01-02T09:00:00Z"},
};

const INPUTS: Record<string, unknown> = {
    customerId: "cust-42",
    sendCopy: true,
};

const FAKE_EXECUTION = {
    id: "test-exec-id",
    flowId: "notify-customers",
    namespace: "company.team",
    state: {current: "SUCCESS" as const, startDate: "2025-01-01T00:00:00Z", duration: "PT1S"},
    taskRunList: [
        {id: "run-extract", taskId: "extract"},
        {id: "run-http", taskId: "http_request"},
        {id: "run-check", taskId: "check_status"},
    ],
    variables: VARIABLES,
    trigger: TRIGGER,
    inputs: INPUTS,
};

const ROUTER_ROUTES = [
    {path: "/", name: "home", component: {template: "<div/>"}},
    {path: "/executions/:namespace/:flowId/:id/:tab?", name: "executions/update", component: {template: "<div/>"}},
    {path: "/flows/edit/:namespace/:id/:tab?", name: "flows/update", component: {template: "<div/>"}},
];

function makeDecorators() {
    return [
        () => ({
            setup() {
                const executionsStore = useExecutionsStore();
                executionsStore.execution = FAKE_EXECUTION as Execution;
            },
            template: "<div style='height:600px'><story /></div>",
        }),
        vueRouter(ROUTER_ROUTES, {initialRoute: "/executions/company.team/notify-customers/test-exec-id"}),
    ];
}

const meta: Meta<typeof ExecutionVariableExplorer> = {
    title: "Components/Executions/ExecutionVariableExplorer",
    component: ExecutionVariableExplorer,
    parameters: {layout: "fullscreen"},
    decorators: makeDecorators(),
    // Runs after the preview-level beforeEach has reset the previous story's routes.
    beforeEach() {
        mockStoryApiRoutes({
            [`GET /outputs/tasks/${FAKE_EXECUTION.id}`]: OUTPUTS_INFORMATION,
            [`GET /outputs/tasks/${FAKE_EXECUTION.id}/run-extract`]: OUTPUTS_BY_TASK_RUN_ID["run-extract"],
            [`GET /outputs/tasks/${FAKE_EXECUTION.id}/run-http`]: OUTPUTS_BY_TASK_RUN_ID["run-http"],
            [`GET /outputs/tasks/${FAKE_EXECUTION.id}/run-check`]: OUTPUTS_BY_TASK_RUN_ID["run-check"],
            [`GET /executions/${FAKE_EXECUTION.id}/file/metas`]: {size: 44090},
        });
    },
};

export default meta;
type Story = StoryObj<typeof meta>;

/**
 * Default view: the sidebar lists every context source. The Variables section
 * is open by default; selecting an item renders its value as a JSON tree in the
 * centre panel.
 */
export const Default: Story = {};

/**
 * Clicking a variable populates the centre tree view with its value.
 */
export const SelectVariable: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);

        // The Variables section is open by default — wait for an item to render.
        const item = await waitFor(() => canvas.getByText("environment"), {timeout: 5000});
        await userEvent.click(item);

        // The selected object should be expanded in the tree (its keys visible).
        // Tree keys render quoted (e.g. "region"), so match on a substring.
        await waitFor(
            () => {
                expect(canvas.getByText(/"region"/)).toBeTruthy();
            },
            {timeout: 3000},
        );
    },
};

export const ScrollableValue: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);
        await userEvent.click(await waitFor(() => canvas.getByText("largeValue"), {timeout: 5000}));

        const viewer = canvasElement.querySelector<HTMLElement>(".viewer");
        expect(viewer).not.toBeNull();
        expect(getComputedStyle(viewer!).overflowY).toBe("auto");
        expect(viewer!.scrollHeight).toBeGreaterThan(viewer!.clientHeight);

        const rect = viewer!.getBoundingClientRect();
        const scrollbarWidth = viewer!.offsetWidth - viewer!.clientWidth;
        const scrollbarX = rect.right - Math.max(1, scrollbarWidth / 2);
        const scrollbarY = rect.top + 1;
        const hitTarget = document.elementFromPoint(scrollbarX, scrollbarY);
        expect(viewer!.contains(hitTarget)).toBe(true);
        expect(hitTarget?.closest(".kel-splitter-bar__dragger")).toBeNull();
    },
};

/**
 * Typing in the search box filters items across every section by key or value.
 */
export const SearchFiltersItems: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);

        const search = await waitFor(
            () => canvas.getByPlaceholderText(/search key or value/i),
            {timeout: 5000},
        );
        await userEvent.type(search, "smtp");

        await waitFor(
            () => {
                expect(canvas.getByText("smtpHost")).toBeTruthy();
                // A non-matching variable must be filtered out.
                expect(canvas.queryByText("maxRetries")).toBeNull();
            },
            {timeout: 3000},
        );
    },
};

/**
 * Typing an output value fetches task-run outputs and filters the whole task run.
 */
export const SearchFiltersTaskOutputs: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);

        const search = await waitFor(
            () => canvas.getByPlaceholderText(/search key or value/i),
            {timeout: 5000},
        );
        await userEvent.type(search, "200");

        await waitFor(
            () => {
                expect(canvas.getByText("http_request")).toBeTruthy();
                expect(canvas.queryByText("check_status")).toBeNull();
            },
            {timeout: 5000},
        );
    },
};

export const FileTaskOutputDetails: Story = {
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);
        await userEvent.click(await waitFor(() => canvas.getByText("extract"), {timeout: 5000}));

        await waitFor(() => {
            expect(canvas.getByText(/"length"/)).toBeTruthy();
            expect(canvas.getByText(/44090/)).toBeTruthy();
            expect(canvas.getByText(/"headers"/)).toBeTruthy();
        }, {timeout: 5000});
    },
};

/**
 * Docked in a half-width editor panel, as the Playground's Outputs tab is: the layout fills
 * the panel height and the sidebar keeps its 240px floor.
 */
export const InsideEditorPanel: Story = {
    render: () => ({
        setup() {
            const tab = (uid: string, label: string, icon: Component, component: Component) => ({uid, button: {label, icon: markRaw(icon)}, component: markRaw(component)})
            const code = tab("code", "Flow Code", CodeTags, () => <div />)
            const outputs = tab("outputs", "Playground", FlaskOutline, () => <ExecutionVariableExplorer />)
            const panels = [
                {tabs: [code], activeTab: code, size: 50},
                {tabs: [outputs], activeTab: outputs, size: 50},
            ]
            return () => <MultiPanelTabs modelValue={panels} style="height: 600px" />
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement);
        await userEvent.click(await waitFor(() => canvas.getByText("environment"), {timeout: 5000}));

        const viewer = await waitFor(() => {
            const element = canvasElement.querySelector<HTMLElement>(".viewer");
            expect(element).not.toBeNull();
            return element!;
        });
        const explorer = viewer.closest<HTMLElement>(".variable-explorer")!;
        expect(viewer.getBoundingClientRect().height).toBeGreaterThan(explorer.getBoundingClientRect().height * 0.9);

        const sidebar = canvasElement.querySelector<HTMLElement>("[data-test=explorer-sidebar]")!;
        expect(sidebar.getBoundingClientRect().width).toBeGreaterThanOrEqual(240);
    },
};

/** Too narrow for the 240px floor: the sidebar stops at its 60% maximum and leaves room for the viewer. */
export const NarrowColumn: Story = {
    render: () => ({
        setup() {
            return () => <div style="width: 350px; height: 500px"><ExecutionVariableExplorer hideDebugger /></div>
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        await waitFor(() => {
            const sidebar = canvasElement.querySelector<HTMLElement>("[data-test=explorer-sidebar]")!;
            const width = sidebar.getBoundingClientRect().width;
            expect(width).toBeGreaterThan(200);
            expect(width).toBeLessThanOrEqual(350 * 0.6 + 1);
        });
    },
};
