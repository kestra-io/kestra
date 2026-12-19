import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h, ref} from "vue"
import {flushPromises} from "@vue/test-utils"
import {createPinia} from "pinia"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import LOGS_CHART from "../assets/logs_timeseries_chart.yaml?raw"
import type {Chart} from "../composables/useDashboards"
import TimeSeries from "./TimeSeries.vue"

vi.mock("vue-router", () => ({
    useRoute: () => ({name: "logs/list", params: {}, query: {"filters[timeRange][EQUALS]": "PT12H"}}),
}))

vi.mock("../composables/chartDrillDown", () => ({
    useChartDrillDown: () => ({drillDown: vi.fn()}),
}))

vi.mock("../composables/useDashboards", async (importOriginal) => ({
    ...await importOriginal<typeof import("../composables/useDashboards")>(),
    useChartGenerator: () => ({
        data: ref({total: 1, results: [{date: "2024-03-15T16:00:00.000Z", level: "INFO", total: 1}]}),
        loading: ref(false),
        generate: vi.fn(),
    }),
}))

const handlers = vi.hoisted(() => ({
    zr: new Map<string, (event: {event: MouseEvent}) => void>(),
}))

const chartInstance = {
    convertToPixel: (_config: unknown, index: number) => 20 + index * 40,
    getWidth: () => 200,
    getZr: () => ({
        on: (event: string, handler: (event: {event: MouseEvent}) => void) => handlers.zr.set(event, handler),
        off: vi.fn(),
    }),
    on: vi.fn(),
    off: vi.fn(),
}

const KsEchartStub = defineComponent({
    name: "KsEchart",
    props: {options: {type: Object, default: () => ({})}},
    setup(_, {expose}) {
        expose({getEchartsInstance: () => chartInstance})
        return () => h("div")
    },
})

const logsChart = YAML_UTILS.parse<Chart>(LOGS_CHART)!

async function mountTimeSeries(selectable = false) {
    const wrapper = i18nMount(TimeSeries, {
        props: {chart: logsChart, showDefault: true, selectable},
        global: {plugins: [createPinia()], stubs: {KsEchart: KsEchartStub, ChartLegend: true}},
    })
    await flushPromises()
    return wrapper
}

describe("TimeSeries timezone", () => {
    const originalTz = process.env.TZ

    beforeEach(() => {
        process.env.TZ = "Asia/Kolkata"
        localStorage.setItem("timezone", "Europe/Paris")
        handlers.zr.clear()
    })

    afterEach(() => {
        if (originalTz === undefined) delete process.env.TZ
        else process.env.TZ = originalTz
        localStorage.removeItem("timezone")
    })

    it("labels buckets in the timezone from Settings rather than the browser timezone", async () => {
        const wrapper = await mountTimeSeries()

        const options = wrapper.getComponent(KsEchartStub).props("options") as {xAxis: {data: string[]}}
        expect(options.xAxis.data).toEqual(["2024-03-15 17:00"])
    })

    it("turns a brushed bucket back into the instant range shown in the Settings timezone", async () => {
        const wrapper = await mountTimeSeries(true)
        const mouseDown = handlers.zr.get("mousedown")

        expect(mouseDown).toBeDefined()
        mouseDown!({event: new MouseEvent("mousedown", {button: 0, clientX: 20})})
        window.dispatchEvent(new MouseEvent("mouseup", {clientX: 20}))
        await flushPromises()

        expect(wrapper.emitted("select")?.at(-1)?.[0]).toEqual({
            startDate: "2024-03-15T16:00:00.000Z",
            endDate: "2024-03-15T16:59:59.999Z",
        })
    })
})
