import {describe, expect, it, vi, beforeEach, afterEach} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../../tests/unit/i18nMount"

const {generate} = vi.hoisted(() => ({generate: vi.fn()}))

vi.mock("../composables/useDashboards", () => ({
    useChartGenerator: () => ({EMPTY_TEXT: "", generate, requestFilters: {value: []}}),
    isPaginationEnabled: () => true,
}))

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {}, query: {}}),
    useRouter: () => ({push: vi.fn()}),
}))

import Table from "./Table.vue"

const mountTable = () =>
    i18nMount(Table, {
        props: {
            dashboardId: "d1",
            chart: {
                id: "executions",
                type: "io.kestra.plugin.core.dashboard.chart.Table",
                data: {type: "io.kestra.plugin.core.dashboard.data.Executions", columns: {state: {field: "STATE"}}},
            },
        },
        global: {
            stubs: {KsNoData: true, TableQuickFilter: true, Motion: true},
        },
    })

describe("Table export parameters", () => {
    beforeEach(() => {
        generate.mockReset()
        generate.mockResolvedValue({results: [{state: "SUCCESS"}], total: 16})
    })

    afterEach(() => sessionStorage.clear())

    it("reports the page and the quick filter the table is currently showing", async () => {
        const wrapper = mountTable()
        await flushPromises()

        wrapper.findComponent({name: "TableQuickFilter"}).vm.$emit(
            "change",
            {field: "state", operation: "IN", value: ["FAILED"]},
            "failed",
        )
        await flushPromises()

        wrapper.findComponent({name: "KsDataTable"}).vm.$emit("update:pageSize", 10)
        wrapper.findComponent({name: "KsDataTable"}).vm.$emit("update:currentPage", 2)
        await flushPromises()

        expect(wrapper.vm.exportParameters()).toEqual({
            pageNumber: 2,
            pageSize: 10,
            filters: [{field: "state", operation: "IN", value: ["FAILED"]}],
        })
    })
})
