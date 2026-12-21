import {afterAll, afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {createPinia} from "pinia"
import {nextTick, reactive} from "vue"
import KestraDesignSystem, {KsExecutionStatus} from "@kestra-io/design-system"
import {memoryRouter} from "../../../tests/unit/memoryRouter"

const store = vi.hoisted(() => ({
    executions: {} as {
        execution: {id: string; state: {current: string}} | undefined
        logs: unknown
        loadLogs: ReturnType<typeof vi.fn>
        reusedLogsOf: ReturnType<typeof vi.fn>
        isReusedTaskRun: ReturnType<typeof vi.fn>
        reusedTaskRunSourceOf: ReturnType<typeof vi.fn>
        followLogs: ReturnType<typeof vi.fn>
        loadFlowForExecution: ReturnType<typeof vi.fn>
        subscribeToExecution: ReturnType<typeof vi.fn>
    },
}))

vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => store.executions,
}))
vi.mock("../../stores/core", () => ({
    useCoreStore: () => ({message: undefined}),
}))
vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({}),
}))
vi.mock("@kestra-io/kestra-sdk/outputs", () => ({
    taskRunOutputs: vi.fn().mockResolvedValue({}),
    taskOutputsInformation: vi.fn().mockResolvedValue([]),
}))
const scrollerMocks = vi.hoisted(() => ({
    scrollToItemCalls: [] as {taskRunId?: string; index: number; options?: unknown}[],
    scrollToItem: vi.fn(),
}))

vi.mock("vue-virtual-scroller", async () => {
    const {defineComponent, h} = await import("vue")

    return {
        DynamicScroller: defineComponent({
            inheritAttrs: true,
            props: ["items"],
            setup(props, {attrs, slots, expose}) {
                const scrollToItem = vi.fn((index: number, options?: unknown) => {
                    const taskRunId = attrs["data-scroll-key"]
                    if (typeof taskRunId === "string") {
                        scrollerMocks.scrollToItemCalls.push({taskRunId, index, options})
                    }
                    scrollerMocks.scrollToItem(index, options)
                })
                expose({
                    scrollToItem,
                })

                return () => h("div", attrs, [
                    ...(slots.before ? [slots.before()] : []),
                    ...(props.items ?? []).map((item: unknown, index: number) =>
                        slots.default?.({item, index, active: true}),
                    ),
                ])
            },
        }),
        DynamicScrollerItem: defineComponent({
            inheritAttrs: false,
            setup(_, {slots}) {
                return () => slots.default?.()
            },
        }),
    }
})

import {taskRunOutputs} from "@kestra-io/kestra-sdk/outputs"
import TaskRunDetails from "./TaskRunDetails.vue"
import TaskRunLoopProgress from "./TaskRunLoopProgress.vue"

const i18n = createI18n({legacy: false, globalInjection: true, locale: "en", messages: {en: {}}})

const execution = (id: string, state: string) => ({
    id,
    namespace: "company.team",
    flowId: "simple-dag",
    flowRevision: 1,
    kind: "PLAYGROUND",
    state: {current: state},
    // Kept empty so the component's root `v-if` renders nothing: this spec drives the
    // log-loading watcher, not the taskrun list.
    taskRunList: [],
})

const executionWithTaskRuns = (id: string) => ({
    ...execution(id, "FAILED"),
    taskRunList: [
        {
            id: "tr-failed",
            taskId: "first",
            state: {current: "FAILED"},
            attempts: [{state: {current: "FAILED"}}],
        },
        {
            id: "tr-success",
            taskId: "second",
            state: {current: "SUCCESS"},
            attempts: [{state: {current: "SUCCESS"}}],
        },
    ],
})
const logsFor = (id: string) => [{level: "INFO", taskRunId: "tr-1", message: `log of ${id}`}]

function mountDetails(props: {targetExecutionId?: string} = {}) {
    return mount(TaskRunDetails, {
        props: {targetFlow: {id: "simple-dag", namespace: "company.team", disabled: false, draft: false, deleted: false, tasks: []}, ...props},
        global: {plugins: [i18n, KestraDesignSystem, memoryRouter(), createPinia()]},
    })
}

describe("TaskRunDetails log loading across executions", () => {
    let openedStreams: string[]

    afterEach(() => {
        vi.mocked(taskRunOutputs).mockReset().mockResolvedValue({})
        vi.useRealTimers()
    })

    // `useLogDisplay` seeds its display settings into localStorage when the component is imported.
    afterAll(() => {
        localStorage.clear()
    })

    beforeEach(() => {
        vi.useFakeTimers()
        openedStreams = []
        scrollerMocks.scrollToItemCalls = []
        scrollerMocks.scrollToItem.mockClear()
        store.executions = reactive({
            execution: undefined,
            logs: undefined,
            loadLogs: vi.fn(({executionId}: {executionId: string}) => Promise.resolve(logsFor(executionId))),
            reusedLogsOf: vi.fn(() => []),
            isReusedTaskRun: vi.fn(() => false),
            reusedTaskRunSourceOf: vi.fn(() => undefined),
            followLogs: vi.fn(({id}: {id: string}) => {
                openedStreams.push(id)
                return Promise.resolve({close: vi.fn(), onmessage: null, onerror: null})
            }),
            loadFlowForExecution: vi.fn().mockResolvedValue({id: "simple-dag"}),
            subscribeToExecution: vi.fn(() => ({close: vi.fn()})),
        })
    })

    it("shouldCloseChildExecutionSubscriptionWhenItsLogViewerIsUnmounted", async () => {
        const wrapper = mountDetails({targetExecutionId: "child-a"})
        await flushPromises()
        expect(store.executions.subscribeToExecution).toHaveBeenCalledWith("child-a", expect.any(Object))
        const subscription = store.executions.subscribeToExecution.mock.results[0].value

        wrapper.unmount()

        expect(subscription.close).toHaveBeenCalledOnce()
        vi.runOnlyPendingTimers()
        expect(vi.getTimerCount()).toBe(0)
    })

    it("shouldNotFollowChildLogsWhenItsFlowLoadsAfterTheViewerIsUnmounted", async () => {
        let resolveFlow!: (flow: {id: string}) => void
        store.executions.loadFlowForExecution.mockReturnValue(new Promise(resolve => {resolveFlow = resolve}))
        const wrapper = mountDetails({targetExecutionId: "child-a"})
        await wrapper.setProps({targetFlow: undefined})
        store.executions.subscribeToExecution.mock.calls[0][1].onExecution(execution("child-a", "RUNNING"))
        await flushPromises()

        wrapper.unmount()
        resolveFlow({id: "simple-dag"})
        await flushPromises()

        expect(store.executions.followLogs).not.toHaveBeenCalled()
    })

    it("shouldCloseALogStreamThatOpensAfterTheViewerIsUnmounted", async () => {
        const stream = {close: vi.fn(), onmessage: null, onerror: null}
        let resolveStream!: (value: typeof stream) => void
        store.executions.followLogs.mockReturnValue(new Promise(resolve => {resolveStream = resolve}))
        store.executions.execution = execution("child-a", "RUNNING")
        const wrapper = mountDetails()
        await flushPromises()

        wrapper.unmount()
        resolveStream(stream)
        await flushPromises()

        expect(stream.close).toHaveBeenCalledOnce()
    })

    it("shouldLoadChildLogsWithoutParentTaskFiltersWhenFollowingASubflowExecution", async () => {
        store.executions.execution = execution("parent", "SUCCESS")
        const wrapper = mountDetails({targetExecutionId: "child-a"})
        await wrapper.setProps({targetFlow: undefined})
        const callbacks = store.executions.subscribeToExecution.mock.calls[0][1]

        callbacks.onExecution(execution("child-a", "SUCCESS"))
        await flushPromises()

        expect(store.executions.loadFlowForExecution).toHaveBeenCalledWith(expect.objectContaining({store: false, flowId: "simple-dag"}))
        expect(store.executions.loadLogs).toHaveBeenCalledWith({
            executionId: "child-a",
            filters: [
                {field: "level", operation: "GREATER_THAN_OR_EQUAL_TO", value: "INFO"},
                {field: "kind", operation: "IN", value: "PLAYGROUND"},
            ],
        })
        const vm = wrapper.vm as unknown as {filteredLogs: unknown[]}
        expect(vm.filteredLogs).toEqual(logsFor("child-a"))
        wrapper.unmount()
    })

    /**
     * Regression test for kestra-io/kestra#14018: a playground re-run lands while the previous
     * execution's log stream is still inside its two-second grace period. The `!logsSSE` guards
     * used to read that stream as "these logs are already covered", so the new execution's logs
     * were never fetched and its taskruns rendered with empty consoles.
     */
    it("should load the new execution logs when re-run before the previous stream is closed", async () => {
        store.executions.execution = execution("exec-1", "RUNNING")
        mountDetails()
        await flushPromises()
        expect(openedStreams).toEqual(["exec-1"])

        store.executions.execution = {...execution("exec-1", "SUCCESS")}
        await nextTick()
        await flushPromises()

        // Re-run inside the grace period, so exec-1's stream is still open.
        vi.advanceTimersByTime(500)
        store.executions.execution = execution("exec-2", "RESTARTED")
        await nextTick()
        await flushPromises()

        expect(store.executions.loadLogs).toHaveBeenCalledWith(
            expect.objectContaining({executionId: "exec-2"}),
        )
    })

    it("should drop the previous execution logs when the followed execution changes", async () => {
        store.executions.execution = execution("exec-1", "SUCCESS")
        const wrapper = mountDetails()
        await flushPromises()
        const vm = wrapper.vm as unknown as {filteredLogs: unknown[]}
        expect(vm.filteredLogs).toEqual([{level: "INFO", taskRunId: "tr-1", message: "log of exec-1"}])

        store.executions.loadLogs.mockReturnValue(new Promise(() => {}))
        store.executions.execution = execution("exec-2", "RESTARTED")
        await nextTick()
        await flushPromises()

        expect(vm.filteredLogs).toEqual([])
    })

    /**
     * A replay starts in RESTARTED, which is not a running state, so the grace-period close is
     * armed before the execution reaches RUNNING. Left pending it closed the stream that had
     * just been opened for that same execution, two seconds into the run.
     */
    it("should keep the stream open when the execution reaches running after a restarted state", async () => {
        store.executions.execution = execution("exec-1", "RESTARTED")
        mountDetails()
        await flushPromises()

        store.executions.execution = execution("exec-1", "RUNNING")
        await nextTick()
        await flushPromises()
        expect(openedStreams).toEqual(["exec-1"])

        const stream = await store.executions.followLogs.mock.results[0].value
        vi.advanceTimersByTime(5000)
        expect(stream.close).not.toHaveBeenCalled()
    })

    it("should close the execution subscription when it unmounts", async () => {
        const wrapper = mountDetails({targetExecutionId: "exec-sub"})
        await flushPromises()
        const subscription = store.executions.subscribeToExecution.mock.results[0].value

        wrapper.unmount()

        expect(subscription.close).toHaveBeenCalledOnce()
    })

    it("should show the logs of an execution that failed before any task run", async () => {
        store.executions.loadLogs.mockResolvedValue([
            {level: "ERROR", message: "Execution is FAILED due to concurrency limit exceeded"},
            {level: "INFO", taskRunId: "tr-other", message: "log of another task run"},
        ])
        store.executions.execution = execution("exec-1", "FAILED")
        const wrapper = mountDetails()
        await flushPromises()

        const block = wrapper.find("[data-test=\"execution-logs\"]")
        expect(block.text()).toContain("concurrency limit exceeded")
        expect(block.text()).not.toContain("another task run")
        expect(wrapper.emitted("log-indices-by-level")?.at(-1)).toEqual([{ERROR: ["-1/0"]}])
    })

    it("should mark the task runs a replay reused and show the logs it carried over for them", async () => {
        store.executions.loadLogs.mockResolvedValue([])
        store.executions.isReusedTaskRun.mockImplementation((executionId: string, taskRunId: string) => executionId === "exec-2" && taskRunId === "tr-a2")
        store.executions.reusedLogsOf.mockImplementation((executionId: string) => executionId === "exec-2"
            ? [{level: "INFO", taskRunId: "tr-a2", attemptNumber: 0, timestamp: "2026-01-01T00:00:00Z", message: "a ran"}]
            : [])
        store.executions.execution = {
            ...execution("exec-2", "SUCCESS"),
            taskRunList: [{id: "tr-a2", taskId: "a", state: {current: "SUCCESS"}, attempts: [{state: {current: "SUCCESS"}}]}],
        } as ReturnType<typeof execution>
        const wrapper = mountDetails()
        await flushPromises()

        expect(store.executions.reusedLogsOf).toHaveBeenCalledWith("exec-2", {value: "INFO", direction: "min"})
        expect(wrapper.emitted("log-indices-by-level")?.at(-1)).toEqual([{INFO: ["0/0"]}])
        expect(wrapper.find("[data-test=\"task-run-reused\"]").text()).toBe("reused_task_run.label")
    })

    it("should repeat the task status in the attempt row only when the task ran more than once", async () => {
        store.executions.loadLogs.mockResolvedValue([
            {level: "INFO", taskRunId: "tr-once", attemptNumber: 0, message: "once"},
            {level: "INFO", taskRunId: "tr-retried", attemptNumber: 1, message: "retried"},
        ])
        store.executions.execution = {
            ...execution("exec-1", "SUCCESS"),
            taskRunList: [
                {id: "tr-once", taskId: "once", state: {current: "SUCCESS"}, attempts: [{state: {current: "SUCCESS"}}]},
                {id: "tr-retried", taskId: "retried", state: {current: "SUCCESS"}, attempts: [{state: {current: "FAILED"}}, {state: {current: "SUCCESS"}}]},
            ],
        } as ReturnType<typeof execution>
        const wrapper = mountDetails()
        await flushPromises()

        expect(wrapper.findAllComponents(KsExecutionStatus)).toHaveLength(3)
    })

    it("should scroll failed task logs to the bottom when subsequent task runs exist", async () => {
        store.executions.loadLogs.mockResolvedValue([
            {
                level: "INFO",
                taskRunId: "tr-failed",
                attemptNumber: 0,
                message: "first log line",
            },
            {
                level: "ERROR",
                taskRunId: "tr-failed",
                attemptNumber: 0,
                message: "final error line",
            },
        ])
        store.executions.execution = executionWithTaskRuns("exec-1") as never
        const wrapper = mountDetails()
        await flushPromises()
        await nextTick()
        await flushPromises()

        expect(scrollerMocks.scrollToItemCalls).toContainEqual({taskRunId: "tr-failed", index: 1, options: {align: "end"}})

        wrapper.unmount()
    })

    it("should keep refreshing the loop progress after the execution failed while iterations are still running", async () => {
        let loopOutputs = {iterationCount: 4, runningIterations: 2, terminatedIterations: {FAILED: 1, SUCCESS: 1}}
        vi.mocked(taskRunOutputs).mockImplementation(() => Promise.resolve(loopOutputs))
        store.executions.execution = {
            ...execution("exec-1", "FAILED"),
            taskRunList: [{id: "tr-loop", taskId: "loop", state: {current: "FAILED"}, attempts: [{state: {current: "FAILED"}}]}],
        } as never
        const wrapper = mount(TaskRunDetails, {
            props: {targetFlow: {id: "simple-dag", namespace: "company.team", disabled: false, draft: false, deleted: false, tasks: [{id: "loop", type: "io.kestra.plugin.core.flow.Loop"}]}},
            global: {plugins: [i18n, KestraDesignSystem, memoryRouter(), createPinia()], stubs: {TaskIcon: true}},
        })
        await flushPromises()
        expect(wrapper.findComponent(TaskRunLoopProgress).text()).toContain("50.0%")

        loopOutputs = {iterationCount: 4, runningIterations: 1, terminatedIterations: {FAILED: 1, SUCCESS: 2}}
        await vi.advanceTimersByTimeAsync(10_000)
        expect(wrapper.findComponent(TaskRunLoopProgress).text()).toContain("75.0%")

        loopOutputs = {iterationCount: 4, runningIterations: 0, terminatedIterations: {FAILED: 1, SUCCESS: 3}}
        await vi.advanceTimersByTimeAsync(10_000)
        expect(wrapper.findComponent(TaskRunLoopProgress).text()).toContain("100.0%")

        const calls = vi.mocked(taskRunOutputs).mock.calls.length
        await vi.advanceTimersByTimeAsync(60_000)
        expect(vi.mocked(taskRunOutputs).mock.calls.length).toBe(calls)
        wrapper.unmount()
    })

    it("should keep refreshing the loop progress after one outputs request fails", async () => {
        let loopOutputs = {iterationCount: 4, runningIterations: 2, terminatedIterations: {FAILED: 1, SUCCESS: 1}}
        let failing = false
        vi.mocked(taskRunOutputs).mockImplementation(() => failing ? Promise.reject(new Error("502")) : Promise.resolve(loopOutputs))
        store.executions.execution = {
            ...execution("exec-1", "FAILED"),
            taskRunList: [{id: "tr-loop", taskId: "loop", state: {current: "FAILED"}, attempts: [{state: {current: "FAILED"}}]}],
        } as never
        const wrapper = mount(TaskRunDetails, {
            props: {targetFlow: {id: "simple-dag", namespace: "company.team", disabled: false, draft: false, deleted: false, tasks: [{id: "loop", type: "io.kestra.plugin.core.flow.Loop"}]}},
            global: {plugins: [i18n, KestraDesignSystem, memoryRouter(), createPinia()], stubs: {TaskIcon: true}},
        })
        await flushPromises()
        expect(wrapper.findComponent(TaskRunLoopProgress).text()).toContain("50.0%")

        failing = true
        await vi.advanceTimersByTimeAsync(10_000)

        failing = false
        loopOutputs = {iterationCount: 4, runningIterations: 0, terminatedIterations: {FAILED: 1, SUCCESS: 3}}
        await vi.advanceTimersByTimeAsync(10_000)
        expect(wrapper.findComponent(TaskRunLoopProgress).text()).toContain("100.0%")
        wrapper.unmount()
    })
})
