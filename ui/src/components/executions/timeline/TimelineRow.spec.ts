import {describe, expect, it} from "vitest"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import {defineComponent} from "vue"
import TimelineRow from "./TimelineRow.vue"
import type {TimelineExecution} from "../../../utils/executionsTimeline"


const stubs = {
    KsIconButton: defineComponent({name: "KsIconButton", template: "<button type=\"button\"><slot /></button>"}),
    TimelineBar: defineComponent({name: "TimelineBar", props: ["leftPercent", "widthPercent", "execution", "bucket", "zoomable"], emits: ["zoom-to-range"], template: "<div />"}),
}

const executions: TimelineExecution[] = [
    {id: "1", namespace: "company.team", flowId: "flow", state: "SUCCESS", startMs: 0, endMs: 1000},
]

function mountRow() {
    return i18nMount(TimelineRow, {
        props: {
            label: "company.team",
            executions,
            rangeStartMs: 0,
            rangeEndMs: 10_000,
            availableWidthPx: 600,
            packLanes: false,
            dimmedStates: new Set<string>(),
        },
        global: {stubs},
    })
}

describe("TimelineRow", () => {
    it("should expose the row label as a real button instead of a div faking one", () => {
        const wrapper = mountRow()

        const nameButton = wrapper.find(".name-button")
        expect(nameButton.element.tagName).toBe("BUTTON")
        expect(wrapper.find("[role=button]").exists()).toBe(false)
    })

    it("should emit drill-in when the row label button is clicked", async () => {
        const wrapper = mountRow()

        await wrapper.find(".name-button").trigger("click")

        expect(wrapper.emitted("drill-in")).toHaveLength(1)
    })

    it("should not show a persistent drill affordance when the row isn't drillable", () => {
        const wrapper = mountRow()

        expect(wrapper.find("[data-test=drill-chevron]").exists()).toBe(false)
    })

    it("should show a persistent drill affordance when the row is drillable", () => {
        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "company.team",
                executions,
                rangeStartMs: 0,
                rangeEndMs: 10_000,
                availableWidthPx: 600,
                packLanes: false,
                dimmedStates: new Set<string>(),
                drillable: true,
            },
            global: {stubs},
        })

        expect(wrapper.find("[data-test=drill-chevron]").exists()).toBe(true)
    })

    it("should collapse into a single lane instead of one sliver per run when a lane-packed burst would already bucket combined", () => {
        const overlapping: TimelineExecution[] = Array.from({length: 25}, (_, i) => ({
            id: `exec-${i}`,
            namespace: "company.team",
            flowId: "flow",
            state: "SUCCESS",
            startMs: i * 4,
            endMs: i * 4 + 200,
        }))

        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "flow",
                executions: overlapping,
                rangeStartMs: 0,
                rangeEndMs: 100_000,
                availableWidthPx: 600,
                packLanes: true,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        expect(wrapper.findAll(".timeline-lane")).toHaveLength(1)
    })

    it("should keep separate lanes for genuinely overlapping runs when zoomed in enough to tell them apart", () => {
        const overlapping: TimelineExecution[] = Array.from({length: 3}, (_, i) => ({
            id: `exec-${i}`,
            namespace: "company.team",
            flowId: "flow",
            state: "SUCCESS",
            startMs: i * 400,
            endMs: i * 400 + 1000,
        }))

        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "flow",
                executions: overlapping,
                rangeStartMs: 0,
                rangeEndMs: 2000,
                availableWidthPx: 600,
                packLanes: true,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        expect(wrapper.findAll(".timeline-lane")).toHaveLength(3)
    })

    it("should place concurrent runs started at the exact same moment on separate lanes when their bars are readable", () => {
        const threeMinutesMs = 3 * 60 * 1000
        const eightMinutesMs = 8 * 60 * 1000
        const concurrent: TimelineExecution[] = Array.from({length: 6}, (_, i) => ({
            id: `exec-${i}`,
            namespace: "company.team",
            flowId: "flow",
            state: "SUCCESS",
            startMs: 60_000,
            endMs: 60_000 + threeMinutesMs,
        }))

        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "flow",
                executions: concurrent,
                rangeStartMs: 0,
                rangeEndMs: eightMinutesMs,
                availableWidthPx: 600,
                packLanes: true,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        expect(wrapper.findAll(".timeline-lane")).toHaveLength(6)
        const bars = wrapper.findAllComponents({name: "TimelineBar"})
        expect(bars).toHaveLength(6)
        expect(bars.every(bar => bar.props("execution") !== undefined && bar.props("bucket") === undefined)).toBe(true)
    })

    it("should keep a run that outlasts the window inside the lane instead of overflowing it", () => {
        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "company.team",
                executions: [{id: "long", namespace: "company.team", flowId: "flow", state: "RUNNING", startMs: 8_000, endMs: 30_000}],
                rangeStartMs: 0,
                rangeEndMs: 10_000,
                availableWidthPx: 600,
                packLanes: false,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        const bar = wrapper.getComponent({name: "TimelineBar"})
        expect(bar.props("leftPercent")).toBe(80)
        expect(bar.props("leftPercent") + bar.props("widthPercent")).toBe(100)
    })

    it("should draw its bars from the aggregated counts at their granularity when it has no executions to draw", () => {
        const HOUR_MS = 3_600_000
        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "company.team",
                executions: [],
                densityPoints: [
                    {startMs: HOUR_MS, state: "SUCCESS", count: 700},
                    {startMs: 2 * HOUR_MS, state: "FAILED", count: 300},
                ],
                densityGranularityMs: HOUR_MS,
                rangeStartMs: 0,
                rangeEndMs: 24 * HOUR_MS,
                availableWidthPx: 1200,
                packLanes: false,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        const bars = wrapper.findAllComponents({name: "TimelineBar"})
        expect(bars.map(bar => bar.props("bucket").total)).toEqual([700, 300])
        expect(bars.every(bar => bar.props("zoomable"))).toBe(true)
    })

    it("should relay the zoom request of an aggregated bucket", () => {
        const wrapper = i18nMount(TimelineRow, {
            props: {
                label: "company.team",
                executions: [],
                densityPoints: [{startMs: 0, state: "SUCCESS", count: 5}],
                densityGranularityMs: 1000,
                rangeStartMs: 0,
                rangeEndMs: 10_000,
                availableWidthPx: 600,
                packLanes: false,
                dimmedStates: new Set<string>(),
            },
            global: {stubs},
        })

        wrapper.getComponent({name: "TimelineBar"}).vm.$emit("zoom-to-range", {startMs: 0, endMs: 1000})

        expect(wrapper.emitted("zoom-to-range")).toEqual([[{startMs: 0, endMs: 1000}]])
    })
})
