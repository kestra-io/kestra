import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createPinia} from "pinia"
import {ref} from "vue"
import type {ApiAsyncOperation} from "@kestra-io/kestra-sdk"
import OperationDetail from "./OperationDetail.vue"
import {CONTEXT_DRAWER_EXPANDED} from "../contextDrawer"
import type {Notification} from "../../stores/notifications"
import {i18nMount} from "../../../tests/unit/i18nMount"
import en from "../../translations/en.json"

const api = vi.hoisted(() => ({operation: vi.fn()}))
const clipboard = vi.hoisted(() => ({copy: vi.fn()}))
const routes = vi.hoisted(() => ({resolve: vi.fn()}))

vi.mock("@kestra-io/kestra-sdk/async-operations", () => ({operation: api.operation}))
vi.mock("../../utils/notificationRoute", () => ({resolveNotificationRoute: routes.resolve}))
vi.mock("../../utils/toast", async (original) => ({
    ...await original<typeof import("../../utils/toast")>(),
    useToast: () => ({success: vi.fn()}),
}))
vi.mock("@kestra-io/design-system", async (original) => ({
    ...await original<typeof import("@kestra-io/design-system")>(),
    copyToClipboard: clipboard.copy,
}))

function notification(overrides: Partial<Notification> = {}): Notification {
    return {
        id: "n-1",
        userId: "user-1",
        tenantId: null,
        type: "ASYNC_OPERATION",
        asyncOperationType: "WORKER_OPERATION",
        resourceType: "OPERATION",
        title: "Echo worker requested on worker worker-1",
        referenceId: "op-1",
        succeededItems: 0,
        failedItems: 0,
        totalItems: 1,
        read: true,
        createdDate: "2026-01-01T00:00:00Z",
        updatedDate: "2026-01-01T00:00:00Z",
        ...overrides,
    }
}

function operation(items: ApiAsyncOperation["items"], details: Record<string, string> = {}, total = items?.length ?? 0): ApiAsyncOperation {
    return {operationId: "op-1", type: "WORKER_OPERATION", title: "", created: "2026-01-01T00:00:00Z", details, items, total}
}

const mounted: VueWrapper[] = []

function mount(props: {notification: Notification}) {
    const wrapper = i18nMount(OperationDetail, {
        props,
        locales: en,
        global: {plugins: [createPinia()], stubs: {KsEditor: {props: ["modelValue"], template: "<pre data-test='operation-raw'>{{ modelValue }}</pre>"}}},
    })
    mounted.push(wrapper)
    return wrapper
}

describe("OperationDetail", () => {
    afterEach(() => {
        mounted.splice(0).forEach(wrapper => wrapper.unmount())
    })

    beforeEach(() => {
        api.operation.mockReset()
        routes.resolve.mockReset().mockResolvedValue(null)
    })

    it("shows what a worker operation targets and the lists it answered with as tables", async () => {
        api.operation.mockResolvedValue(operation(
            [{
                resourceId: "op-1",
                outcome: "SUCCEEDED",
                result: {status: "SUCCEEDED", output: {value: {plugins: [{name: "plugin-script"}, {name: "core"}], workerId: "worker-1"}}},
            }],
            {operation: "io.kestra.core.utils.EchoWorkerOperation", worker: "worker-1"},
        ))

        const wrapper = mount({notification: notification()})
        await flushPromises()

        expect(wrapper.find("[data-test='operation-details']").text()).toContain("EchoWorkerOperation")
        expect(wrapper.find("[data-test='operation-details']").text()).toContain("Worker")
        expect(wrapper.find("[data-test='operation-output-fields']").text()).toContain("worker-1")
        expect(wrapper.findAll("[data-test='operation-output'] tbody tr").map(row => row.text())).toEqual(["core", "plugin-script"])
    })

    it("shows the raw response of the operation", async () => {
        const response = operation([{resourceId: "op-1", outcome: "SUCCEEDED", result: {status: "SUCCEEDED", output: {value: {answer: 42}}}}])
        api.operation.mockResolvedValue(response)

        const wrapper = mount({notification: notification()})
        await flushPromises()
        await wrapper.findAll("[data-test='operation-view'] label").find(label => label.text() === en.en.notifications.operation.raw)!.find("input").setValue(true)

        expect(wrapper.find("[data-test='operation-output']").exists()).toBe(false)
        expect(JSON.parse(wrapper.find("[data-test='operation-raw']").text())).toEqual(response)

        await wrapper.find("[data-test='operation-copy']").trigger("click")
        expect(JSON.parse(clipboard.copy.mock.calls[0][0])).toEqual(response)
    })

    it("says why an operation did not answer", async () => {
        api.operation.mockResolvedValue(operation([{resourceId: "op-1", outcome: "FAILED", result: {status: "EXPIRED"}}]))

        const wrapper = mount({notification: notification()})
        await flushPromises()

        expect(wrapper.find("[data-test='operation-failure']").text()).toContain(en.en.notifications.operation.expired)
    })

    it("reads the operation again once its notification changes", async () => {
        api.operation.mockResolvedValue(operation([{resourceId: "op-1", outcome: "PENDING"}]))
        const wrapper = mount({notification: notification()})
        await flushPromises()

        api.operation.mockResolvedValue(operation([{resourceId: "op-1", outcome: "SUCCEEDED", result: {status: "SUCCEEDED", output: {value: {answer: 42}}}}]))
        await wrapper.setProps({notification: notification({updatedDate: "2026-01-01T00:00:05Z"})})
        await flushPromises()

        expect(api.operation).toHaveBeenCalledTimes(2)
        expect(wrapper.find("[data-test='operation-output']").text()).toContain("42")
    })

    it("lists the items that failed, with why, and offers the list the operation acted on", async () => {
        routes.resolve.mockResolvedValue({name: "executions/list", params: {}})
        api.operation.mockResolvedValue(operation([{resourceId: "e-2", outcome: "FAILED", error: "The execution has already ended."}], {}, 3))

        const wrapper = mount({notification: notification({asyncOperationType: "EXECUTION_KILL", resourceType: "EXECUTION", totalItems: 4, succeededItems: 1, failedItems: 3})})
        await flushPromises()

        expect(api.operation).toHaveBeenCalledWith({operationId: "op-1", outcome: "FAILED", size: 50})
        expect(wrapper.find("[data-test='operation-failures']").text()).toContain("e-2")
        expect(wrapper.find("[data-test='operation-failures']").text()).toContain("The execution has already ended.")
        expect(wrapper.find("[data-test='operation-failures']").text()).toContain(en.en.notifications.operation.moreItems.replace("{count}", "2"))
        await wrapper.find("[data-test='operation-target']").trigger("click")
        expect(wrapper.emitted("navigate")).toHaveLength(1)
    })

    it("widens the drawer while the operation is shown, and narrows it once left", async () => {
        api.operation.mockResolvedValue(operation([{resourceId: "op-1", outcome: "PENDING"}]))
        const expanded = ref(false)
        const wrapper = i18nMount(OperationDetail, {props: {notification: notification()}, locales: en, global: {plugins: [createPinia()], provide: {[CONTEXT_DRAWER_EXPANDED as symbol]: expanded}}})
        await flushPromises()

        await wrapper.find("[data-test='operation-expand']").trigger("click")
        expect(expanded.value).toBe(true)

        wrapper.unmount()
        expect(expanded.value).toBe(false)
    })
})
