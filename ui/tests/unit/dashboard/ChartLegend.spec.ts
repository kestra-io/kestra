import {describe, expect, test} from "vitest"
import {mount} from "@vue/test-utils"
import ChartLegend from "../../../src/components/dashboard/sections/ChartLegend.vue"

describe("ChartLegend", () => {
    test("wraps each level count in parentheses", () => {
        const wrapper = mount(ChartLegend, {
            props: {
                items: [
                    {label: "INFO", color: "#5B9CFF", count: 1292},
                    {label: "ERROR", color: "#F05A5A", count: 61},
                ],
            },
        })

        expect(wrapper.text()).toContain("INFO (1292)")
        expect(wrapper.text()).toContain("ERROR (61)")
    })

    test("renders duration aggregations through the provided formatter", () => {
        const wrapper = mount(ChartLegend, {
            props: {
                items: [
                    {label: "SUCCESS", color: "#028090", count: 6.3},
                    {label: "FAILED", color: "#F05A5A", count: 0.11},
                ],
                formatValue: (value: number) => `${value.toFixed(2)}s`,
            },
        })

        expect(wrapper.text()).toContain("SUCCESS (6.30s)")
        expect(wrapper.text()).toContain("FAILED (0.11s)")
        expect(wrapper.text()).not.toContain("(6.3)")
    })

    test("shows a value as it is unless the chart gives it a display name", () => {
        const wrapper = mount(ChartLegend, {
            props: {
                items: [
                    {label: "AB0309", color: "#5B9CFF", count: 5},
                    {label: "myABC_id", color: "#F05A5A", count: 3},
                    {label: "SUCCESS", color: "#028090", count: 2, displayName: "Success"},
                ],
            },
        })

        expect(wrapper.text()).toMatch(/AB0309 \(5\).*myABC_id \(3\).*Success \(2\)/)
    })
})
