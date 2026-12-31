import {afterAll, afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount, type VueWrapper} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"
import KestraDesignSystem, {KsTooltip} from "@kestra-io/design-system"
import {i18nMount} from "../../../../../../tests/unit/i18nMount"
import {defineComponent, nextTick} from "vue"
import en from "../../../../../translations/en.json"
import {useExecutionsStore} from "../../../../../stores/executions"
import {useFlowStore} from "../../../../../stores/flow"
import Restart from "./Restart.vue"

const {routerPush, routerResolve, currentRoute, toastSuccess} = vi.hoisted(() => ({
    routerPush: vi.fn(),
    routerResolve: vi.fn(() => ({href: ""})),
    currentRoute: {value: {params: {tenant: "main"} as Record<string, unknown>}},
    toastSuccess: vi.fn(),
}))

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "executions/update"}),
    useRouter: () => ({push: routerPush, resolve: routerResolve, currentRoute}),
}))

vi.mock("../../../../../utils/toast", () => {
    const toast = () => ({success: toastSuccess, error: vi.fn(), confirm: vi.fn()})
    return {useToast: toast, makeToast: toast}
})

const originalLocation = window.location
const mounted: VueWrapper[] = []

beforeEach(() => {
    routerPush.mockClear()
    routerResolve.mockClear()
    toastSuccess.mockClear()
    currentRoute.value = {params: {tenant: "main"}}
})

afterEach(() => {
    mounted.splice(0).forEach((wrapper) => wrapper.unmount())
    Object.defineProperty(window, "location", {value: originalLocation, configurable: true, writable: true})
})

afterAll(() => {
    Object.defineProperty(window, "location", {value: originalLocation, configurable: true, writable: true})
})

function mountRestart(state: string) {
    setActivePinia(createPinia())
    const wrapper = mount(Restart, {
        props: {
            isReplay: true,
            execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: state}},
        },
        global: {
            plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: {en: {}}}), KestraDesignSystem],
        },
    })
    mounted.push(wrapper)
    return wrapper
}

describe("Restart (replay)", () => {
    it.each([
        // QUEUED and RETRYING are not running but not terminated either: the API rejects a
        // replay of either with a 409, so the button must stay disabled for them too.
        ["QUEUED", true],
        ["RETRYING", true],
        ["RUNNING", true],
        ["SUCCESS", false],
        ["FAILED", false],
        ["KILLED", false],
    ])("disables replay when execution state is %s: disabled=%s", (state, expectDisabled) => {
        const wrapper = mountRestart(state)

        expect(wrapper.find("button").attributes("disabled") !== undefined).toBe(expectDisabled)
    })
})

describe("Restart (replay from a task)", () => {
    it("shows markup in a task id as text in the tooltip", () => {
        // Given
        setActivePinia(createPinia())

        // When
        const wrapper = i18nMount(Restart, {
            locales: en,
            props: {
                isReplay: true,
                taskRun: {id: "tr1", taskId: "<b>transform</b>", attempts: [{}]},
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "SUCCESS"}},
            },
        })
        mounted.push(wrapper)

        // Then
        expect(wrapper.findComponent(KsTooltip).props("content")).toContain("<code>&lt;b&gt;transform&lt;/b&gt;</code>")
    })
})

describe("Restart (subflow child)", () => {
    const messages = {en: {"restart subflow warning": "Created by a {parent}.", "restart subflow warning link": "parent execution"}}

    function mountChild(trigger: Record<string, unknown> | undefined) {
        setActivePinia(createPinia())
        const wrapper = mount(Restart, {
            props: {
                execution: {id: "child1", namespace: "tests", flowId: "child-flow", flowRevision: 1, state: {current: "FAILED"}, trigger},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /></div>"}, RouterLink: {inheritAttrs: false, props: ["to"], template: "<a data-test='parent-link'><slot /></a>"}},
            },
        })
        mounted.push(wrapper)
        return wrapper
    }

    async function openDialog(wrapper: VueWrapper) {
        await wrapper.find("button").trigger("click")
    }

    it("shouldWarnAboutTheParentWhenExecutionWasCreatedBySubflowTask", async () => {
        const wrapper = mountChild({
            type: "io.kestra.plugin.core.flow.Subflow",
            variables: {executionId: "parent1", namespace: "tests", flowId: "parent-flow"},
        })

        await openDialog(wrapper)

        expect(wrapper.find("[data-test='restart-subflow-warning']").text()).toContain("Created by a")
        expect(wrapper.find("[data-test='parent-link']").text()).toBe("parent execution")
        expect(wrapper.findAll("button").at(-1)!.attributes("disabled")).toBeUndefined()
    })

    it.each([
        ["without a trigger", undefined],
        ["from a schedule", {type: "io.kestra.plugin.core.trigger.Schedule", variables: {}}],
    ])("shouldNotWarnWhenExecutionIsCreated %s", async (_name, trigger) => {
        const wrapper = mountChild(trigger)

        await openDialog(wrapper)

        expect(wrapper.find("[data-test='restart-subflow-warning']").exists()).toBe(false)
    })
})

describe("Restart (replay revision check)", () => {
    const taskRun = {id: "tr1", taskId: "transform", attempts: [{}]}

    async function openReplayDialog(validateReplay: () => Promise<unknown>, radio = 1) {
        setActivePinia(createPinia())
        const executionsStore = useExecutionsStore()
        const flowStore = useFlowStore()
        flowStore.revisions = [{revision: 1}, {revision: 2}] as typeof flowStore.revisions
        flowStore.loadRevisions = vi.fn()
        executionsStore.loadFlowForExecution = vi.fn().mockResolvedValue({inputs: []})
        executionsStore.validateReplay = vi.fn(validateReplay) as typeof executionsStore.validateReplay
        executionsStore.replayExecution = vi.fn().mockResolvedValue({id: "replayed", namespace: "tests", flowId: "flow1"}) as typeof executionsStore.replayExecution

        const wrapper = mount(Restart, {
            props: {
                isReplay: true,
                taskRun,
                attemptIndex: 0,
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "SUCCESS"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: en}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")
        await nextTick()
        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-confirm']").exists()).toBe(true))
        if (radio !== 0) await wrapper.findAll("input[type='radio']")[radio].setValue(true)
        await nextTick()

        return {wrapper, executionsStore}
    }

    it("shouldValidateTheLatestRevisionBeforeReplayingFromTheTask", async () => {
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.resolve())

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-valid']").exists()).toBe(true))

        expect(executionsStore.validateReplay).toHaveBeenCalledWith({executionId: "exec1", taskRunId: "tr1", revision: 2})
        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from transform")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })

    it("shouldBlockTheReplayAndOfferToReplayFromStartWhenTheRevisionIsRefused", async () => {
        const refusal = {problem: {type: "about:blank", status: 409, title: "Conflict", detail: "Input 'name' has been removed."}}
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.reject(Object.assign(new Error("Conflict"), refusal)))

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-refused']").exists()).toBe(true))
        expect(wrapper.find("[data-test='replay-check-refused']").text()).toContain("Input 'name' has been removed.")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeDefined()

        await wrapper.find("[data-test='replay-whole-instead']").trigger("click")

        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from start")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()

        await wrapper.find("[data-test='replay-confirm']").trigger("click")

        expect(executionsStore.replayExecution).toHaveBeenCalledWith(expect.objectContaining({taskRunId: undefined, revision: 2}))
    })

    it("shouldNotBlockTheReplayWhenTheCheckFailsWithoutAVerdict", async () => {
        const {wrapper} = await openReplayDialog(() => Promise.reject(new Error("Network Error")))

        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-check-error']").exists()).toBe(true))

        expect(wrapper.find("[data-test='replay-check-refused']").exists()).toBe(false)
        expect(wrapper.find("[data-test='replay-confirm']").text()).toBe("Replay from transform")
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })

    it("shouldNotValidateWhenTheOriginalRevisionIsSelected", async () => {
        const {wrapper, executionsStore} = await openReplayDialog(() => Promise.resolve(), 0)

        expect(executionsStore.validateReplay).not.toHaveBeenCalled()
        expect(wrapper.find("[data-test='replay-check-valid']").exists()).toBe(false)
        expect(wrapper.find("[data-test='replay-confirm']").attributes("disabled")).toBeUndefined()
    })
})

describe("Restart (replay with modified inputs)", () => {
    const ReplayWithInputsStub = defineComponent({
        name: "ReplayWithInputs",
        props: {revision: {type: Number, default: undefined}},
        template: "<div data-test='replay-with-inputs' />",
    })

    async function openModifyInputs(radio: number) {
        setActivePinia(createPinia())
        const executionsStore = useExecutionsStore()
        const flowStore = useFlowStore()
        flowStore.revisions = [{revision: 1}, {revision: 2}] as typeof flowStore.revisions
        flowStore.loadRevisions = vi.fn()
        executionsStore.loadFlowForExecution = vi.fn().mockResolvedValue({inputs: [{id: "name", type: "STRING"}]})

        const wrapper = mount(Restart, {
            props: {
                isReplay: true,
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "FAILED"}},
            },
            global: {
                plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false, messages: en}), KestraDesignSystem],
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}, ReplayWithInputs: ReplayWithInputsStub},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")
        await vi.waitFor(() => expect(wrapper.find("[data-test='replay-confirm']").exists()).toBe(true))
        await wrapper.findAll("input[type='radio']")[radio].setValue(true)
        await nextTick()
        await wrapper.find("[data-test='replay-confirm']").trigger("click")
        await vi.waitFor(() => expect(wrapper.findComponent(ReplayWithInputsStub).exists()).toBe(true))
        return wrapper.findComponent(ReplayWithInputsStub)
    }

    it("shouldReplayOnTheLatestRevisionWhenLatestIsPicked", async () => {
        const replayWithInputs = await openModifyInputs(1)

        expect(replayWithInputs.props("revision")).toBe(2)
    })

    it("shouldReplayOnTheOriginalRevisionWhenOriginalIsPicked", async () => {
        const replayWithInputs = await openModifyInputs(0)

        expect(replayWithInputs.props("revision")).toBe(1)
    })
})

describe("Restart (confirmation)", () => {
    it("shouldShowTheExecutionRevisionInTheConfirmationDialog", async () => {
        setActivePinia(createPinia())
        const wrapper = i18nMount(Restart, {
            locales: en,
            props: {
                execution: {id: "exec1", namespace: "tests", flowId: "flow1", flowRevision: 3, state: {current: "FAILED"}},
            },
            global: {
                stubs: {KsDialog: {template: "<div><slot /></div>"}},
            },
        })
        mounted.push(wrapper)

        await wrapper.find("button").trigger("click")

        const confirm = wrapper.find("[data-test=restart-confirm]")
        expect(confirm.text()).toBe("Are you sure you want to restart execution exec1? It reruns the failed tasks on revision 3, the revision this execution ran on.")
        expect(confirm.findAll("code").map((node) => node.text())).toEqual(["exec1", "3"])
    })
})

describe("Restart (in-place restart and SPA replay)", () => {
    const baseExecution = {
        id: "exec1",
        namespace: "tests",
        flowId: "flow1",
        flowRevision: 1,
        state: {current: "FAILED"},
    }

    function setupRestartMount(options: {
        isReplay?: boolean
        errorHandler?: (err: unknown) => void
    } = {}) {
        setActivePinia(createPinia())
        const executionsStore = useExecutionsStore()
        const flowStore = useFlowStore()
        flowStore.revisions = [{revision: 1}] as typeof flowStore.revisions
        flowStore.loadRevisions = vi.fn()
        executionsStore.loadFlowForExecution = vi.fn().mockResolvedValue({inputs: []})

        const reload = vi.fn()
        const locationMock = {href: "http://localhost/executions/tests/flow1/exec1/gantt", reload}
        Object.defineProperty(window, "location", {value: locationMock, configurable: true, writable: true})

        const followExecution = vi.spyOn(executionsStore, "followExecution").mockImplementation(() => undefined)

        const wrapper = i18nMount(Restart, {
            locales: en,
            props: {
                isReplay: options.isReplay ?? false,
                execution: baseExecution,
            },
            global: {
                ...(options.errorHandler ? {config: {errorHandler: options.errorHandler}} : {}),
                stubs: {KsDialog: {template: "<div><slot /><slot name='footer' /></div>"}},
            },
        })
        mounted.push(wrapper)

        return {wrapper, executionsStore, reload, locationMock, followExecution}
    }

    it("refreshes the execution in store, clears stale execution-scoped state, and re-follows SSE without reloading on restart", async () => {
        const {wrapper, executionsStore, reload, followExecution} = setupRestartMount()
        const restartedExecution = {...baseExecution, state: {current: "RESTARTED"}}
        const currentFlow = {id: "flow1", namespace: "tests", revision: 1} as never
        executionsStore.execution = baseExecution as never
        executionsStore.flow = currentFlow
        executionsStore.logs = [{message: "old failure log"}] as never
        executionsStore.flowGraph = {nodes: [], edges: [], clusters: []} as never
        executionsStore.subflowsExecutions = {sub: {id: "sub-exec"} as never}
        executionsStore.scopedIterations = {loop: {id: "iter-exec"} as never}
        executionsStore.taskRunSelections.set("task-1", "tr-old")
        executionsStore.restartExecution = vi.fn().mockResolvedValue(restartedExecution) as typeof executionsStore.restartExecution

        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()

        expect(reload).not.toHaveBeenCalled()
        expect(routerPush).not.toHaveBeenCalled()
        expect(executionsStore.execution).toEqual(restartedExecution)
        expect(executionsStore.flow).toEqual(currentFlow)
        expect(executionsStore.logs).toEqual([])
        expect(executionsStore.flowGraph).toBeUndefined()
        expect(executionsStore.subflowsExecutions).toEqual({})
        expect(executionsStore.scopedIterations).toEqual({})
        expect(executionsStore.taskRunSelections.size).toBe(0)
        expect(followExecution).toHaveBeenCalledWith({id: "exec1"}, expect.any(Function))
        expect(toastSuccess).toHaveBeenCalledOnce()
    })

    it("navigates with router.push instead of assigning window.location.href on replay", async () => {
        const {wrapper, executionsStore, locationMock, followExecution} = setupRestartMount({isReplay: true})
        executionsStore.replayExecution = vi.fn().mockResolvedValue({
            id: "replayed-id",
            namespace: "tests",
            flowId: "flow1",
            state: {current: "CREATED"},
        }) as typeof executionsStore.replayExecution

        await wrapper.get("button").trigger("click")
        await flushPromises()
        await wrapper.get("[data-test='replay-confirm']").trigger("click")
        await flushPromises()

        expect(locationMock.href).toBe("http://localhost/executions/tests/flow1/exec1/gantt")
        expect(routerPush).toHaveBeenCalledWith({
            name: "executions/update",
            params: {
                namespace: "tests",
                flowId: "flow1",
                id: "replayed-id",
                tenant: "main",
            },
        })
        expect(followExecution).not.toHaveBeenCalled()
        expect(toastSuccess).toHaveBeenCalledOnce()
    })

    it("does not navigate, follow, or mutate execution state when the API call fails", async () => {
        const capturedErrors: unknown[] = []
        const {wrapper, executionsStore, reload, followExecution} = setupRestartMount({
            errorHandler: (err) => capturedErrors.push(err),
        })
        executionsStore.execution = baseExecution as never
        executionsStore.logs = [{message: "old failure log"}] as never
        executionsStore.flowGraph = {nodes: [], edges: [], clusters: []} as never
        executionsStore.restartExecution = vi.fn().mockRejectedValue(new Error("boom")) as typeof executionsStore.restartExecution

        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()

        expect(capturedErrors).toHaveLength(1)
        expect(reload).not.toHaveBeenCalled()
        expect(routerPush).not.toHaveBeenCalled()
        expect(followExecution).not.toHaveBeenCalled()
        expect(toastSuccess).not.toHaveBeenCalled()
        expect(executionsStore.execution).toEqual(baseExecution)
        expect(executionsStore.logs).toEqual([{message: "old failure log"}])
        expect(executionsStore.flowGraph).toBeDefined()
        expect(wrapper.get("button").attributes("disabled")).toBeUndefined()
    })

    it("still updates the store and re-follows SSE if unmounted while a restart request is in flight", async () => {
        let resolveRestart!: (value: unknown) => void
        const {wrapper, executionsStore, followExecution} = setupRestartMount()
        const restartedExecution = {...baseExecution, state: {current: "RESTARTED"}}
        executionsStore.execution = baseExecution as never
        executionsStore.restartExecution = vi.fn(() => new Promise((resolve) => {
            resolveRestart = resolve
        })) as unknown as typeof executionsStore.restartExecution

        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        wrapper.unmount()

        resolveRestart(restartedExecution)
        await flushPromises()

        expect(executionsStore.execution).toEqual(restartedExecution)
        expect(followExecution).toHaveBeenCalledTimes(1)
        expect(followExecution).toHaveBeenCalledWith({id: "exec1"}, expect.any(Function))
        expect(toastSuccess).toHaveBeenCalledOnce()
    })

    it("still navigates with router.push if unmounted while a replay request is in flight", async () => {
        let resolveReplay!: (value: unknown) => void
        const {wrapper, executionsStore} = setupRestartMount({isReplay: true})
        executionsStore.replayExecution = vi.fn(() => new Promise((resolve) => {
            resolveReplay = resolve
        })) as unknown as typeof executionsStore.replayExecution

        await wrapper.get("button").trigger("click")
        await flushPromises()
        await wrapper.get("[data-test='replay-confirm']").trigger("click")
        wrapper.unmount()

        resolveReplay({id: "replayed-id", namespace: "tests", flowId: "flow1", state: {current: "CREATED"}})
        await flushPromises()

        expect(routerPush).toHaveBeenCalledWith({
            name: "executions/update",
            params: {
                namespace: "tests",
                flowId: "flow1",
                id: "replayed-id",
                tenant: "main",
            },
        })
        expect(toastSuccess).toHaveBeenCalledOnce()
    })

    it("supports restarting twice in a row on the same execution without reloading", async () => {
        const {wrapper, executionsStore, reload, followExecution} = setupRestartMount()
        const restartedOnce = {...baseExecution, state: {current: "RESTARTED"}}
        const restartedTwice = {...baseExecution, state: {current: "RESTARTED"}}
        executionsStore.execution = baseExecution as never
        executionsStore.restartExecution = vi.fn()
            .mockResolvedValueOnce(restartedOnce)
            .mockResolvedValueOnce(restartedTwice) as unknown as typeof executionsStore.restartExecution

        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()

        await wrapper.setProps({execution: {...baseExecution, state: {current: "FAILED"}}})
        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()

        expect(reload).not.toHaveBeenCalled()
        expect(executionsStore.restartExecution).toHaveBeenCalledTimes(2)
        expect(followExecution).toHaveBeenCalledTimes(2)
        expect(followExecution).toHaveBeenNthCalledWith(1, {id: "exec1"}, expect.any(Function))
        expect(followExecution).toHaveBeenNthCalledWith(2, {id: "exec1"}, expect.any(Function))
        expect(executionsStore.execution).toEqual(restartedTwice)
    })

    it("supports restart, then replay, then restart on the new execution without reloading", async () => {
        const {wrapper, executionsStore, reload, locationMock, followExecution} = setupRestartMount()
        const restartedFirst = {...baseExecution, state: {current: "RESTARTED"}}
        const replayedExecution = {id: "exec2", namespace: "tests", flowId: "flow1", flowRevision: 1, state: {current: "CREATED"}}
        const restartedSecond = {...replayedExecution, state: {current: "RESTARTED"}}
        executionsStore.execution = baseExecution as never
        executionsStore.restartExecution = vi.fn()
            .mockResolvedValueOnce(restartedFirst)
            .mockResolvedValueOnce(restartedSecond) as unknown as typeof executionsStore.restartExecution
        executionsStore.replayExecution = vi.fn().mockResolvedValue(replayedExecution) as typeof executionsStore.replayExecution

        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()
        expect(followExecution).toHaveBeenLastCalledWith({id: "exec1"}, expect.any(Function))

        await wrapper.setProps({isReplay: true, execution: {...baseExecution, state: {current: "FAILED"}}})
        await wrapper.get("button").trigger("click")
        await flushPromises()
        await wrapper.get("[data-test='replay-confirm']").trigger("click")
        await flushPromises()
        expect(routerPush).toHaveBeenCalledWith({
            name: "executions/update",
            params: {namespace: "tests", flowId: "flow1", id: "exec2", tenant: "main"},
        })

        await wrapper.setProps({isReplay: false, execution: {...replayedExecution, state: {current: "FAILED"}}})
        executionsStore.execution = {...replayedExecution, state: {current: "FAILED"}} as never
        await wrapper.get("button").trigger("click")
        await wrapper.get("[data-test='restart-execute']").trigger("click")
        await flushPromises()

        expect(reload).not.toHaveBeenCalled()
        expect(locationMock.href).toBe("http://localhost/executions/tests/flow1/exec1/gantt")
        expect(followExecution).toHaveBeenCalledTimes(2)
        expect(followExecution).toHaveBeenLastCalledWith({id: "exec2"}, expect.any(Function))
        expect(executionsStore.execution).toEqual(restartedSecond)
    })

    it("ignores rapid duplicate submissions before dialog unmounts while a restart request is in flight", async () => {
        let resolveRestart!: (value: unknown) => void
        const {wrapper, executionsStore} = setupRestartMount()
        const restartExecution = vi.fn(() => new Promise((resolve) => {
            resolveRestart = resolve
        }))
        executionsStore.restartExecution = restartExecution as unknown as typeof executionsStore.restartExecution

        await wrapper.get("button").trigger("click")
        const confirmButton = wrapper.get("[data-test='restart-execute']")
        void confirmButton.trigger("click")
        await confirmButton.trigger("click")

        expect(wrapper.find("[data-test='restart-execute']").exists()).toBe(false)
        expect(wrapper.get("button").attributes("disabled")).toBeDefined()
        expect(restartExecution).toHaveBeenCalledTimes(1)

        resolveRestart({...baseExecution, state: {current: "RESTARTED"}})
        await flushPromises()

        expect(wrapper.get("button").attributes("disabled")).toBeUndefined()
        expect(restartExecution).toHaveBeenCalledTimes(1)
    })
})
