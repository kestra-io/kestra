import {defineComponent, h} from "vue"
import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"

import {i18nShallowMount} from "../../../tests/unit/i18nMount"
import {memoryRouter, routedPinia} from "../../../tests/unit/memoryRouter"
import Executions from "./Executions.vue"

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({
        user: {
            isAllowed: () => true,
            hasAnyAction: () => true,
            hasAnyActionOnAnyNamespace: () => true,
            hasAny: () => true,
        },
    }),
}))

const ROW = {id: "exec-1", namespace: "io.kestra", flowId: "flow", state: {startDate: "2026-12-09T10:00:00Z"}}

const KsDataTable = defineComponent({
    name: "KsDataTable",
    setup: (_, {slots}) => () => h("div", [slots.navbar?.(), slots.default?.()]),
})

const KsTableColumn = defineComponent({
    name: "KsTableColumn",
    props: {prop: {type: String, default: undefined}},
    setup: (props, {slots}) => () => h("div", {"data-column": props.prop}, slots.default?.({row: ROW})),
})

async function mountExecutions(props: Record<string, unknown> = {}, slots: Record<string, string> = {}) {
    const wrapper = i18nShallowMount(Executions, {
        props: {topbar: false, filter: false, visibleCharts: false, columnsStorageKey: "hostColumnsSpec", ...props},
        slots,
        global: {plugins: [routedPinia(), memoryRouter()], stubs: {KsDataTable, KsTableColumn}},
    })
    await flushPromises()
    const columns = () => wrapper.findAll("[data-column]").map((column) => column.attributes("data-column"))
    const startDate = () => wrapper.find("[data-column='state.startDate']").findComponent({name: "KsDateAgo"})
    const card = () => wrapper.findComponent(KsDataTable).vm.$attrs.mobileColumns as {title: string; meta: string[]}
    return {wrapper, columns, startDate, card}
}

describe("Executions columns set by a host page", () => {
    let originalTitle: string

    beforeEach(() => {
        originalTitle = document.title
        localStorage.clear()
        setActivePinia(routedPinia())
    })

    afterEach(() => {
        document.title = originalTitle
    })

    it("leaves the id column out when the host hides it", async () => {
        expect((await mountExecutions()).columns()).toContain("id")
        expect((await mountExecutions({hidden: ["id"]})).columns()).not.toContain("id")
    })

    it("keeps a hidden id out of the card a row becomes on a phone", async () => {
        const shown = (await mountExecutions()).card()
        const hidden = (await mountExecutions({hidden: ["id"]})).card()

        expect([shown.title, ...shown.meta]).toContain("id")
        expect([hidden.title, ...hidden.meta]).not.toContain("id")
    })

    it("shows the host's default columns, in the host's order", async () => {
        const {columns} = await mountExecutions({hidden: ["id"], defaultColumns: ["state.startDate", "flowId", "state.current"]})

        expect(columns()).toEqual(["state.startDate", "flowId", "state.current"])
    })

    it("renders what the host puts under the filter bar", async () => {
        const {wrapper} = await mountExecutions({filter: true}, {afterFilter: "<span data-test=\"host-scope\" />"})

        expect(wrapper.find("[data-test=host-scope]").exists()).toBe(true)
    })

    it("shows the start date as time elapsed only when the host asks for it", async () => {
        expect((await mountExecutions()).startDate().props("inverted")).toBe(true)
        expect((await mountExecutions({relativeDates: true})).startDate().props("inverted")).toBe(false)
    })
})
