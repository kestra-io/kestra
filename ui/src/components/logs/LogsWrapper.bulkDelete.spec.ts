import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import type {VNode} from "vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

import {createPinia} from "pinia"
import {useLogsStore} from "../../stores/logs"
import {Me, useAuthStore} from "override/stores/auth"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem, {KsMessageBox} from "@kestra-io/design-system"
import action from "../../models/action"

interface SearchLogsParams {
    size?: number
    filters?: {field: string; value: string}[]
}

const searchLogs = vi.fn()
const deleteLogsByIds = vi.fn()
const deleteLogsByQuery = vi.fn()

vi.mock("@kestra-io/kestra-sdk/logs", () => ({
    searchLogs: (...args: unknown[]) => searchLogs(...args),
    deleteLogsByIds: (...args: unknown[]) => deleteLogsByIds(...args),
    deleteLogsByQuery: (...args: unknown[]) => deleteLogsByQuery(...args),
    deleteLogsFromFlow: vi.fn(),
}))

const toast = vi.hoisted(() => ({deleted: vi.fn(), success: vi.fn(), warning: vi.fn(), error: vi.fn()}))
vi.mock("../../utils/toast", () => ({useToast: () => toast}))

import LogsWrapper from "./LogsWrapper.vue"

const LOG_ID = "row-key-1"
const OTHER_LOG_ID = "row-key-2"

const settle = async () => {
    await flushPromises()
    await new Promise((resolve) => setTimeout(resolve, 200))
    await flushPromises()
}

const logEntry = (key: string) => ({
    key,
    level: "INFO" as const,
    namespace: "ns",
    flowId: "flow",
    executionId: "execution",
    thread: "thread",
    attemptNumber: 0,
    timestamp: "2026-06-02T08:00:00Z",
    message: "hello",
})

interface Grants {
    global?: string[]
    namespaces?: Record<string, string[]>
}

const userWith = ({global = [], namespaces = {}}: Grants) => Object.assign(new Me(), {
    isAllowedGlobal: (_resource: string, permission: string) => global.includes(permission),
    getNamespacesForAction: (_resource: string, permission: string) =>
        Object.keys(namespaces).filter((namespace) => namespaces[namespace].includes(permission)),
    isAllowed: (_resource: string, permission: string, namespace?: string) =>
        global.includes(permission) || (namespace !== undefined && (namespaces[namespace] ?? []).includes(permission)),
    hasAnyActionOnAnyNamespace: () => false,
})

interface MountOptions {
    ids?: string[]
    total?: number
    user?: Me
    namespace?: string
}

async function mountWithLogs({ids = [LOG_ID], total = ids.length, user, namespace}: MountOptions = {}) {
    let deleted = false
    searchLogs.mockImplementation((params: SearchLogsParams) => {
        if (params.size === 1) {
            const level = params.filters?.find((f) => f.field === "level")?.value
            const levelTotal = !deleted && ["TRACE", "DEBUG", "INFO"].includes(level ?? "") ? total : 0
            return Promise.resolve({total: levelTotal})
        }
        const results = deleted ? [] : ids.map(logEntry)
        return Promise.resolve({results, total: deleted ? 0 : total, type: "OFFSET"})
    })
    deleteLogsByIds.mockImplementation(() => {
        deleted = true
        return Promise.resolve({count: 1})
    })

    const router = createRouter({
        history: createMemoryHistory(),
        routes: [{name: "logs/list", path: "/:tenant?/logs", component: {template: "<div/>"}}],
    })
    await router.push({name: "logs/list", params: {tenant: "main"}})
    await router.isReady()
    const pinia = createPinia()
    if (user) {
        useAuthStore(pinia).user = user
    }
    const wrapper = i18nMount(LogsWrapper, {
        props: {namespace},
        messages: {"logs deleted": "<code>{count}</code> log(s) deleted", "logs nothing deleted": "No log matched, nothing was deleted"},
        global: {
            plugins: [pinia, router, KestraDesignSystem],
            stubs: {Sections: {template: "<div/>", methods: {refreshCharts: () => undefined}}, TopNavBar: true},
        },
    })
    await settle()
    return {wrapper, router, pinia, logsStore: useLogsStore(pinia)}
}

const levelCountCalls = () => searchLogs.mock.calls.filter(([params]) => (params as SearchLogsParams).size === 1).length

describe("LogsWrapper bulk delete", () => {
    beforeEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
        searchLogs.mockReset()
        Object.values(toast).forEach((mock) => mock.mockReset())
        deleteLogsByIds.mockReset()
        deleteLogsByQuery.mockReset()
        deleteLogsByQuery.mockResolvedValue({count: 3})
        vi.spyOn(KsMessageBox, "confirm").mockResolvedValue("confirm" as never)
    })

    afterEach(() => {
        vi.restoreAllMocks()
        window.sessionStorage.clear()
        window.localStorage.clear()
        document.title = ""
    })

    it("does not render the row key as a log meta", async () => {
        const {wrapper} = await mountWithLogs()

        expect(wrapper.find(".log-row").exists()).toBe(true)
        expect(wrapper.text()).not.toContain(LOG_ID)
    })

    it("recounts the level chips once the selected logs are deleted", async () => {
        const {wrapper} = await mountWithLogs()
        const countsBeforeDelete = levelCountCalls()

        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await settle()
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        expect(deleteLogsByIds).toHaveBeenCalledWith({body: [LOG_ID]})
        expect(levelCountCalls()).toBeGreaterThan(countsBeforeDelete)
    })

    it("asks for confirmation with the number of selected logs rendered as code", async () => {
        const {wrapper} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID]})
        for (const checkbox of wrapper.findAll("[data-test=log-row-checkbox] input")) {
            await checkbox.setValue(true)
        }
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        const [message] = vi.mocked(KsMessageBox.confirm).mock.calls[0]
        const rendered = i18nMount({render: () => message as VNode}, {
            messages: {"bulk delete logs": "Delete {count} log(s)?"},
        })

        expect(rendered.html()).toContain("<code>2</code>")
        expect(rendered.text()).toBe("Delete 2 log(s)?")
    })

    it("keeps the selection when the list reloads with the same logs and drops the ids that disappeared", async () => {
        const {wrapper, logsStore} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID]})
        const checkboxes = wrapper.findAll("[data-test=log-row-checkbox] input")
        await checkboxes[0].setValue(true)
        await checkboxes[1].setValue(true)

        logsStore.logs = [logEntry(LOG_ID), logEntry(OTHER_LOG_ID)]
        await settle()
        expect(wrapper.find("[data-test=logs-bulk-actions]").exists()).toBe(true)
        expect(wrapper.findAll(".log-row--selected")).toHaveLength(2)

        logsStore.logs = [logEntry(OTHER_LOG_ID)]
        await settle()
        expect(wrapper.findAll(".log-row--selected")).toHaveLength(1)

        logsStore.logs = [logEntry("unrelated")]
        await settle()
        expect(wrapper.find("[data-test=logs-bulk-actions]").exists()).toBe(false)
    })

    it("deletes by the current filters when every matching log is selected", async () => {
        const {wrapper} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID], total: 3})

        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await settle()
        await wrapper.find("[data-test=ks-bulk-select-toggle-all]").trigger("click")
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        expect(deleteLogsByIds).not.toHaveBeenCalled()
        expect(deleteLogsByQuery).toHaveBeenCalledTimes(1)
        expect(deleteLogsByQuery.mock.calls[0][0].filters).toEqual(
            expect.arrayContaining([expect.objectContaining({field: "level"})]),
        )
    })

    it("clears a select-all choice when the filters change", async () => {
        const {wrapper, router} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID], total: 3})
        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await settle()
        await wrapper.find("[data-test=ks-bulk-select-toggle-all]").trigger("click")
        expect(wrapper.find("[data-test=logs-bulk-actions]").exists()).toBe(true)

        await router.push({query: {...router.currentRoute.value.query, "filters[flowId][EQUALS]": "other"}})
        await settle()

        expect(wrapper.find("[data-test=logs-bulk-actions]").exists()).toBe(false)
    })

    it("renders the row checkboxes when the user can delete executions", async () => {
        const {wrapper} = await mountWithLogs()

        expect(wrapper.find("[data-test=log-row-checkbox]").exists()).toBe(true)
    })

    it("hides the row checkboxes and the bulk bar when the user cannot delete executions", async () => {
        const {wrapper, logsStore} = await mountWithLogs({user: userWith({})})

        expect(wrapper.find("[data-test=log-row]").exists()).toBe(true)
        expect(wrapper.find("[data-test=log-row-checkbox]").exists()).toBe(false)

        logsStore.logs = [logEntry(LOG_ID)]
        await settle()
        expect(wrapper.find("[data-test=logs-bulk-actions]").exists()).toBe(false)
    })

    it("hides the delete actions when a namespace whose logs the user reads does not grant the delete permission", async () => {
        const user = userWith({namespaces: {a: [action.ACCESS_LOGS, action.DELETE], b: [action.ACCESS_LOGS]}})
        const {wrapper} = await mountWithLogs({user, namespace: "a"})

        expect(wrapper.find("[data-test=log-row]").exists()).toBe(true)
        expect(wrapper.find("[data-test=log-row-checkbox]").exists()).toBe(false)
    })

    it("hides the delete actions when logs are readable globally but deletable only in some namespaces", async () => {
        const user = userWith({global: [action.ACCESS_LOGS], namespaces: {a: [action.DELETE]}})
        const {wrapper} = await mountWithLogs({user, namespace: "a"})

        expect(wrapper.find("[data-test=log-row-checkbox]").exists()).toBe(false)
    })

    it("offers the delete actions when every namespace whose logs the user reads grants the delete permission", async () => {
        const user = userWith({namespaces: {a: [action.ACCESS_LOGS, action.DELETE], b: [action.ACCESS_LOGS, action.DELETE]}})
        const {wrapper} = await mountWithLogs({user})

        expect(wrapper.find("[data-test=log-row-checkbox]").exists()).toBe(true)
    })

    it("reports the number of deleted logs", async () => {
        const {wrapper} = await mountWithLogs()

        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        expect(toast.success).toHaveBeenCalledWith("<code>1</code> log(s) deleted")
        expect(toast.deleted).not.toHaveBeenCalled()
    })

    it("warns when the deletion removed no log", async () => {
        deleteLogsByQuery.mockResolvedValue({count: 0})
        const {wrapper} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID], total: 3})

        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await settle()
        await wrapper.find("[data-test=ks-bulk-select-toggle-all]").trigger("click")
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        expect(toast.warning).toHaveBeenCalledWith("No log matched, nothing was deleted")
        expect(toast.success).not.toHaveBeenCalled()
    })

    it("falls back to a generic confirmation when the store cannot count the deleted logs", async () => {
        deleteLogsByQuery.mockResolvedValue({})
        const {wrapper} = await mountWithLogs({ids: [LOG_ID, OTHER_LOG_ID], total: 3})

        await wrapper.find("[data-test=log-row-checkbox] input").setValue(true)
        await settle()
        await wrapper.find("[data-test=ks-bulk-select-toggle-all]").trigger("click")
        await wrapper.find("[data-test=logs-bulk-delete]").trigger("click")
        await settle()

        expect(toast.deleted).toHaveBeenCalledTimes(1)
        expect(toast.success).not.toHaveBeenCalled()
    })
})
