import {flushPromises} from "@vue/test-utils"
import {describe, it, expect, vi, beforeEach} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import type {State, StateType} from "@kestra-io/kestra-sdk"
import type {Execution} from "../../stores/executions"
import {useExecutionsStore} from "../../stores/executions"
import {useAuthStore} from "override/stores/auth"
import resource from "../../models/resource"
import action from "../../models/action"
import TaskRunActions from "./TaskRunActions.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

function state(current: StateType): State {
    return {current, histories: []}
}

function executionProps(id: string): Execution {
    return {id, flowId: "flow-1", namespace: "ns-1", flowRevision: 1, originalId: id, metadata: {originalCreatedDate: ""}, state: state("SUCCESS")}
}

const routerPush = vi.hoisted(() => vi.fn())
vi.mock("vue-router", async (importOriginal) => ({
    ...await importOriginal<typeof import("vue-router")>(),
    useRoute: vi.fn(() => ({
        params: {namespace: "ns-1"},
    })),
    useRouter: vi.fn(() => ({push: routerPush})),
}))

vi.mock("../../utils/toast", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: vi.fn(() => ({
        confirm: vi.fn((_msg: string, callback: () => void) => callback()),
        warning: vi.fn(),
    })),
}))


type TaskRunActionsProps = InstanceType<typeof TaskRunActions>["$props"]

function mountActions(propsData: Partial<TaskRunActionsProps>) {
    return i18nMount(TaskRunActions, {
        messages: {iteration_number: "iteration_number", delete_log_iteration: "delete_log_iteration"},
        props: propsData as TaskRunActionsProps,
        global: {
            stubs: {
                KsDropdown: {
                    template: "<div><slot name=\"dropdown\" /></div>",
                },
                KsDropdownMenu: {
                    template: "<div><slot /></div>",
                },
                KsSearch: true,
                KsScrollbar: {
                    template: "<div><slot /></div>",
                },
                KsIcon: {
                    template: "<span><slot /></span>",
                },
                KsText: {
                    template: "<span><slot /></span>",
                },
                KsDropdownItem: {
                    template: "<div @click=\"$emit('click', $event)\"><slot /></div>",
                    props: ["divided"],
                },
                KsButton: {
                    template: "<button class=\"ks-button\"><slot /></button>",
                },
                Metrics: true,
                Outputs: true,
                Restart: true,
                ReplayWithOverrides: true,
                ChangeStatus: true,
                TaskEdit: true,
                WorkerInfo: true,
                AiIcon: true,
                DotsVertical: true,
                Download: true,
                Copy: true,
                Delete: true,
                NodeMenuItem: true,
            },
        },
    })
}

function mountActionsWithMenu(propsData: Partial<TaskRunActionsProps>) {
    return i18nMount(TaskRunActions, {
        props: propsData as TaskRunActionsProps,
        global: {
            stubs: {
                KsDropdown: {template: "<div><slot name=\"dropdown\" /></div>"},
                KsDropdownMenu: {template: "<div><slot /></div>"},
                KsDropdownItem: {
                    props: ["disabled", "divided", "icon"],
                    template: "<button :disabled=\"disabled\" @click=\"$emit('click', $event)\"><slot /></button>",
                },
                KsTooltip: {template: "<div><slot /></div>"},
                KsIcon: {template: "<span><slot /></span>"},
                KsText: {template: "<span><slot /></span>"},
                KsScrollbar: {template: "<div><slot /></div>"},
                KsButton: {template: "<button class=\"ks-button\"><slot /></button>"},
                Metrics: true,
                Outputs: true,
                TaskEdit: true,
                SubFlowLink: true,
                WorkerInfo: true,
                AiIcon: true,
                DotsVertical: true,
                Download: true,
                Copy: true,
                Delete: true,
                NodeMenuItem: true,
            },
        },
    })
}

function isDisabled(wrapper: ReturnType<typeof mountActionsWithMenu>, selector: string) {
    return wrapper.get(selector).attributes("disabled") !== undefined
}

describe("TaskRunActions", () => {
    beforeEach(() => {
        vi.clearAllMocks()
        setActivePinia(createPinia())
    })

    const execution = executionProps("ex-1")

    it("renders options and resolves labels", () => {
        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iteration 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: undefined, state: state("SUCCESS")},
            ],
            execution,
        })

        const options = wrapper.findAll("[data-test='task-run-iteration']")
        expect(options).toHaveLength(2)
        expect(options[0].text()).toBe("Iteration 1")
        expect(options[1].text()).toBe("iteration_number")
    })

    it("shouldOpenTheSubflowExecutionStartedByTheTaskRunWhenOutputsAreNotOnTheExecution", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.findExecutions = vi.fn().mockResolvedValue({
            results: [
                {id: "other-child", namespace: "ns-1", flowId: "other", state: state("SUCCESS"), trigger: {variables: {executionId: "ex-1", taskRunId: "tr-other"}}},
                {id: "child", namespace: "ns-1", flowId: "child_flow", state: state("RUNNING"), trigger: {variables: {executionId: "ex-1", taskRunId: "tr-1"}}},
            ],
            total: 2,
        }) as never

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "call_subflow", state: state("RUNNING")},
            taskType: "io.kestra.plugin.core.flow.Subflow",
            execution,
        })
        await wrapper.find("[data-test='task-run-subflow-execution']").trigger("click")
        await flushPromises()

        expect(executionsStore.findExecutions).toHaveBeenCalledWith(expect.objectContaining({"filters[triggerExecutionId][IN]": ["ex-1"]}))
        expect(routerPush).toHaveBeenCalledWith({
            name: "executions/update",
            params: {namespace: "ns-1", flowId: "child_flow", id: "child"},
        })
    })

    it("shouldKeepThePlaygroundKindWhenTheTaskRunStartedSeveralSubflowExecutions", async () => {
        const executionsStore = useExecutionsStore()
        const child = (id: string) => ({id, namespace: "ns-1", flowId: "child_flow", kind: "PLAYGROUND", state: state("SUCCESS"), trigger: {variables: {executionId: "ex-1", taskRunId: "tr-1"}}})
        executionsStore.findExecutions = vi.fn().mockResolvedValue({results: [child("first"), child("second")], total: 2}) as never

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "call_subflow", state: state("SUCCESS")},
            taskType: "io.kestra.plugin.core.flow.Subflow",
            execution: {...execution, kind: "PLAYGROUND"},
        })
        await wrapper.find("[data-test='task-run-subflow-execution']").trigger("click")
        await flushPromises()

        expect(routerPush).toHaveBeenCalledWith(expect.objectContaining({
            name: "executions/list",
            query: {"filters[triggerExecutionId][EQUALS]": "ex-1", "filters[kind][EQUALS]": "PLAYGROUND"},
        }))
    })

    it("shouldStayOnThePageWhenTheSubflowTaskRunStartedNoExecution", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.findExecutions = vi.fn().mockResolvedValue({results: [], total: 0}) as never

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "call_subflow", state: state("FAILED")},
            taskType: "io.kestra.plugin.core.flow.Subflow",
            execution,
        })
        await wrapper.find("[data-test='task-run-subflow-execution']").trigger("click")
        await flushPromises()

        expect(routerPush).not.toHaveBeenCalled()
    })

    it("shouldNotOfferTheSubflowExecutionForATaskThatStartsNone", () => {
        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "log", state: state("SUCCESS")},
            taskType: "io.kestra.plugin.core.log.Log",
            execution,
        })

        expect(wrapper.find("[data-test='task-run-subflow-execution']").exists()).toBe(false)
    })

    const execution2 = {...execution, id: "ex-2"}
    it("targets delete logs at the selected run", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.deleteLogs = vi.fn().mockResolvedValue({})

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: execution2,
        })

        const iter2 = wrapper.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2") || w.text().includes("iteration_number"))
        await iter2!.trigger("click")
        const deleteBtn = wrapper.find("[data-test='task-run-delete-logs']")
        await deleteBtn.trigger("click")

        expect(executionsStore.deleteLogs).toHaveBeenCalledWith({
            executionId: "ex-2",
            params: {taskRunId: "tr-2"},
        })
    })

    it("hides delete logs from a user who cannot delete the execution", () => {
        vi.spyOn(useAuthStore().user!, "isAllowed").mockImplementation((resourceName, actionName) => !(resourceName === resource.EXECUTION && actionName === action.DELETE))

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            execution,
        })

        expect(wrapper.find("[data-test='task-run-delete-logs']").exists()).toBe(false)
    })

    const execution3 = {...execution, id: "ex-3"}
    it("targets download logs at the selected run", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.downloadLogs = vi.fn().mockResolvedValue("log content")

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: execution3,
        })

        // The resolved content is handed to a download link, whose click jsdom cannot navigate.
        const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {})

        const iter2 = wrapper.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2") || w.text().includes("iteration_number"))
        await iter2!.trigger("click")
        const downloadBtn = wrapper.find("[data-test='task-run-download-logs']")
        await downloadBtn.trigger("click")
        await flushPromises()

        expect(executionsStore.downloadLogs).toHaveBeenCalledWith({
            executionId: "ex-3",
            filters: [{field: "taskRunId", operation: "EQUALS", value: "tr-2"}],
        })
        expect(click).toHaveBeenCalled()
        click.mockRestore()
    })

    const execution4 = {...execution, id: "ex-4"}
    it("targets copy logs at the selected run", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.downloadLogs = vi.fn().mockResolvedValue("log content")

        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: execution4,
        })

        const iter2 = wrapper.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2") || w.text().includes("iteration_number"))
        await iter2!.trigger("click")
        const copyBtn = wrapper.find("[data-test='task-run-copy-logs']")
        await copyBtn.trigger("click")

        expect(executionsStore.downloadLogs).toHaveBeenCalledWith({
            executionId: "ex-4",
            filters: [{field: "taskRunId", operation: "EQUALS", value: "tr-2"}],
        })
    })

    it("handles attemptIndex > 0 properly", async () => {
        const wrapper = mountActions({
            taskRun: {
                id: "tr-1",
                taskId: "task-1",
                    value: "Iter 1",
                    state: state("FAILED"),
                    attempts: [{state: state("FAILED")}, {state: state("SUCCESS")}],
            },
            taskRuns: [
                {
                    id: "tr-1",
                    taskId: "task-1",
                    value: "Iter 1",
                    state: state("FAILED"),
                    attempts: [{state: state("FAILED")}, {state: state("SUCCESS")}],
                },
                {
                    id: "tr-2",
                    taskId: "task-1",
                    value: "Iter 2",
                    state: state("SUCCESS"),
                    attempts: [{state: state("SUCCESS")}],
                },
            ],
            execution: executionProps("ex-5"),
            attemptIndex: 1,
        })

        expect((wrapper.vm as unknown as { currentAttemptIndex: number }).currentAttemptIndex).toBe(1)

        const iter2 = wrapper.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2") || w.text().includes("iteration_number"))
        await iter2!.trigger("click")
        expect((wrapper.vm as unknown as { currentAttemptIndex: number }).currentAttemptIndex).toBe(0)
    })
    it("hides selector for single-iteration tasks", () => {
        const wrapper = mountActions({
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: undefined, state: state("SUCCESS")},
            ],
            execution,
        })

        expect(wrapper.find("[data-test='task-run-iteration']").exists()).toBe(false)
    })

    it("persists selection across unmount and remount for the same execution", async () => {
        const props = {
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: executionProps("ex-store-test"),
        }

        let wrapper = mountActions(props)

        const iter2 = wrapper.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2"))
        await iter2!.trigger("click")
        expect((wrapper.vm as unknown as { selectedTaskRunId: string }).selectedTaskRunId).toBe("tr-2")

        wrapper.unmount()

        // Remount with same props
        wrapper = mountActions(props)
        expect((wrapper.vm as unknown as { selectedTaskRunId: string }).selectedTaskRunId).toBe("tr-2")
    })

    it("starts clean for a different execution id", async () => {
        const props1 = {
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: executionProps("ex-diff-1"),
        }

        const wrapper1 = mountActions(props1)
        const iter2 = wrapper1.findAll("[data-test='task-run-iteration']").find(w => w.text().includes("Iter 2"))
        await iter2!.trigger("click")
        expect((wrapper1.vm as unknown as { selectedTaskRunId: string }).selectedTaskRunId).toBe("tr-2")

        // Use a new execution id, but same task
        const props2 = {
            taskRun: {id: "tr-1", taskId: "task-1", state: state("SUCCESS")},
            taskRuns: [
                {id: "tr-1", taskId: "task-1", value: "Iter 1", state: state("SUCCESS")},
                {id: "tr-2", taskId: "task-1", value: "Iter 2", state: state("SUCCESS")},
            ],
            execution: executionProps("ex-diff-2"),
        }

        const wrapper2 = mountActions(props2)
        // Defaults to the first task run since it's a clean execution id
        expect((wrapper2.vm as unknown as { selectedTaskRunId: string }).selectedTaskRunId).toBe("tr-1")
    })

    it("does not offer fix with AI to a user who cannot use the copilot", () => {
        useAuthStore().user = {hasAny: () => false, isAllowed: () => true} as never

        const wrapper = mountActions({
            taskRun: {id: "tr-failed", taskId: "task-failed", state: state("FAILED"), attempts: [{state: state("FAILED")}]},
            execution: executionProps("ex-failed"),
        })

        expect(wrapper.find(".fix-with-ai").exists()).toBe(false)
    })

    it("requests 100 logs when triggering fix with AI", async () => {
        const executionsStore = useExecutionsStore()
        executionsStore.loadLogs = vi.fn().mockResolvedValue([])

        const wrapper = mountActions({
            taskRun: {
                id: "tr-failed",
                taskId: "task-failed",
                state: state("FAILED"),
                attempts: [{state: state("FAILED")}],
            },
            execution: executionProps("ex-failed"),
        })

        const fixBtn = wrapper.find(".fix-with-ai")
        expect(fixBtn.exists()).toBe(true)
        await fixBtn.trigger("click")

        expect(executionsStore.loadLogs).toHaveBeenCalledWith({
            store: false,
            executionId: "ex-failed",
            filters: [
                {field: "taskRunId", operation: "EQUALS", value: "tr-failed"},
                {field: "level", operation: "GREATER_THAN_OR_EQUAL_TO", value: "ERROR"},
            ],
            size: 100,
        })
    })

    it("enables replay, replay with overrides, and change state for a single-attempt task when attemptIndex is omitted", () => {
        const wrapper = mountActionsWithMenu({
            taskRun: {id: "tr-1", taskId: "deliver", state: state("FAILED"), attempts: [{state: state("FAILED")}]},
            execution: {...executionProps("ex-single"), state: state("FAILED")},
        })

        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(true)
    })

    it("enables replay, replay with overrides, and change state for a restarted multi-attempt task when attemptIndex is omitted", () => {
        const wrapper = mountActionsWithMenu({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state("FAILED"),
                attempts: [{state: state("FAILED")}, {state: state("FAILED")}],
            },
            execution: {...executionProps("ex-restart"), state: state("FAILED")},
        })

        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(true)
    })

    it.each([
        ["FAILED", true],
        ["SUCCESS", false],
    ] as const)("handles retried tasks with final state %s when attemptIndex is omitted", (finalState, expectsFixWithAi) => {
        const wrapper = mountActionsWithMenu({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state(finalState),
                attempts: [{state: state("FAILED")}, {state: state(finalState)}],
            },
            execution: {...executionProps(`ex-retry-${finalState}`), state: state(finalState)},
        })

        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(false)
        expect(wrapper.find("[data-test='task-run-actions-fix-error-with-ai-item']").exists()).toBe(expectsFixWithAi)
    })

    it("enables interrupt and disables terminal actions when the last attempt is running and attemptIndex is omitted", () => {
        const wrapper = mountActionsWithMenu({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state("RUNNING"),
                attempts: [{state: state("FAILED")}, {state: state("RUNNING")}],
            },
            execution: {...executionProps("ex-running"), state: state("RUNNING")},
        })

        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(true)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(true)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(true)
    })

    it("resolves attemptIndex to 0 when attempts is empty or absent", () => {
        const emptyAttempts = mountActionsWithMenu({
            taskRun: {id: "tr-empty", taskId: "deliver", state: state("CREATED"), attempts: []},
            execution: {...executionProps("ex-empty"), state: state("FAILED")},
        })
        const noAttempts = mountActionsWithMenu({
            taskRun: {id: "tr-none", taskId: "deliver", state: state("FAILED")},
            execution: {...executionProps("ex-none"), state: state("FAILED")},
        })

        expect((emptyAttempts.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(0)
        expect((noAttempts.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(0)
        expect(isDisabled(noAttempts, "[data-test='restart-action']")).toBe(false)
        expect(isDisabled(noAttempts, "[data-test='replay-with-overrides']")).toBe(false)
        expect(isDisabled(noAttempts, "[data-test='change-status-item']")).toBe(false)
    })

    it("reactively updates to the new last attempt when another attempt arrives", async () => {
        const wrapper = mountActionsWithMenu({
            taskRun: {id: "tr-1", taskId: "deliver", state: state("FAILED"), attempts: [{state: state("FAILED")}]},
            execution: {...executionProps("ex-live"), state: state("RUNNING")},
        })

        expect((wrapper.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(0)
        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(true)

        await wrapper.setProps({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state("RUNNING"),
                attempts: [{state: state("FAILED")}, {state: state("RUNNING")}],
            },
        })

        expect((wrapper.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(1)
        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(false)

        await wrapper.setProps({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state("FAILED"),
                attempts: [{state: state("FAILED")}, {state: state("FAILED")}],
            },
            execution: {...executionProps("ex-live"), state: state("FAILED")},
        })

        expect((wrapper.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(1)
        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(false)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(false)
    })

    it("keeps replay, replay with overrides, change state, and interrupt disabled when an explicit older attemptIndex is passed", () => {
        const wrapper = mountActionsWithMenu({
            taskRun: {
                id: "tr-1",
                taskId: "deliver",
                state: state("FAILED"),
                attempts: [{state: state("FAILED")}, {state: state("FAILED")}],
            },
            execution: {...executionProps("ex-older"), state: state("FAILED")},
            attemptIndex: 0,
        })

        expect((wrapper.vm as unknown as {currentAttemptIndex: number}).currentAttemptIndex).toBe(0)
        expect(isDisabled(wrapper, "[data-test='restart-action']")).toBe(true)
        expect(isDisabled(wrapper, "[data-test='replay-with-overrides']")).toBe(true)
        expect(isDisabled(wrapper, "[data-test='change-status-item']")).toBe(true)
        expect(isDisabled(wrapper, "[data-test='interrupt-item']")).toBe(true)
    })
})
