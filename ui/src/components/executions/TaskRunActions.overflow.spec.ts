import {describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import {routedPinia} from "../../../tests/unit/memoryRouter"
import {createMemoryHistory, createRouter} from "vue-router"
import {KsDropdownItem} from "@kestra-io/design-system"
import type {State, StateType} from "@kestra-io/kestra-sdk"
import type {Execution} from "../../stores/executions"
import TaskRunActions from "./TaskRunActions.vue"
import {useExecutionsStore} from "../../stores/executions"
import {i18nMount} from "../../../tests/unit/i18nMount"

function state(current: StateType): State {
    return {current, histories: []}
}

const execution = {id: "execution", namespace: "tests", flowId: "flow", flowRevision: 1, originalId: "execution", metadata: {originalCreatedDate: ""}, state: state("SUCCESS")} as Execution

async function mountActions(overflow: boolean, extra: Record<string, unknown> = {}) {
    setActivePinia(routedPinia())
    vi.spyOn(useExecutionsStore(), "loadExecution").mockResolvedValue(execution)
    vi.spyOn(useExecutionsStore(), "loadLogs").mockResolvedValue([])
    const router = createRouter({
        history: createMemoryHistory(),
        routes: [
            {path: "/:tenant/executions/:id/topology", name: "topology", component: {template: "<div />"}},
            {path: "/:tenant/executions", name: "executions/list", component: {template: "<div />"}},
            {path: "/:tenant/executions/:namespace/:flowId/:id/logs", name: "executions/update/logs", component: {template: "<div />"}},
        ],
    })
    await router.push({name: "topology", params: {tenant: "test-tenant", id: "execution"}})
    const taskRun = {id: "run-1", taskId: "loop", state: state("SUCCESS"), attempts: [{state: state("SUCCESS"), workerId: "worker-1"}]}
    const wrapper = i18nMount(TaskRunActions, {
        messages: {actions: "Actions", "more actions": "More actions", iterations: "Iterations", "download logs": "Download logs"},
        attachTo: document.body,
        props: {
            taskRun,
            taskRuns: [taskRun, {...taskRun, id: "run-2"}],
            execution,
            overflow,
            flow: {tasks: [{id: "loop", type: "io.kestra.plugin.core.flow.Loop"}]},
            ...extra,
        },
        global: {
            plugins: [router],
            stubs: {Metrics: true, Outputs: true, Restart: true, ChangeStatus: true, TaskEdit: true, WorkerInfo: true, Interrupt: true, Resubmit: true, NodeMenuItem: true},
        },
    })
    await wrapper.get(overflow ? "button[aria-label='More actions']" : "button[aria-label=Actions]").trigger("click")
    await flushPromises()
    return wrapper
}

const stubNames = ["Metrics", "Outputs", "Restart", "ChangeStatus", "TaskEdit", "WorkerInfo", "Interrupt", "Resubmit"]

describe("TaskRunActions overflow", () => {
    it("shouldHideWhatTheTaskRunPopupAlreadyOffersInItsHeaderAndTabs", async () => {
        // When
        const wrapper = await mountActions(true)

        // Then
        stubNames.forEach((name) => expect(wrapper.findComponent({name}).exists(), name).toBe(false))
        expect(wrapper.findComponent({name: "TaskRunIterationSelector"}).exists()).toBe(false)
        wrapper.unmount()
    })

    it("shouldKeepTheLogsAndLoopActions", async () => {
        // When
        const wrapper = await mountActions(true)

        // Then
        const labels = wrapper.findAllComponents(KsDropdownItem).map((item) => item.text())
        expect(labels).toEqual(expect.arrayContaining(["Iterations", "Download logs", "copy logs", "delete logs"]))
        wrapper.unmount()
    })

    it("shouldAskToDismissItsHostBeforeLeavingForTheLoopIterations", async () => {
        // Given
        const wrapper = await mountActions(true)

        // When
        await wrapper.findAllComponents(KsDropdownItem).find((item) => item.text() === "Iterations")!.get("[role=\"menuitem\"]").trigger("click")

        // Then
        expect(wrapper.emitted("dismiss")).toHaveLength(1)
        wrapper.unmount()
    })

    it("shouldAskToDismissItsHostBeforeOpeningTheSubflowExecution", async () => {
        // Given
        const run = {id: "run-1", taskId: "call_subflow", state: state("SUCCESS")}
        const wrapper = await mountActions(true, {taskRun: run, taskRuns: [run], taskType: "io.kestra.plugin.core.flow.Subflow"})
        const child = (id: string) => ({id, namespace: "tests", flowId: "child", state: state("SUCCESS"), trigger: {variables: {executionId: "execution", taskRunId: "run-1"}}})
        vi.spyOn(useExecutionsStore(), "findExecutions").mockResolvedValue({results: [child("first"), child("retry")], total: 2} as never)

        // When
        await wrapper.findAllComponents(KsDropdownItem).find((item) => item.text() === "sub flow")!.get("[role=\"menuitem\"]").trigger("click")

        await flushPromises()

        // Then
        expect(wrapper.emitted("dismiss")).toHaveLength(1)
        wrapper.unmount()
    })

    it("shouldAskToDismissItsHostBeforeOpeningTheCopilotToFixAFailedTask", async () => {
        // Given
        const run = {id: "run-1", taskId: "loop", state: state("FAILED"), attempts: [{state: state("FAILED")}]}
        const wrapper = await mountActions(true, {taskRun: run, taskRuns: [run]})

        // When
        await wrapper.findAllComponents(KsDropdownItem).find((item) => item.text().includes("fix_with_ai"))!.get("[role=\"menuitem\"]").trigger("click")
        await flushPromises()

        // Then
        expect(wrapper.emitted("dismiss")).toHaveLength(1)
        wrapper.unmount()
    })

    it("shouldKeepEveryActionInTheDefaultMenu", async () => {
        // When
        const wrapper = await mountActions(false)

        // Then
        stubNames.forEach((name) => expect(wrapper.findComponent({name}).exists(), name).toBe(true))
        expect(wrapper.findComponent({name: "TaskRunIterationSelector"}).exists()).toBe(true)
        wrapper.unmount()
    })
})
