import {describe, expect, it, vi} from "vitest"
import {useExecutionsDensity} from "./useExecutionsDensity"

const chartPreview = vi.fn().mockResolvedValue({results: [], ignoredFilters: []})

vi.mock("../stores/dashboard", () => ({
    useDashboardStore: () => ({chartPreview}),
}))

describe("useExecutionsDensity", () => {
    it("should send label filters to the density chart keyed by label, next to the time window", async () => {
        const endMs = Date.parse("2026-12-01T12:00:00Z")

        await useExecutionsDensity().fetchDensity({
            "filters[and][0][labels][NOT_IN][system.from]": ["ui"],
            "filters[timeRange][EQUALS]": "PT1H",
        }, endMs - 3_600_000, endMs, endMs)

        const filters = chartPreview.mock.calls[0][0].globalFilter.filters
        expect(filters[0]).toEqual({field: "labels", operation: "NOT_IN", value: {"system.from": "ui"}})
        expect(filters.map((filter: {field: string}) => filter.field)).toEqual(["labels", "startDate"])
    })
})
