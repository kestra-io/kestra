import {beforeEach, describe, expect, it, vi} from "vitest"
import {setActivePinia} from "pinia"
import {effectScope, nextTick, ref} from "vue"
import {useFirstFailure} from "./useFirstFailure"
import {useExecutionsStore, type Execution} from "../stores/executions"
import {routedPinia} from "../../tests/unit/memoryRouter"

const failedExecution = (id: string, taskRunId = "tr-1"): Execution => ({
    id,
    namespace: "ns",
    flowId: "flow",
    state: {current: "FAILED"},
    taskRunList: [{id: taskRunId, taskId: "reconcile", state: {current: "FAILED"}}],
} as unknown as Execution)

const flush = async () => {
    await nextTick()
    await Promise.resolve()
    await Promise.resolve()
}

describe("useFirstFailure", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
    })

    it("asks for the error logs of the failed task run only", async () => {
        // Given
        const store = useExecutionsStore()
        const loadLogs = vi.spyOn(store, "loadLogs").mockResolvedValue([{taskRunId: "tr-1", message: "boom `x`"}] as never)

        // When
        const {message} = effectScope().run(() => useFirstFailure(() => failedExecution("e1")))!
        await flush()

        // Then
        expect(loadLogs).toHaveBeenCalledWith(expect.objectContaining({
            executionId: "e1",
            filters: expect.arrayContaining([
                {field: "taskRunId", operation: "EQUALS", value: "tr-1"},
                {field: "level", operation: "GREATER_THAN_OR_EQUAL_TO", value: "ERROR"},
            ]),
        }))
        expect(message.value).toBe("boom x")
    })

    it.each(["NORMAL", "PLAYGROUND"])("does not restrict %s execution errors by log kind", async (kind) => {
        const loadLogs = vi.spyOn(useExecutionsStore(), "loadLogs").mockResolvedValue([{taskRunId: "tr-1", message: "boom"}] as never)
        const scope = effectScope()
        const result = scope.run(() => useFirstFailure({...failedExecution("e1"), kind} as Execution))!
        await flush()

        expect(loadLogs).toHaveBeenCalledWith({
            store: false,
            executionId: "e1",
            filters: [
                {field: "level", operation: "GREATER_THAN_OR_EQUAL_TO", value: "ERROR"},
                {field: "taskRunId", operation: "EQUALS", value: "tr-1"},
            ],
        })
        expect(result.message.value).toBe("boom")
        expect(result.logsRoute.value.query).toEqual({"filters[taskRunId][EQUALS]": "tr-1"})
        scope.stop()
    })
    it("shows a sub-execution link as its execution id instead of raw link markup", async () => {
        // Given
        const store = useExecutionsStore()
        vi.spyOn(store, "loadLogs").mockResolvedValue([{
            taskRunId: "tr-1",
            message: "Loop iteration 2 ended in FAILED in sub-execution [[link execution=\"6NlmY8\" flowId=\"monthly_close\" namespace=\"company.finance\"]]",
        }] as never)

        // When
        const {message} = effectScope().run(() => useFirstFailure(() => failedExecution("e1")))!
        await flush()

        // Then
        expect(message.value).toBe("Loop iteration 2 ended in FAILED in sub-execution 6NlmY8")
    })

    it("hides the Java exception class name from the failure banner", async () => {
        // Given
        const store = useExecutionsStore()
        vi.spyOn(store, "loadLogs").mockResolvedValue([{
            taskRunId: "tr-1",
            message: "Last error was: io.kestra.core.models.tasks.runners.TaskException: Command failed with exit code 1",
        }] as never)

        // When
        const {message} = effectScope().run(() => useFirstFailure(() => failedExecution("e1")))!
        await flush()

        // Then
        expect(message.value).toBe("Last error was: Command failed with exit code 1")
    })

    it("does not borrow an error log from another task run", async () => {
        // Given
        const store = useExecutionsStore()
        vi.spyOn(store, "loadLogs").mockResolvedValue([{taskRunId: "other", message: "unrelated"}] as never)

        // When
        const {message} = effectScope().run(() => useFirstFailure(() => failedExecution("e1")))!
        await flush()

        // Then
        expect(message.value).toBeUndefined()
    })

    it("drops a response that arrives after the execution changed", async () => {
        // Given
        const store = useExecutionsStore()
        let resolveFirst: (logs: unknown[]) => void = () => {}
        vi.spyOn(store, "loadLogs")
            .mockImplementationOnce(() => new Promise((resolve) => { resolveFirst = resolve }) as never)
            .mockResolvedValueOnce([{taskRunId: "tr-2", message: "second"}] as never)
        const current = ref(failedExecution("e1", "tr-1"))
        const {message} = effectScope().run(() => useFirstFailure(current))!
        await flush()

        // When
        current.value = failedExecution("e2", "tr-2")
        await flush()
        resolveFirst([{taskRunId: "tr-1", message: "first"}])
        await flush()

        // Then
        expect(message.value).toBe("second")
    })

    it("stays idle while disabled", async () => {
        // Given
        const store = useExecutionsStore()
        const loadLogs = vi.spyOn(store, "loadLogs")

        // When
        const {failedTaskRun} = effectScope().run(() => useFirstFailure(() => failedExecution("e1"), false))!
        await flush()

        // Then
        expect(failedTaskRun.value?.id).toBe("tr-1")
        expect(loadLogs).not.toHaveBeenCalled()
    })
})
