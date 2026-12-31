import {beforeEach, describe, expect, it, vi} from "vitest"
import {MAX_PREVIEW_PAGE_SIZE, MAX_ROWS_PAGES, useExecutionsDensity} from "./useExecutionsDensity"

const dashboardStore = vi.hoisted(() => ({chartPreview: vi.fn()}))

vi.mock("../stores/dashboard", () => ({useDashboardStore: () => dashboardStore}))

const NOW_MS = Date.parse("2026-10-22T12:00:00.000Z")
const HOUR_MS = 3_600_000
const QUERY = {"filters[namespace][PREFIX]": "company"}

const row = (flowId: string, overrides: Record<string, unknown> = {}) => ({
    date: "2026-10-22T11:00:00.000Z", state: "SUCCESS", namespace: "company", flowId, total: 3, ...overrides,
})

const MINUTE_MS = 60_000
const DAY_MS = 24 * HOUR_MS

interface FakeExecution {flowId: string; state: string; startMs: number; endMs?: number}
interface PreviewFilter {field: string; operation: string; value: string}

function serveExecutions(executions: FakeExecution[]) {
    return ({globalFilter}: {globalFilter: {filters: PreviewFilter[]}}) => {
        const bound = (field: string, operation: string) => {
            const filter = globalFilter.filters.find(candidate => candidate.field === field && candidate.operation === operation)
            return filter === undefined ? undefined : Date.parse(filter.value)
        }
        const startFrom = bound("startDate", "GREATER_THAN_OR_EQUAL_TO") ?? -Infinity
        const startBefore = bound("startDate", "LESS_THAN") ?? Infinity
        const endBy = bound("endDate", "LESS_THAN_OR_EQUAL_TO")
        const bucketMs = backendBucketMs((startBefore === Infinity ? NOW_MS : startBefore) - startFrom)
        const buckets = new Map<string, Record<string, unknown>>()
        executions
            .filter(execution => execution.startMs >= startFrom && execution.startMs < startBefore)
            .filter(execution => endBy === undefined || (execution.endMs !== undefined && execution.endMs <= endBy))
            .forEach(execution => {
                const date = new Date(Math.floor(execution.startMs / bucketMs) * bucketMs).toISOString()
                const key = [date, execution.flowId, execution.state].join("|")
                const bucket = buckets.get(key) ?? row(execution.flowId, {date, state: execution.state, total: 0})
                buckets.set(key, {...bucket, total: Number(bucket.total) + 1})
            })
        const results = [...buckets.values()]
        return Promise.resolve({results, total: results.length})
    }
}

function backendBucketMs(spanMs: number) {
    if (Math.floor(spanMs / DAY_MS) > 1) return DAY_MS
    return Math.floor(spanMs / HOUR_MS) > 6 ? HOUR_MS : MINUTE_MS
}

describe("useExecutionsDensity", () => {
    beforeEach(() => {
        dashboardStore.chartPreview.mockReset()
        dashboardStore.chartPreview.mockResolvedValue({results: [], total: 0})
    })

    it("should keep the toolbar density as one complete date and state query, without pagination", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [row("a"), row("b", {total: 4})], total: 2})

        const density = await useExecutionsDensity().fetchDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        const [request] = dashboardStore.chartPreview.mock.calls[0]
        expect(request.globalFilter).not.toHaveProperty("pageSize")
        expect(request.chart).not.toMatch(/FLOW_ID/)
        expect(density.points).toHaveLength(2)
    })

    it("should send label filters to the density chart keyed by label, next to the time window", async () => {
        const endMs = Date.parse("2026-12-01T12:00:00Z")

        await useExecutionsDensity().fetchDensity({
            "filters[and][0][labels][NOT_IN][system.from]": ["ui"],
            "filters[timeRange][EQUALS]": "PT1H",
        }, endMs - 3_600_000, endMs, endMs)

        const filters = dashboardStore.chartPreview.mock.calls[0][0].globalFilter.filters
        expect(filters[0]).toEqual({field: "labels", operation: "NOT_IN", value: {"system.from": "ui"}})
        expect(filters.map((filter: {field: string}) => filter.field)).toEqual(["labels", "startDate"])
    })

    it("should send several origins and another label as flat filters, since charts reject logical groups", async () => {
        const endMs = Date.parse("2026-12-01T12:00:00Z")

        await useExecutionsDensity().fetchDensity({
            "filters[labels][IN][team]": "data",
            "filters[and][0][labels][IN][system.from]": ["ui", "trigger"],
            "filters[and][1][labels][NOT_IN][system.from]": ["mcp", "api"],
        }, endMs - 3_600_000, endMs, endMs)

        const filters = dashboardStore.chartPreview.mock.calls[0][0].globalFilter.filters
        expect(filters.filter((filter: {field?: string}) => filter.field === "labels")).toEqual([
            {field: "labels", operation: "IN", value: {team: "data"}},
            {field: "labels", operation: "IN", value: {"system.from": ["ui", "trigger"]}},
            {field: "labels", operation: "NOT_IN", value: {"system.from": "mcp"}},
            {field: "labels", operation: "NOT_IN", value: {"system.from": "api"}},
        ])
        expect(filters.every((filter: {logical?: string}) => filter.logical === undefined)).toBe(true)
    })
})

describe("useExecutionsDensity fetchRowDensity", () => {
    beforeEach(() => {
        dashboardStore.chartPreview.mockReset()
    })

    it("should query the visible range per namespace and flow without asking for a page larger than the server accepts", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [], total: 0})
        const startMs = NOW_MS - 2 * HOUR_MS

        await useExecutionsDensity().fetchRowDensity(QUERY, startMs, NOW_MS, NOW_MS)

        const [request] = dashboardStore.chartPreview.mock.calls[0]
        expect(request.globalFilter).toMatchObject({pageNumber: 1, pageSize: MAX_PREVIEW_PAGE_SIZE})
        expect(request.globalFilter.filters).toContainEqual({field: "startDate", operation: "GREATER_THAN_OR_EQUAL_TO", value: new Date(startMs).toISOString()})
        expect(request.chart).toMatch(/namespace:\s+field: NAMESPACE/)
        expect(request.chart).toMatch(/flowId:\s+field: FLOW_ID/)
        expect(request.chart).toMatch(/orderBy:/)
    })

    it("should return the per-flow rows and drop the ones that start after the requested range", async () => {
        dashboardStore.chartPreview.mockResolvedValue({
            results: [row("a"), row("b", {total: 4}), row("late", {date: "2026-10-22T12:00:00.000Z"})],
            total: 3,
        })

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        expect(rows.rowPoints.map(point => [point.flowId, point.count])).toEqual([["a", 3], ["b", 4]])
        expect(rows.isCapped).toBe(false)
    })

    it("should request every remaining page and merge them when a request holds more rows than one page", async () => {
        dashboardStore.chartPreview.mockImplementation(({globalFilter}) =>
            Promise.resolve({results: [row(`flow-page-${globalFilter.pageNumber}`)], total: 2500}),
        )

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        const requestedPages = dashboardStore.chartPreview.mock.calls.map(([request]) => request.globalFilter.pageNumber).sort()
        expect(requestedPages).toEqual([1, 2, 3])
        expect(dashboardStore.chartPreview.mock.calls.every(([request]) => request.globalFilter.pageSize <= 1000)).toBe(true)
        expect(rows.rowPoints.map(point => point.flowId).sort()).toEqual(["flow-page-1", "flow-page-2", "flow-page-3"])
        expect(rows.isCapped).toBe(false)
    })

    it("should count a row once when two pages return it", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [row("a")], total: 2000})

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        expect(rows.rowPoints).toHaveLength(1)
        expect(rows.rowPoints[0].count).toBe(3)
    })

    it("should stop after the first page and report a capped result when the rows exceed the page budget", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [row("a")], total: (MAX_ROWS_PAGES + 1) * MAX_PREVIEW_PAGE_SIZE})

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        expect(dashboardStore.chartPreview).toHaveBeenCalledTimes(1)
        expect(rows.isCapped).toBe(true)
    })

    it("should not report a capped result when the rows fill the page budget exactly", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [row("a")], total: MAX_ROWS_PAGES * MAX_PREVIEW_PAGE_SIZE})

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        expect(dashboardStore.chartPreview).toHaveBeenCalledTimes(MAX_ROWS_PAGES)
        expect(rows.isCapped).toBe(false)
    })

    it.each([
        ["the last 12 hours", NOW_MS],
        ["a past 12-hour range", NOW_MS - 2 * 24 * HOUR_MS],
    ])("should count once every run started in %s, even one ending after its chunk or still running", async (_, rangeEndMs) => {
        const rangeStartMs = rangeEndMs - 12 * HOUR_MS
        dashboardStore.chartPreview.mockImplementation(serveExecutions([
            {flowId: "long", state: "SUCCESS", startMs: rangeStartMs + 30 * MINUTE_MS, endMs: rangeEndMs - 30 * MINUTE_MS},
            {flowId: "running", state: "RUNNING", startMs: rangeStartMs + 7 * HOUR_MS},
            {flowId: "short", state: "SUCCESS", startMs: rangeStartMs + 4 * HOUR_MS, endMs: rangeStartMs + 4 * HOUR_MS + MINUTE_MS},
        ]))

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, rangeStartMs, rangeEndMs, NOW_MS)
        const density = await useExecutionsDensity().fetchDensity(QUERY, rangeStartMs, rangeEndMs, NOW_MS)

        expect(dashboardStore.chartPreview.mock.calls.length).toBeGreaterThan(2)
        expect(rows.rowPoints.map(point => [point.flowId, point.startMs - rangeStartMs, point.count]).sort()).toEqual([
            ["long", 30 * MINUTE_MS, 1], ["running", 7 * HOUR_MS, 1], ["short", 4 * HOUR_MS, 1],
        ])
        expect(density.points.reduce((total, point) => total + point.count, 0)).toBe(3)
    })

    it("should not request the remaining pages once the fetch is stale", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [row("a")], total: 3 * MAX_PREVIEW_PAGE_SIZE})

        await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS, () => true)

        expect(dashboardStore.chartPreview.mock.calls.map(([request]) => request.globalFilter.pageNumber)).toEqual([1])
    })

    it("should report the filters the chart could not apply", async () => {
        dashboardStore.chartPreview.mockResolvedValue({results: [], total: 0, ignoredFilters: ["q"]})

        const rows = await useExecutionsDensity().fetchRowDensity(QUERY, NOW_MS - 2 * HOUR_MS, NOW_MS, NOW_MS)

        expect(rows.ignoredFilters).toEqual(["q"])
    })
})
