import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem from "@kestra-io/design-system"
import {i18nMount} from "../../../tests/unit/i18nMount"
import ExecutionLogs from "./Logs.vue"
import {useExecutionsStore} from "../../stores/executions"
import {storageKeys} from "../../utils/constants"

const {route} = vi.hoisted(() => ({
    route: {query: {} as Record<string, string>, params: {}, name: "executions/update"},
}))

vi.mock("vue-router", () => ({
    useRoute: () => route,
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}))

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({
        get: vi.fn().mockResolvedValue({data: {results: [], total: 0}}),
        post: vi.fn().mockResolvedValue({data: {}}),
    }),
}))

type FakeEventSource = {
    close: ReturnType<typeof vi.fn>
    onmessage: ((event: MessageEvent) => void) | null
    onerror: (() => void) | null
}

describe("executions/Logs stream state watcher", () => {
    const mounted: VueWrapper[] = []

    function mountRawLogs(initialState: string) {
        const store = useExecutionsStore()
        const sources: FakeEventSource[] = []
        const loadLogs = vi.fn().mockResolvedValue([])
        const followLogs = vi.fn().mockImplementation(async () => {
            const source: FakeEventSource = {close: vi.fn(), onmessage: null, onerror: null}
            sources.push(source)
            return source as unknown as EventSource
        })

        store.flow = {id: "hello", namespace: "ns", tasks: []} as never
        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: initialState}} as never
        store.loadLogs = loadLogs as typeof store.loadLogs
        store.followLogs = followLogs as typeof store.followLogs

        const wrapper = i18nMount(ExecutionLogs, {
            global: {
                plugins: [KestraDesignSystem],
                stubs: {
                    KSFilter: true,
                    TaskRunDetails: true,
                    Restart: true,
                    LogDisplaySettings: true,
                    LoopMergedLogs: true,
                    ExecutionSummaryCard: true,
                    DynamicScroller: true,
                    DynamicScrollerItem: true,
                },
            },
        })
        mounted.push(wrapper)

        return {wrapper, store, loadLogs, followLogs, sources}
    }

    beforeEach(() => {
        setActivePinia(createPinia())
        localStorage.setItem(storageKeys.LOGS_VIEW_TYPE, "true")
    })

    afterEach(() => {
        mounted.splice(0).forEach(wrapper => wrapper.unmount())
        vi.restoreAllMocks()
        localStorage.clear()
        route.query = {}
    })

    test("closes active SSE on RESTARTED, streams once through running transitions, and reloads logs on completion", async () => {
        const {store, loadLogs, followLogs, sources} = mountRawLogs("RUNNING")
        await flushPromises()

        expect(followLogs).toHaveBeenCalledTimes(1)
        expect(loadLogs).not.toHaveBeenCalled()

        // Same-id running sub-state update while raw log SSE is open must not start a duplicate stream.
        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "PAUSED"}} as never
        await flushPromises()
        expect(followLogs).toHaveBeenCalledTimes(1)
        expect(sources[0].close).not.toHaveBeenCalled()

        // Completing then restarting moves to RESTARTED, closing SSE without fetching stale REST logs.
        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "FAILED"}} as never
        await flushPromises()
        expect(sources[0].close).toHaveBeenCalledTimes(1)
        expect(loadLogs).toHaveBeenCalledTimes(1)

        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "RESTARTED"}} as never
        await flushPromises()
        expect(loadLogs).toHaveBeenCalledTimes(1)
        expect(followLogs).toHaveBeenCalledTimes(1)

        // Entering RUNNING after RESTARTED opens a new SSE stream; completion closes it and loads logs.
        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "RUNNING"}} as never
        await flushPromises()
        expect(followLogs).toHaveBeenCalledTimes(2)

        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "SUCCESS"}} as never
        await flushPromises()
        expect(sources[1].close).toHaveBeenCalledTimes(1)
        expect(loadLogs).toHaveBeenCalledTimes(2)
    })

    test("reloads temporal logs when a fast restart skips straight from RESTARTED to SUCCESS", async () => {
        const {store, loadLogs, followLogs} = mountRawLogs("FAILED")
        await flushPromises()

        expect(loadLogs).toHaveBeenCalledTimes(1)
        expect(followLogs).not.toHaveBeenCalled()

        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "RESTARTED"}} as never
        await flushPromises()
        expect(loadLogs).toHaveBeenCalledTimes(1)

        store.execution = {id: "exec-1", namespace: "ns", flowId: "hello", state: {current: "SUCCESS"}} as never
        await flushPromises()
        expect(loadLogs).toHaveBeenCalledTimes(2)
        expect(followLogs).not.toHaveBeenCalled()
    })

    test("closes SSE when toggling out of raw view while running and resumes when toggling back", async () => {
        const {wrapper, followLogs, sources} = mountRawLogs("RUNNING")
        await flushPromises()
        expect(followLogs).toHaveBeenCalledTimes(1)

        await wrapper.get("[data-test='logs-toggle-view-type']").trigger("click")
        await flushPromises()
        expect(sources[0].close).toHaveBeenCalledTimes(1)
        expect(followLogs).toHaveBeenCalledTimes(1)

        await wrapper.get("[data-test='logs-toggle-view-type']").trigger("click")
        await flushPromises()
        expect(followLogs).toHaveBeenCalledTimes(2)
    })
})

