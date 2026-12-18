import {describe, it, expect, vi} from "vitest"
import {defineComponent, h, ref} from "vue"
import {createPinia} from "pinia"
import {mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import type {Chart} from "../../../src/components/dashboard/composables/useDashboards"
import TimeSeries from "../../../src/components/dashboard/sections/TimeSeries.vue"

vi.mock("vue-router", () => ({
    useRoute: () => ({name: "home", params: {}, query: {"filters[timeRange][EQUALS]": "PT1H"}}),
}))

vi.mock("../../../src/components/dashboard/composables/chartDrillDown", () => ({
    useChartDrillDown: () => ({drillDown: vi.fn()}),
}))

vi.mock("../../../src/components/dashboard/composables/useDashboards", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../../src/components/dashboard/composables/useDashboards")>(),
    useChartGenerator: () => ({
        data: ref({total: 1, results: [{date: "2024-03-15T10:00:00.000Z", state: "SUCCESS", total: 3, duration: 12}]}),
        loading: ref(false),
        generate: vi.fn(),
    }),
}))

const KsEchartStub = defineComponent({
    name: "KsEchart",
    props: {seriesLabel: {type: Function, default: undefined}},
    setup(_, {expose}) {
        expose({getEchartsInstance: () => null})
        return () => h("div")
    },
})

const chart: Chart = {
    id: "by_state",
    type: "io.kestra.plugin.core.dashboard.chart.TimeSeries",
    chartOptions: {column: "date", colorByColumn: "state", legend: {enabled: true}},
    data: {
        type: "io.kestra.plugin.core.dashboard.data.Executions",
        columns: {
            date: {field: "START_DATE"},
            state: {field: "STATE"},
            total: {agg: "COUNT"},
            duration: {field: "DURATION", agg: "AVG", displayName: "Avg DURATION", graphStyle: "LINES"},
        },
    },
}

describe("TimeSeries series labels", () => {
    it("labels a state series but keeps the duration line's name as written", () => {
        const wrapper = mount(TimeSeries, {
            props: {chart, showDefault: true},
            global: {plugins: [createPinia(), createI18n({legacy: false, locale: "en", messages: {en: {}}})], stubs: {KsEchart: KsEchartStub, ChartLegend: true}},
        })
        const seriesLabel = wrapper.findComponent(KsEchartStub).props("seriesLabel") as (name: string) => string | undefined

        expect(seriesLabel("SUCCESS")).toBe("Success")
        expect(seriesLabel("Avg DURATION")).toBeUndefined()
    })
})
