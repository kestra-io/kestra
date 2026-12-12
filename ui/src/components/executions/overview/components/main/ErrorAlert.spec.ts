import {afterAll, beforeEach, describe, expect, it, vi} from "vitest"
import {setActivePinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import ErrorAlert from "./ErrorAlert.vue"
import {useExecutionsStore, type Execution} from "../../../../../stores/executions"
import {i18nMount} from "../../../../../../tests/unit/i18nMount"
import {routedPinia} from "../../../../../../tests/unit/memoryRouter"

const messages = {
    execution_failed: "Execution failed!",
    "last error was": "Last error was",
    errorLogs: "Error logs",
    expand: "Expand",
    collapse: "Collapse",
}

const execution = {id: "e1", namespace: "ns", flowId: "flow", kind: "NORMAL", state: {current: "FAILED"}} as unknown as Execution

// Newest first, as the server answers the paginated `sort=timestamp:desc` request.
const errorLogs = ["APAC", "JP", "ANZ", "LATAM"].map((region, index) => ({
    level: "ERROR",
    taskId: "reconcile",
    timestamp: `2026-10-14T11:55:49.${705 - index}Z`,
    message: `Ledger ${region} is off`,
}))

const deferred = () => {
    let resolve!: (value: unknown) => void
    let reject!: (reason: unknown) => void
    const promise = new Promise((res, rej) => {
        resolve = res
        reject = rej
    })
    return {promise: promise as never, resolve, reject}
}

const mountAlert = () => i18nMount(ErrorAlert, {
    messages,
    props: {execution},
    global: {
        stubs: {
            RouterLink: {props: ["to"], template: "<a :data-execution=\"to.params.id\"><slot /></a>"},
            LogLine: {props: ["log"], template: "<div class=\"log-line\">{{ log.message }}</div>"},
        },
    },
})

describe("ErrorAlert", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
        vi.spyOn(useExecutionsStore(), "loadLogs").mockResolvedValue(errorLogs as never)
    })

    afterAll(() => localStorage.clear())

    it("requests only the 4 newest error logs from the server", async () => {
        // Given
        const loadLogs = vi.spyOn(useExecutionsStore(), "loadLogs").mockResolvedValue(errorLogs as never)

        // When
        mountAlert()
        await flushPromises()

        // Then
        expect(loadLogs).toHaveBeenCalledWith(expect.objectContaining({
            store: false,
            executionId: "e1",
            size: 4,
            sort: ["timestamp:desc"],
        }))
    })

    it("ends the expanded view with the error the collapsed preview quotes", async () => {
        // Given
        const wrapper = mountAlert()
        await flushPromises()
        expect(wrapper.find(".error-preview").text()).toContain("Ledger APAC is off")

        // When
        await wrapper.find("[data-test=\"error-alert-toggle\"]").trigger("click")

        // Then
        const lines = wrapper.findAll(".log-line").map(line => line.text())
        expect(lines).toEqual(["Ledger LATAM is off", "Ledger ANZ is off", "Ledger JP is off", "Ledger APAC is off"])
    })

    it.each(["NORMAL", "PLAYGROUND"])("loads errors by execution ID without excluding %s logs with a kind filter", async (kind) => {
        const loadLogs = vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(async ({filters}) =>
            filters?.some(filter => filter.field === "kind") ? [] : errorLogs as never,
        )
        const wrapper = i18nMount(ErrorAlert, {
            messages,
            props: {execution: {...execution, kind} as Execution},
            global: {stubs: {LogLine: true}},
        })
        await flushPromises()

        expect(loadLogs).toHaveBeenCalledWith(expect.objectContaining({
            executionId: "e1",
            filters: [{field: "level", operation: "GREATER_THAN_OR_EQUAL_TO", value: "ERROR"}],
        }))
        expect(wrapper.text()).toContain("Ledger APAC is off")
    })

    it("quotes the error of the task that failed first rather than a later error handler's log", async () => {
        const failed = (id: string, date: string) => ({id, state: {current: "FAILED", histories: [{state: "RUNNING", date: "2026-10-14T11:55:00Z"}, {state: "FAILED", date}]}})
        const failingExecution = {
            ...execution,
            taskRunList: [
                failed("parent", "2026-10-14T11:55:03Z"),
                failed("boom", "2026-10-14T11:55:01Z"),
                {id: "on_error", state: {current: "SUCCESS", histories: [{state: "SUCCESS", date: "2026-10-14T11:55:02Z"}]}},
            ],
        } as unknown as Execution
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(async ({filters}) =>
            (filters?.some(filter => filter.field === "taskRunId" && filter.value === "boom")
                ? [{level: "ERROR", taskId: "boom", message: "The real reason it failed"}]
                : [{level: "ERROR", taskId: "on_error", message: "error branch ran"}]) as never,
        )

        const wrapper = i18nMount(ErrorAlert, {messages, props: {execution: failingExecution}, global: {stubs: {LogLine: true}}})
        await flushPromises()

        expect(wrapper.find(".error-preview").text()).toContain("The real reason it failed")
    })

    it("collapses and empties the card on switch, then quotes and links the new execution", async () => {
        const e2 = deferred()
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(({executionId}) =>
            executionId === "e2" ? e2.promise : Promise.resolve(errorLogs as never),
        )
        const wrapper = mountAlert()
        await flushPromises()
        await wrapper.find("[data-test=\"error-alert-toggle\"]").trigger("click")
        expect(wrapper.find("[data-execution]").attributes("data-execution")).toBe("e1")

        await wrapper.setProps({execution: {...execution, id: "e2"} as Execution})
        await flushPromises()
        expect(wrapper.find(".body").exists()).toBe(false)

        e2.resolve(errorLogs.map(log => ({...log, message: `e2 ${log.message}`})))
        await flushPromises()
        const toggle = wrapper.find("[data-test=\"error-alert-toggle\"]")
        expect(toggle.attributes("aria-expanded")).toBe("false")
        expect(wrapper.find(".error-preview").text()).toContain("e2 Ledger APAC is off")
        await toggle.trigger("click")
        expect(wrapper.find("[data-execution]").attributes("data-execution")).toBe("e2")
    })

    it("ignores the previous execution's errors when they arrive after the switch", async () => {
        const e1 = deferred()
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(({executionId}) =>
            executionId === "e1" ? e1.promise : Promise.resolve([{level: "ERROR", taskId: "fail", message: "e2 failure reason"}] as never),
        )
        const wrapper = mountAlert()
        await wrapper.setProps({execution: {...execution, id: "e2"} as Execution})
        await flushPromises()

        e1.resolve([{level: "ERROR", taskId: "fail", message: "e1 failure reason"}])
        await flushPromises()

        expect(wrapper.find(".error-preview").text()).toContain("e2 failure reason")
    })

    it("keeps a late failure for the previous execution out of the global toast", async () => {
        const e1 = deferred()
        vi.spyOn(useExecutionsStore(), "loadLogs").mockImplementation(({executionId}) =>
            executionId === "e1" ? e1.promise : Promise.resolve(errorLogs as never),
        )
        const wrapper = mountAlert()
        await wrapper.setProps({execution: {...execution, id: "e2"} as Execution})
        await flushPromises()

        const error: {status: number, __kestra_handled?: boolean} = {status: 500}
        e1.reject(error)
        await flushPromises()

        expect(error.__kestra_handled).toBe(true)
    })

    it("keeps the failure title visible when error logs are unavailable", async () => {
        vi.spyOn(useExecutionsStore(), "loadLogs").mockResolvedValue([])
        const wrapper = mountAlert()
        await flushPromises()

        expect(wrapper.text()).toContain("Execution failed!")
        expect(wrapper.find("[data-test=error-alert-toggle]").exists()).toBe(false)
    })
    it("names the toggle and reports whether the logs are shown", async () => {
        // Given
        const wrapper = mountAlert()
        await flushPromises()
        const toggle = () => wrapper.find("[data-test=\"error-alert-toggle\"]")
        expect(toggle().attributes("aria-label")).toBe("Expand")
        expect(toggle().attributes("aria-expanded")).toBe("false")

        // When
        await toggle().trigger("click")

        // Then
        expect(toggle().attributes("aria-label")).toBe("Collapse")
        expect(toggle().attributes("aria-expanded")).toBe("true")
    })
})
