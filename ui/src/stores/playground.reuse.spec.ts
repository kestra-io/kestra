import {beforeEach, afterEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {nextTick, reactive} from "vue"
import {storageKeys} from "../utils/constants"
import {ReuseBlocker, ReuseMode} from "./playgroundReuse"

const graph = {nodes: [{task: {id: "b"}}], edges: []}
const previousFlow = {inputs: [], labels: [], variables: {greeting: "hello"}}
const flowAt = (revision: number, greeting: string) => ({id: "f", namespace: "ns", revision, inputs: [], labels: [], variables: {greeting}})

const flowStore = reactive({
    flow: {} as Record<string, unknown>,
    haveChange: false,
    flowErrors: undefined,
    isCreating: false,
    saveAsDraft: vi.fn(() => Promise.resolve()),
    loadGraph: vi.fn(() => Promise.resolve(graph)),
    loadFlow: vi.fn(() => Promise.resolve(previousFlow)),
})

const reused: Record<string, {taskRunIds: string[]; logs: unknown[]; source?: unknown}> = {}

const executionsStore = reactive({
    execution: undefined as Record<string, unknown> | undefined,
    flow: undefined,
    triggerExecution: vi.fn(),
    replayExecution: vi.fn(),
    loadExecution: vi.fn(),
    loadLogs: vi.fn(),
    reusedLogsOf: vi.fn((executionId: string) => reused[executionId]?.logs ?? []),
    setReusedTaskRuns: vi.fn((executionId: string, taskRunIds: string[], logs: unknown[], source?: unknown) => {
        reused[executionId] = {taskRunIds, logs, source}
    }),
    clearReusedTaskRuns: vi.fn(),
})

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}))
vi.mock("vue-i18n", () => ({useI18n: () => ({t: (key: string) => key})}))
vi.mock("./flow", () => ({useFlowStore: () => flowStore}))
vi.mock("./executions", () => ({useExecutionsStore: () => executionsStore}))
vi.mock("./fileExplorer", () => ({useFileExplorerStore: () => ({loadNodes: vi.fn()})}))
vi.mock("../utils/toast", () => ({useToast: () => ({confirm: vi.fn(), error: vi.fn()})}))
const graphUtils = vi.hoisted(() => ({
    areTasksIdenticalInGraphUntilTask: vi.fn(() => true),
    getNextTaskNodes: vi.fn(() => []),
}))
vi.mock("@kestra-io/topology/vue-flow-utils", () => graphUtils)
vi.mock("@kestra-io/kestra-sdk/flows", () => ({generateFlowGraph: vi.fn(() => Promise.resolve(graph))}))
vi.mock("../utils/flowGraph", () => ({toFlowGraph: (value: unknown) => value}))

const runningExecution = {id: "e1", kind: "PLAYGROUND", flowRevision: 1, state: {current: "CREATED"}}

async function playgroundAfterFirstRun(taskRunList: Record<string, unknown>[] = [{id: "tr-b", taskId: "b"}], reuseMode: ReuseMode | null = ReuseMode.LAST_RUN) {
    const {usePlaygroundStore} = await import("./playground")
    const playground = usePlaygroundStore()
    if (reuseMode) playground.reuseMode = reuseMode

    executionsStore.triggerExecution.mockResolvedValueOnce(runningExecution)
    flowStore.flow = flowAt(1, "hello")
    await playground.runUntilTask("b")

    executionsStore.execution = {...runningExecution, state: {current: "SUCCESS"}, taskRunList}
    await nextTick()
    await vi.advanceTimersByTimeAsync(1000)

    return playground
}

describe("playground reuse of earlier task results", () => {
    beforeEach(() => {
        vi.useFakeTimers()
        setActivePinia(createPinia())
        vi.clearAllMocks()
        localStorage.clear()
        executionsStore.execution = undefined
        Object.keys(reused).forEach(executionId => delete reused[executionId])
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it("replays from the reused task run when the flow variables are unchanged", async () => {
        const playground = await playgroundAfterFirstRun()

        flowStore.flow = flowAt(2, "hello")
        await playground.runUntilTask("b")

        expect(executionsStore.replayExecution).toHaveBeenCalledTimes(1)
        expect(executionsStore.triggerExecution).toHaveBeenCalledTimes(1)
    })

    it("says why the last run cannot be reused when the flow variables changed, and runs every task only when asked", async () => {
        const playground = await playgroundAfterFirstRun()

        flowStore.flow = flowAt(2, "hi")
        await playground.runUntilTask("b")

        expect(playground.reuseBlocked).toMatchObject({taskId: "b", blocker: ReuseBlocker.DEFINITIONS_CHANGED, sourceId: "e1"})
        expect(executionsStore.triggerExecution).toHaveBeenCalledTimes(1)

        executionsStore.triggerExecution.mockResolvedValueOnce({...runningExecution, id: "e2"})
        await playground.runUntilTask("b", false, undefined, {reuse: false})

        expect(executionsStore.replayExecution).not.toHaveBeenCalled()
        expect(executionsStore.triggerExecution).toHaveBeenCalledTimes(2)
        expect(playground.reuseMode).toBe(ReuseMode.LAST_RUN)
    })

    it("marks the task runs a replay reuses and keeps their logs, with their original timestamps", async () => {
        const playground = await playgroundAfterFirstRun([
            {id: "tr-a", taskId: "a", state: {current: "SUCCESS"}},
            {id: "tr-b", taskId: "b", state: {current: "SUCCESS"}},
        ])
        executionsStore.replayExecution.mockResolvedValueOnce({
            id: "e2",
            state: {current: "RESTARTED"},
            taskRunList: [
                {id: "tr-a2", taskId: "a", state: {current: "SUCCESS"}},
                {id: "tr-b2", taskId: "b", state: {current: "RESTARTED"}},
            ],
        })
        executionsStore.loadLogs.mockResolvedValueOnce([
            {executionId: "e1", taskRunId: "tr-a", timestamp: "2026-01-01T00:00:00Z", message: "a ran"},
            {executionId: "e1", taskRunId: "tr-b", timestamp: "2026-01-01T00:00:01Z", message: "b ran"},
            {executionId: "e1", timestamp: "2026-01-01T00:00:02Z", message: "execution log"},
        ])

        await playground.runUntilTask("b")

        expect(executionsStore.loadLogs).toHaveBeenCalledWith({executionId: "e1", filters: [{field: "kind", operation: "IN", value: "PLAYGROUND"}], store: false})
        expect(reused.e2).toEqual({
            taskRunIds: ["tr-a2"],
            logs: [{executionId: "e2", taskRunId: "tr-a2", timestamp: "2026-01-01T00:00:00Z", message: "a ran"}],
            source: {id: "e1", state: "SUCCESS"},
        })
    })

    it("keeps the logs a replay carried over when that replay is replayed in turn", async () => {
        const playground = await playgroundAfterFirstRun([
            {id: "tr-a", taskId: "a", state: {current: "SUCCESS"}},
            {id: "tr-b", taskId: "b", state: {current: "SUCCESS"}},
            {id: "tr-c", taskId: "c", state: {current: "SUCCESS"}},
        ])
        const replayed = {
            id: "e2",
            kind: "PLAYGROUND",
            flowRevision: 1,
            state: {current: "RESTARTED"},
            taskRunList: [
                {id: "tr-a2", taskId: "a", state: {current: "SUCCESS"}},
                {id: "tr-b2", taskId: "b", state: {current: "RESTARTED"}},
            ],
        }
        executionsStore.replayExecution.mockResolvedValueOnce(replayed)
        executionsStore.loadLogs.mockResolvedValueOnce([{executionId: "e1", taskRunId: "tr-a", timestamp: "t-a", message: "a ran"}])
        await playground.runUntilTask("b")
        executionsStore.execution = {...replayed, state: {current: "SUCCESS"}, taskRunList: [
            {id: "tr-a2", taskId: "a", state: {current: "SUCCESS"}},
            {id: "tr-b2", taskId: "b", state: {current: "SUCCESS"}},
            {id: "tr-c2", taskId: "c", state: {current: "SUCCESS"}},
        ]}
        await nextTick()
        await vi.advanceTimersByTimeAsync(1000)

        executionsStore.replayExecution.mockResolvedValueOnce({
            id: "e3",
            state: {current: "RESTARTED"},
            taskRunList: [
                {id: "tr-a3", taskId: "a", state: {current: "SUCCESS"}},
                {id: "tr-b3", taskId: "b", state: {current: "SUCCESS"}},
                {id: "tr-c3", taskId: "c", state: {current: "RESTARTED"}},
            ],
        })
        executionsStore.loadLogs.mockResolvedValueOnce([{executionId: "e2", taskRunId: "tr-b2", timestamp: "t-b", message: "b ran"}])
        await playground.runUntilTask("c")

        expect(reused.e3).toMatchObject({
            taskRunIds: ["tr-a3", "tr-b3"],
            logs: [
                {executionId: "e3", taskRunId: "tr-a3", timestamp: "t-a", message: "a ran"},
                {executionId: "e3", taskRunId: "tr-b3", timestamp: "t-b", message: "b ran"},
            ],
        })
    })

    it("still marks the reused task runs when the logs of the run it builds on fail to load", async () => {
        const playground = await playgroundAfterFirstRun([
            {id: "tr-a", taskId: "a", state: {current: "SUCCESS"}},
            {id: "tr-b", taskId: "b", state: {current: "SUCCESS"}},
        ])
        executionsStore.replayExecution.mockResolvedValueOnce({
            id: "e2",
            state: {current: "RESTARTED"},
            taskRunList: [
                {id: "tr-a2", taskId: "a", state: {current: "SUCCESS"}},
                {id: "tr-b2", taskId: "b", state: {current: "RESTARTED"}},
            ],
        })
        executionsStore.loadLogs.mockRejectedValueOnce(new Error("network"))

        await expect(playground.runUntilTask("b")).resolves.toBeUndefined()

        expect(playground.latestExecution?.id).toBe("e2")
        expect(reused.e2).toMatchObject({taskRunIds: ["tr-a2"], logs: []})
    })
    it("replays the previous playground run by default when nothing is stored", async () => {
        const playground = await playgroundAfterFirstRun(undefined, null)

        flowStore.flow = flowAt(2, "hello")
        await playground.runUntilTask("b")

        expect(executionsStore.replayExecution).toHaveBeenCalledTimes(1)
        expect(executionsStore.triggerExecution).toHaveBeenCalledTimes(1)
    })

    it("runs every task again when running every task is the stored choice", async () => {
        localStorage.setItem(storageKeys.PLAYGROUND_REUSE_MODE, ReuseMode.NONE)
        const playground = await playgroundAfterFirstRun(undefined, null)

        flowStore.flow = flowAt(2, "hello")
        await playground.runUntilTask("b")

        expect(executionsStore.replayExecution).not.toHaveBeenCalled()
        expect(executionsStore.triggerExecution).toHaveBeenCalledTimes(2)
    })

    it("replays a chosen production execution as a playground run on the current revision", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = flowAt(3, "hello")
        executionsStore.loadExecution.mockResolvedValueOnce({
            id: "prod",
            flowRevision: 1,
            state: {current: "FAILED"},
            taskRunList: [{id: "p-a", taskId: "a", state: {current: "SUCCESS"}}, {id: "p-b", taskId: "b", state: {current: "FAILED"}}],
        })
        executionsStore.replayExecution.mockResolvedValueOnce({
            id: "e2",
            state: {current: "RESTARTED"},
            taskRunList: [{id: "r-a", taskId: "a", state: {current: "SUCCESS"}}, {id: "r-b", taskId: "b", state: {current: "RESTARTED"}}],
        })
        executionsStore.loadLogs.mockResolvedValueOnce([])
        await playground.chooseReuseExecution("prod")

        await playground.runUntilTask("b")

        expect(executionsStore.replayExecution).toHaveBeenCalledWith({executionId: "prod", taskRunId: "p-b", revision: 3, breakpoints: [], kind: "PLAYGROUND"})
        expect(executionsStore.loadLogs).toHaveBeenCalledWith({executionId: "prod", filters: [], store: false})
        expect(reused.e2).toMatchObject({taskRunIds: ["r-a"], source: {id: "prod", state: "FAILED"}})
        expect(executionsStore.triggerExecution).not.toHaveBeenCalled()
    })

    it("refuses to run when the chosen execution's tasks before the clicked one changed, rather than running them all", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = flowAt(3, "hello")
        executionsStore.loadExecution.mockResolvedValueOnce({
            id: "prod",
            flowRevision: 1,
            state: {current: "SUCCESS"},
            taskRunList: [{id: "p-b", taskId: "b", state: {current: "SUCCESS"}}],
        })
        await playground.chooseReuseExecution("prod")
        graphUtils.areTasksIdenticalInGraphUntilTask.mockReturnValueOnce(false)

        await playground.runUntilTask("b")

        expect(playground.reuseBlocked).toEqual({taskId: "b", runDownstreamTasks: false, blocker: ReuseBlocker.TASKS_CHANGED, sourceId: "prod"})
        expect(executionsStore.replayExecution).not.toHaveBeenCalled()
        expect(executionsStore.triggerExecution).not.toHaveBeenCalled()
    })

    it("runs every task with the inputs the user edited, since no earlier result was computed from them", async () => {
        const playground = await playgroundAfterFirstRun()
        playground.inputsOverride = {name: "edited"}

        await playground.runUntilTask("b")

        expect(executionsStore.replayExecution).not.toHaveBeenCalled()
        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({formData: {name: "edited"}, kind: "PLAYGROUND"}))
    })

    it("reuses the run made with edited inputs, since those inputs are now the previous run's", async () => {
        const playground = await playgroundAfterFirstRun()
        playground.inputsOverride = {name: "edited"}
        executionsStore.triggerExecution.mockResolvedValueOnce({...runningExecution, id: "e2"})
        await playground.runUntilTask("b")
        executionsStore.execution = {...runningExecution, id: "e2", state: {current: "SUCCESS"}, taskRunList: [{id: "tr-b2", taskId: "b"}]}
        await nextTick()
        await vi.advanceTimersByTimeAsync(1000)
        executionsStore.replayExecution.mockResolvedValueOnce({...runningExecution, id: "e3"})

        await playground.runUntilTask("b")

        expect(playground.inputsOverride).toBeUndefined()
        expect(executionsStore.replayExecution).toHaveBeenCalledTimes(1)
    })

    it("runs the whole flow with the inputs of the chosen execution, not those of the last playground run", async () => {
        const playground = await playgroundAfterFirstRun()
        playground.latestExecution!.inputs = {name: "last run"}
        flowStore.flow = {...flowAt(1, "hello"), inputs: [{id: "name", type: "STRING"}]}
        executionsStore.loadExecution.mockResolvedValueOnce({id: "prod", flowRevision: 1, inputs: {name: "prod"}, state: {current: "SUCCESS"}, taskRunList: []})
        await playground.chooseReuseExecution("prod")
        executionsStore.triggerExecution.mockResolvedValueOnce({...runningExecution, id: "e2"})

        await playground.runUntilTask()

        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({formData: {name: "prod"}}))
    })

    it("runs again with the last values inside a FORM, and leaves its defaults and secrets to the server", async () => {
        const playground = await playgroundAfterFirstRun(undefined, ReuseMode.NONE)
        playground.latestExecution!.inputs = {
            name: "last run",
            env: {region: "eu-west-1", size: 0, wait: 5400, delays: [60, 0.5], token: {type: "io.kestra.datatype:aes_encrypted", value: "encrypted"}, debug: null},
        }
        flowStore.flow = {...flowAt(1, "hello"), inputs: [
            {id: "name", type: "STRING"},
            {id: "env", type: "FORM", inputs: [
                {id: "region", type: "STRING", defaults: "us-east-1"},
                {id: "size", type: "INT"},
                {id: "wait", type: "DURATION", defaults: "PT5M"},
                {id: "delays", type: "ARRAY", itemType: "DURATION"},
                {id: "token", type: "SECRET", defaults: "{{ secret('TOKEN') }}"},
                {id: "debug", type: "BOOL", required: false},
                {id: "added", type: "STRING", defaults: "{{ now() }}"},
            ]},
        ]}
        executionsStore.triggerExecution.mockResolvedValueOnce({...runningExecution, id: "e2"})

        await playground.runUntilTask("b")

        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({
            formData: {name: "last run", "env.region": "eu-west-1", "env.size": 0, "env.wait": "PT5400S", "env.delays": "[\"PT60S\",\"PT0.5S\"]"},
        }))
    })

    it("keeps the default of an input outside a FORM whose id has a dot, instead of its encrypted last value", async () => {
        const playground = await playgroundAfterFirstRun(undefined, ReuseMode.NONE)
        playground.latestExecution!.inputs = {api: {token: {type: "io.kestra.datatype:aes_encrypted", value: "encrypted"}}}
        flowStore.flow = {...flowAt(1, "hello"), inputs: [{id: "api.token", type: "SECRET", defaults: "default"}]}
        executionsStore.triggerExecution.mockResolvedValueOnce({...runningExecution, id: "e2"})

        await playground.runUntilTask("b")

        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({formData: {"api.token": "default"}}))
    })

    it("runs a first run straight away when every required input has a default", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = {...flowAt(1, "hello"), inputs: [{id: "name", type: "STRING", required: true, defaults: "default"}]}
        executionsStore.triggerExecution.mockResolvedValueOnce(runningExecution)

        await playground.runUntilTask("b")

        expect(playground.inputsDialog).toBeUndefined()
        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({formData: {name: "default"}}))
    })

    it("asks for a required input with no default before the first run, then runs with what was confirmed", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = {...flowAt(1, "hello"), inputs: [{id: "name", type: "STRING", required: true}]}

        await playground.runUntilTask("b")

        expect(playground.inputsDialog).toEqual({run: {taskId: "b", runDownstreamTasks: false}})
        expect(executionsStore.triggerExecution).not.toHaveBeenCalled()

        executionsStore.triggerExecution.mockResolvedValueOnce(runningExecution)
        await playground.runUntilTask("b", false, {name: "typed"})

        expect(executionsStore.triggerExecution).toHaveBeenLastCalledWith(expect.objectContaining({formData: {name: "typed"}}))
    })

    it("forgets the chosen execution, the edited inputs and the last task when the editor closes, so another flow cannot reuse them", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = flowAt(3, "hello")
        executionsStore.loadExecution.mockResolvedValueOnce({id: "prod", flowRevision: 3, state: {current: "SUCCESS"}, taskRunList: []})
        await playground.chooseReuseExecution("prod")
        playground.inputsOverride = {name: "edited"}
        playground.lastTaskId = "b"

        playground.reset()

        expect(playground.reuseExecution).toBeUndefined()
        expect(playground.reuseSource).toBeUndefined()
        expect(playground.inputsOverride).toBeUndefined()
        expect(playground.lastTaskId).toBeUndefined()
        expect(playground.reuseMode).toBe(ReuseMode.LAST_RUN)
    })

    it("refuses an execution whose revision failed to load, and loads it again on the next check", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        flowStore.flow = flowAt(3, "changed")
        const source = {id: "prod", kind: "NORMAL", flowRevision: 1, state: {current: "SUCCESS"}, taskRunList: []}
        const logged = vi.spyOn(console, "error").mockImplementation(() => {})
        flowStore.loadFlow.mockRejectedValueOnce(new Error("503"))

        const first = await playground.checkExecution(source as never, undefined)
        const second = await playground.checkExecution(source as never, undefined)

        expect(first).toBe(ReuseBlocker.SOURCE_UNAVAILABLE)
        expect(logged).toHaveBeenCalled()
        expect(second).toBe(ReuseBlocker.DEFINITIONS_CHANGED)
        logged.mockRestore()
    })

    it("keeps the last execution picked when an earlier pick loads after it", async () => {
        const {usePlaygroundStore} = await import("./playground")
        const playground = usePlaygroundStore()
        let resolveSlow: (execution: unknown) => void = () => {}
        executionsStore.loadExecution
            .mockReturnValueOnce(new Promise(resolve => { resolveSlow = resolve }))
            .mockResolvedValueOnce({id: "second", state: {current: "SUCCESS"}})

        const slow = playground.chooseReuseExecution("first")
        await playground.chooseReuseExecution("second")
        resolveSlow({id: "first", state: {current: "SUCCESS"}})
        await slow

        expect(playground.reuseExecution?.id).toBe("second")
    })
})
