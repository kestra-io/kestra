import {afterEach, describe, expect, it, vi} from "vitest"

vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {chartDefaultDuration: "PT24H"}}),
}))

import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
import {buildFullQuery, chartDrillDownTarget, registerDrillDown} from "./chartDrillDown"
import type {ColorByValue} from "../types"
import {DEFAULT_BAR_CATEGORY_LIMIT, MAX_FILLED_TIME_BUCKETS, CATEGORICAL_SLOTS, byCategoryRank, categoryDisplayName, chartCategoryColors, fillTimeBucketLabels, formatNumber, rankStackedBars, toEchartsParams} from "./charts"

// @ts-expect-error - plain .mjs module shared with the token linters
import {knownTokens} from "../../../../scripts/tokens/knownTokens.mjs"

const EXEC = "io.kestra.plugin.core.dashboard.data.Executions"
const LOGS = "io.kestra.plugin.core.dashboard.data.Logs"
const FLOWS = "io.kestra.plugin.core.dashboard.data.Flows"
const METRICS = "io.kestra.plugin.core.dashboard.data.Metrics"

describe("chartDrillDownTarget — chart where and clicked dimensions", () => {
    it("reproduces the CLEID dashboard: clicked label + the chart's where conditions, on the executions route", () => {
        const chart = {
            data: {
                type: EXEC,
                where: [
                    {field: "STATE", type: "NOT_EQUAL_TO", value: "SUCCESS"},
                    {field: "LABELS", key: "status", type: "NOT_EQUAL_TO", value: "init"},
                ],
            },
        }
        const result = chartDrillDownTarget(chart, [{column: {field: "LABELS", key: "cleid"}, value: "cleid-010"}])
        expect(result).toEqual({
            name: "executions/list",
            timeFiltered: true,
            query: {
                "filters[state][NOT_IN]": "SUCCESS",
                "filters[labels][NOT_EQUALS][status]": "init",
                "filters[labels][EQUALS][cleid]": "cleid-010",
            },
        })
    })

    it("maps a state-grouped executions pie to filters[state][IN] (state is multi-select)", () => {
        const result = chartDrillDownTarget({data: {type: EXEC}}, [{column: {field: "STATE"}, value: "FAILED"}])
        expect(result).toEqual({name: "executions/list", timeFiltered: true, query: {"filters[state][IN]": "FAILED"}})
    })

    it("routes a Logs chart to the logs list with logs-specific filter keys", () => {
        const result = chartDrillDownTarget({data: {type: LOGS}}, [{column: {field: "TASK_ID"}, value: "my-task"}])
        expect(result).toEqual({name: "logs/list", timeFiltered: true, query: {"filters[taskId][EQUALS]": "my-task"}})
    })

    it("returns null for a data source with no drill-down list (Metrics)", () => {
        expect(chartDrillDownTarget({data: {type: METRICS}}, [{column: {field: "NAMESPACE"}, value: "x"}])).toBeNull()
    })

    it("returns null when the chart has no data type", () => {
        expect(chartDrillDownTarget({data: {}}, [{column: {field: "STATE"}, value: "FAILED"}])).toBeNull()
        expect(chartDrillDownTarget(undefined, [{column: undefined, value: "FAILED"}])).toBeNull()
    })

    it("skips where conditions and dimensions with no list equivalent (superset, never wrong rows)", () => {
        const chart = {
            data: {
                type: EXEC,
                where: [
                    {field: "DURATION", type: "GREATER_THAN", value: 60}, // no executions filter -> skipped
                    {field: "LABELS", type: "EQUAL_TO", value: "x"},      // no key -> skipped
                    {field: "NAMESPACE", type: "EQUAL_TO", value: "io.kestra.test"},
                ],
            },
        }
        // NAMESPACE is multi-select -> EQUAL_TO becomes IN; clicked FLOW_ID dimension also multi-select -> IN
        const result = chartDrillDownTarget(chart, [{column: {field: "FLOW_ID"}, value: "always-fail"}])
        expect(result).toEqual({
            name: "executions/list",
            timeFiltered: true,
            query: {
                "filters[namespace][IN]": "io.kestra.test",
                "filters[flowId][IN]": "always-fail",
            },
        })
    })

    it("joins array values for IN/NOT_IN where conditions", () => {
        const chart = {data: {type: EXEC, where: [{field: "STATE", type: "IN", value: ["FAILED", "WARNING"]}]}}
        const result = chartDrillDownTarget(chart, [{column: {field: "LABELS", key: "cleid"}, value: "cleid-001"}])
        expect(result?.query["filters[state][IN]"]).toBe("FAILED,WARNING")
    })

    it("keeps the flow or namespace scope the chart was generated with", () => {
        const flowScope = chartDrillDownTarget({data: {type: EXEC}}, [{column: {field: "STATE"}, value: "FAILED"}], {
            filters: [
                {field: "namespace", operation: "EQUALS", value: "company.team"},
                {field: "flowId", operation: "EQUALS", value: "retry"},
            ],
        })
        expect(flowScope?.query).toEqual({
            "filters[namespace][IN]": "company.team",
            "filters[flowId][IN]": "retry",
            "filters[state][IN]": "FAILED",
        })

        const namespaceScope = chartDrillDownTarget({data: {type: FLOWS}}, [], {
            filters: [
                {field: "namespace", operation: "PREFIX", value: "company"},
                {field: "flowId", operation: "EQUALS", value: "retry"},
            ],
        })
        expect(namespaceScope?.query).toEqual({"filters[namespace][PREFIX]": "company"})
    })

    it("drops a labels scope filter and keeps flowId as EQUALS on a Logs target", () => {
        const result = chartDrillDownTarget({data: {type: LOGS}}, [], {
            filters: [
                {field: "labels", operation: "EQUALS", value: {team: "data"}},
                {field: "flowId", operation: "EQUALS", value: "retry"},
            ],
        })
        expect(result?.query).toEqual({"filters[flowId][EQUALS]": "retry"})

        const executions = chartDrillDownTarget({data: {type: EXEC}}, [], {
            filters: [{field: "labels", operation: "EQUALS", value: {team: "data"}}],
        })
        expect(executions?.query).toEqual({})
    })

    it("routes a Flows chart to the flows list, carrying a namespace where", () => {
        const chart = {
            data: {
                type: FLOWS,
                where: [{field: "NAMESPACE", type: "NOT_EQUAL_TO", value: "system"}],
            },
        }
        const result = chartDrillDownTarget(chart, [{column: {field: "NAMESPACE"}, value: "dashboard.test"}])
        expect(result).toEqual({
            name: "flows/list",
            timeFiltered: false, // flows have no time dimension
            query: {
                "filters[namespace][NOT_IN]": "system",
                "filters[namespace][IN]": "dashboard.test",
            },
        })
    })

    it("passes non-equality operators through on a multi-select field (namespace CONTAINS)", () => {
        const chart = {data: {type: EXEC, where: [{field: "NAMESPACE", type: "CONTAINS", value: "kestra"}]}}
        const result = chartDrillDownTarget(chart, [{column: undefined, value: "x"}])
        expect(result?.query).toEqual({"filters[namespace][CONTAINS]": "kestra"})
    })

    it("supports drill-down for data sources registered via registerDrillDown, incl. metadata-style key-value filters", () => {
        registerDrillDown("CustomEntity", {
            route: "custom/list",
            fieldKey: {NAMESPACE: "namespace", TYPE: "type", METADATA: "metadata"},
            multiSelect: ["namespace"],
            timeFiltered: false,
        })

        const chart = {
            data: {
                type: "io.kestra.plugin.x.dashboard.data.CustomEntity",
                where: [{field: "TYPE", type: "EQUAL_TO", value: "vm"}],
            },
        }
        // A metadata-keyed dimension (e.g. grouped by metadata.os) is encoded as a nested key-value filter.
        const result = chartDrillDownTarget(chart, [{column: {field: "METADATA", key: "os"}, value: "linux"}])
        expect(result).toEqual({
            name: "custom/list",
            timeFiltered: false,
            query: {
                "filters[type][EQUALS]": "vm",
                "filters[metadata][EQUALS][os]": "linux",
            },
        })
    })
})

describe("chartDrillDownTarget — page filters and time window", () => {
    const STATE_SEGMENT = [{column: {field: "STATE"}, value: "SUCCESS"}]

    it("carries the list page filters alongside the clicked segment", () => {
        const target = chartDrillDownTarget({data: {type: EXEC}}, STATE_SEGMENT, {
            routeQuery: {"filters[namespace][IN]": "system", "filters[flowId][IN]": "test"},
        })
        expect(target?.query).toEqual({
            "filters[namespace][IN]": "system",
            "filters[flowId][IN]": "test",
            "filters[state][IN]": "SUCCESS",
        })
    })

    it("lets every clicked dimension narrow a page filter on the same field", () => {
        const target = chartDrillDownTarget(
            {data: {type: EXEC}},
            [...STATE_SEGMENT, {column: {field: "FLOW_ID"}, value: "my-flow"}],
            {routeQuery: {"filters[state][IN]": "RUNNING", "filters[flowId][IN]": "other"}},
        )
        expect(target?.query).toEqual({
            "filters[state][IN]": "SUCCESS",
            "filters[flowId][IN]": "my-flow",
        })
    })

    it("carries the page's own time range when no bucket was clicked", () => {
        const target = chartDrillDownTarget({data: {type: EXEC}}, STATE_SEGMENT, {
            routeQuery: {"filters[timeRange][EQUALS]": "PT7D"},
        })
        expect(target?.timeWindow).toEqual({"filters[timeRange][EQUALS]": "PT7D"})
    })

    it("prefers the clicked bucket over the page's own time range", () => {
        const target = chartDrillDownTarget({data: {type: EXEC}}, STATE_SEGMENT, {
            routeQuery: {"filters[timeRange][EQUALS]": "PT7D"},
            dateRange: {startDate: "2026-08-28T00:00:00.000Z", endDate: "2026-08-28T23:59:59.999Z"},
        })
        expect(target?.timeWindow).toEqual({
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-08-28T00:00:00.000Z",
            "filters[endDate][LESS_THAN_OR_EQUAL_TO]": "2026-08-28T23:59:59.999Z",
        })
    })
})

describe("buildFullQuery", () => {
    it("emits the resolved time window instead of the chart default duration", () => {
        const query = buildFullQuery({
            name: "executions/list",
            query: {"filters[state][IN]": "SUCCESS"},
            timeFiltered: true,
            timeWindow: {"filters[timeRange][EQUALS]": "PT7D"},
        })
        expect(query).toEqual({
            "filters[state][IN]": "SUCCESS",
            "filters[timeRange][EQUALS]": "PT7D",
            scope: "USER",
        })
    })

    it("falls back to the chart default duration when no window was resolved", () => {
        const query = buildFullQuery({name: "executions/list", query: {}, timeFiltered: true})
        expect(query).toEqual({"filters[timeRange][EQUALS]": "PT24H", scope: "USER"})
    })

    it("emits no time filter at all for a list that is not time filtered", () => {
        // A TimeSeries over a timeless data source (EE assets grouped by CREATED) still resolves a
        // bucket on click, and `flows/list` / `assets/list` are not built to accept one.
        const target = chartDrillDownTarget(
            {data: {type: FLOWS}},
            [{column: {field: "NAMESPACE"}, value: "dashboard.test"}],
            {
                routeQuery: {"filters[timeRange][EQUALS]": "PT7D"},
                dateRange: {startDate: "2026-08-28T00:00:00.000Z", endDate: "2026-08-28T23:59:59.999Z"},
            },
        )

        expect(buildFullQuery(target!)).toEqual({
            "filters[namespace][IN]": "dashboard.test",
            scope: "USER",
        })
    })
})

describe("rankStackedBars", () => {
    const opts = {categoryKey: "namespace", stackKeys: ["state"], valueKey: "count"}

    it("groups by category and produces one series per distinct stack key", () => {
        const rows = [
            {namespace: "a", state: "SUCCESS", count: 10},
            {namespace: "a", state: "FAILED", count: 2},
            {namespace: "b", state: "SUCCESS", count: 5},
        ]
        const result = rankStackedBars(rows, opts)
        expect(result.series.map((s) => s.name)).toEqual(expect.arrayContaining(["SUCCESS", "FAILED"]))
        expect(result.series.length).toBe(2)
    })

    it("ranks categories by total descending", () => {
        const rows = [
            {namespace: "low", state: "SUCCESS", count: 1},
            {namespace: "high", state: "SUCCESS", count: 100},
            {namespace: "mid", state: "SUCCESS", count: 50},
        ]
        const result = rankStackedBars(rows, opts)
        expect(result.categories).toEqual(["high", "mid", "low"])
        expect(result.totals).toEqual([100, 50, 1])
    })

    it("folds categories beyond the limit into Others, sets othersCount and othersNames", () => {
        const rows = Array.from({length: 10}, (_, i) => ({
            namespace: `ns-${i}`,
            state: "SUCCESS",
            count: 10 - i,
        }))
        const result = rankStackedBars(rows, {...opts, limit: 3})
        expect(result.categories.length).toBe(3)
        expect(result.othersCount).toBe(7)
        expect(result.othersNames.length).toBe(7)
        expect(result.othersNames).toEqual(expect.arrayContaining(["ns-3", "ns-4", "ns-5", "ns-6", "ns-7", "ns-8", "ns-9"]))
    })

    it("adds a trailing Others column on every series when folding", () => {
        const rows = Array.from({length: 5}, (_, i) => ({
            namespace: `ns-${i}`,
            state: "SUCCESS",
            count: 5 - i,
        }))
        const result = rankStackedBars(rows, {...opts, limit: 3})
        expect(result.series[0].data.length).toBe(4)
        const othersTotal = result.totals[result.totals.length - 1]
        expect(othersTotal).toBe(3) // ns-0=5,ns-1=4,ns-2=3 in top; ns-3=2,ns-4=1 folded -> 2+1=3
    })

    it("Others column totals reconcile with the sum of folded buckets", () => {
        const rows = [
            {namespace: "a", state: "SUCCESS", count: 10},
            {namespace: "a", state: "FAILED", count: 5},
            {namespace: "b", state: "SUCCESS", count: 8},
            {namespace: "c", state: "SUCCESS", count: 3},
            {namespace: "c", state: "FAILED", count: 2},
        ]
        const result = rankStackedBars(rows, {...opts, limit: 2})
        expect(result.othersCount).toBe(1)
        expect(result.othersNames).toEqual(["c"])
        const successSeries = result.series.find((s) => s.name === "SUCCESS")!
        const failedSeries = result.series.find((s) => s.name === "FAILED")!
        const othersIdx = result.categories.length
        expect(successSeries.data[othersIdx]).toBe(3)
        expect(failedSeries.data[othersIdx]).toBe(2)
        expect(result.totals[othersIdx]).toBe(5)
    })

    it("does not fold when categories are within the limit, othersCount is 0", () => {
        const rows = [
            {namespace: "a", state: "SUCCESS", count: 10},
            {namespace: "b", state: "SUCCESS", count: 5},
        ]
        const result = rankStackedBars(rows, opts)
        expect(result.othersCount).toBe(0)
        expect(result.othersNames).toEqual([])
        expect(result.series[0].data.length).toBe(2)
        expect(result.totals.length).toBe(2)
    })

    it("limit 0 disables folding and shows all categories", () => {
        const rows = Array.from({length: DEFAULT_BAR_CATEGORY_LIMIT + 5}, (_, i) => ({
            namespace: `ns-${i}`,
            state: "SUCCESS",
            count: 1,
        }))
        const result = rankStackedBars(rows, {...opts, limit: 0})
        expect(result.othersCount).toBe(0)
        expect(result.categories.length).toBe(DEFAULT_BAR_CATEGORY_LIMIT + 5)
    })

    it("negative limit disables folding", () => {
        const rows = Array.from({length: 5}, (_, i) => ({namespace: `ns-${i}`, state: "SUCCESS", count: 1}))
        const result = rankStackedBars(rows, {...opts, limit: -1})
        expect(result.othersCount).toBe(0)
        expect(result.categories.length).toBe(5)
    })

    it("returns empty categories and series for empty rows", () => {
        const result = rankStackedBars([], opts)
        expect(result.categories).toEqual([])
        expect(result.series).toEqual([])
        expect(result.totals).toEqual([])
        expect(result.othersCount).toBe(0)
        expect(result.othersNames).toEqual([])
    })

    it("sums multiple rows with the same category and stack key", () => {
        const rows = [
            {namespace: "a", state: "SUCCESS", count: 4},
            {namespace: "a", state: "SUCCESS", count: 6},
        ]
        const result = rankStackedBars(rows, opts)
        expect(result.categories).toEqual(["a"])
        expect(result.totals).toEqual([10])
        expect(result.series[0].data[0]).toBe(10)
    })

    it("aligns series data to categories order", () => {
        const rows = [
            {namespace: "low", state: "SUCCESS", count: 1},
            {namespace: "high", state: "SUCCESS", count: 100},
        ]
        const result = rankStackedBars(rows, opts)
        expect(result.categories[0]).toBe("high")
        const successSeries = result.series.find((s) => s.name === "SUCCESS")!
        expect(successSeries.data[0]).toBe(100)
        expect(successSeries.data[1]).toBe(1)
    })
})

describe("fillTimeBucketLabels", () => {
    const HOURLY = {format: "YYYY-MM-DD HH:00", unit: "hour"} as const

    it("fills the hourly buckets between the earliest and latest dates", () => {
        const labels = fillTimeBucketLabels(
            ["2026-08-19 20:00:00", "2026-08-19 23:00:00", "2026-08-20 01:00:00"],
            HOURLY,
        )
        expect(labels).toEqual([
            "2026-08-19 20:00",
            "2026-08-19 21:00",
            "2026-08-19 22:00",
            "2026-08-19 23:00",
            "2026-08-20 00:00",
            "2026-08-20 01:00",
        ])
    })

    it("returns a single label when all dates share one bucket", () => {
        const labels = fillTimeBucketLabels(
            ["2026-08-19 20:00:00", "2026-08-19 20:00:00"],
            HOURLY,
        )
        expect(labels).toEqual(["2026-08-19 20:00"])
    })

    it("fills day buckets across a month boundary", () => {
        const labels = fillTimeBucketLabels(
            ["2026-08-30 10:00:00", "2026-09-02 08:00:00"],
            {format: "YYYY-MM-DD", unit: "day"},
        )
        expect(labels).toEqual(["2026-08-30", "2026-08-31", "2026-09-01", "2026-09-02"])
    })

    it("renders one distinct label per ISO week for a weekly grouping", () => {
        const labels = fillTimeBucketLabels(
            ["2026-08-31 10:00:00", "2026-09-14 08:00:00"],
            {format: "GGGG-[W]WW", unit: "week"},
        )
        expect(labels).toEqual(["2026-W36", "2026-W37", "2026-W38"])
    })

    it("keeps weeks in time order across New Year with the ISO week-year", () => {
        const labels = fillTimeBucketLabels(
            ["2025-12-15 00:00:00", "2025-12-22 00:00:00", "2025-12-29 00:00:00", "2026-01-05 00:00:00"],
            {format: "GGGG-[W]WW", unit: "week"},
        )
        expect(labels).toEqual(["2025-W51", "2025-W52", "2026-W01", "2026-W02"])
    })

    it("keeps values that are not valid dates as labels verbatim", () => {
        const labels = fillTimeBucketLabels(["not-a-date"], HOURLY)
        expect(labels).toEqual(["not-a-date"])
    })

    it("returns an empty array for empty input", () => {
        expect(fillTimeBucketLabels([], HOURLY)).toEqual([])
    })

    it("stops filling at the bucket cap but keeps every data label", () => {
        const labels = fillTimeBucketLabels(
            ["2026-01-01 00:00:00", "2026-08-19 20:00:00"],
            {format: "YYYY-MM-DD HH:mm", unit: "minute"},
        )
        expect(labels.length).toBe(MAX_FILLED_TIME_BUCKETS + 1)
        expect(labels).toContain("2026-08-19 20:00")
    })
})

describe("toEchartsParams", () => {
    it("keeps the fields of a well-formed click payload", () => {
        expect(toEchartsParams({name: "a", seriesName: "s", seriesType: "bar", dataIndex: 2, value: 5, percent: 12.5, extra: true}))
            .toEqual({name: "a", seriesName: "s", seriesType: "bar", dataIndex: 2, value: 5, percent: 12.5})
    })

    it("drops fields holding the wrong type instead of trusting them", () => {
        expect(toEchartsParams({name: 1, seriesName: {}, seriesType: null, dataIndex: "2", percent: "10"}))
            .toEqual({name: undefined, seriesName: undefined, seriesType: undefined, dataIndex: undefined, value: undefined, percent: undefined})
    })

    it.each([undefined, null, "bar", 3])("returns an empty payload for %s", (raw) => {
        expect(toEchartsParams(raw)).toEqual({name: undefined, seriesName: undefined, seriesType: undefined, dataIndex: undefined, value: undefined, percent: undefined})
    })
})

describe("chartCategoryColors", () => {
    const root = document.documentElement.style
    const slots = Array.from({length: CATEGORICAL_SLOTS}, (_, i) => `--ks-chart-categorical-${i + 1}`)

    afterEach(() => {
        ["--ks-chart-warning", "--ks-chart-failed", "--ks-chart-success"].forEach((token) => root.removeProperty(token))
        slots.forEach((slot) => root.removeProperty(slot))
    })

    it("declares a token for every palette slot", () => {
        const known: Set<string> = knownTokens()
        expect(slots.filter((token) => !known.has(token))).toEqual([])
    })

    it("uses the hex color configured for a value, also for the last part of a stacked value", () => {
        const colors = chartCategoryColors("light", ["critical", "company.team, critical"], [{value: "critical", color: "#d32f2f"}])
        expect(colors.get("critical")).toBe("#d32f2f")
        expect(colors.get("company.team, critical")).toBe("#d32f2f")
    })

    it("uses the theme color of a configured state name", () => {
        root.setProperty("--ks-chart-warning", "#ffa500")
        expect(chartCategoryColors("light", ["high"], [{value: "high", color: "warning"}]).get("high")).toBe("#ffa500")
    })

    it("keeps the status color of a state that is not listed or listed with only a label", () => {
        root.setProperty("--ks-chart-failed", "#cc1d1f")
        root.setProperty("--ks-chart-success", "#12a072")

        const colors = chartCategoryColors("light", ["FAILED", "SUCCESS"], [{value: "SUCCESS", label: "OK"}])

        expect(colors.get("FAILED")).toBe("#cc1d1f")
        expect(colors.get("SUCCESS")).toBe("#12a072")
    })

    it("gives every value without a color its own palette slot, including listed values with only a label", () => {
        slots.forEach((slot, i) => root.setProperty(slot, `#00000${i}`))
        const values = ["prod", "staging", "dev", "qa", "eu", "us", "asia", "batch", "stream", "ml"]

        const colors = chartCategoryColors("light", values, [{value: "prod", label: "Production"}])

        expect(new Set(values.map((value) => colors.get(value))).size).toBe(10)
        expect([...colors.values()].every((color) => color.startsWith("#00000"))).toBe(true)
    })

    it("does not repeat a palette color when a chart has more values than palette slots", () => {
        slots.forEach((slot, i) => root.setProperty(slot, `#00000${i}`))
        const values = ["prod", "staging", "dev", "qa", "eu", "us", "asia", "batch", "stream", "ml", "edge"]

        const colors = chartCategoryColors("light", values)

        expect(new Set(values.map((value) => colors.get(value))).size).toBe(11)
    })
})

describe("byCategoryRank", () => {
    it("puts listed values first in list order and keeps the others in place", () => {
        const order = byCategoryRank([{value: "low"}, {value: "critical"}, {value: "high"}])
        expect(["x", "high", "y", "critical", "low"].sort(order)).toEqual(["low", "critical", "high", "x", "y"])
    })
})

describe("categoryDisplayName", () => {
    const colorByValues = [{value: "by_priority.critical", label: "Critical"}, {value: "by_priority.low", color: "success"}]

    it("replaces a whole value or each matching part of a stacked value", () => {
        expect(categoryDisplayName("by_priority.critical", colorByValues)).toBe("Critical")
        expect(categoryDisplayName("security, by_priority.critical", colorByValues)).toBe("security, Critical")
    })

    it("returns undefined when the value has no label", () => {
        expect(categoryDisplayName("by_priority.low", colorByValues)).toBeUndefined()
        expect(categoryDisplayName("by_priority.medium", colorByValues)).toBeUndefined()
    })

    it("treats only the separator of stacked values as a split, for the label and for the rank alike", () => {
        const west = [{value: "west", label: "West"}]

        expect(categoryDisplayName("eu, west", west)).toBe("eu, West")
        expect(["x", "eu, west"].sort(byCategoryRank(west))).toEqual(["eu, west", "x"])
        expect(categoryDisplayName("eu,west", west)).toBeUndefined()
        expect(["x", "eu,west"].sort(byCategoryRank(west))).toEqual(["x", "eu,west"])
    })

    it("keeps a data value as the API returned it", () => {
        const flow = [{field: "FLOW_ID"}]

        expect(categoryDisplayName("AB0309", undefined, flow)).toBeUndefined()
        expect(categoryDisplayName("myABC_id", undefined, flow)).toBeUndefined()
        expect(categoryDisplayName("etl.Customers", undefined, flow)).toBeUndefined()
        expect(categoryDisplayName("SUCCESS", undefined, [{field: "LABELS"}])).toBeUndefined()
        expect(categoryDisplayName("my.custom.Type", undefined, [{field: "METADATA"}])).toBeUndefined()
    })

    it("labels a state, a log level or an asset type the way the rest of the UI shows it", () => {
        expect(categoryDisplayName("SUCCESS", undefined, [{field: "STATE"}])).toBe("Success")
        expect(categoryDisplayName("ERROR", undefined, [{field: "LEVEL"}])).toBe("Error")
        expect(categoryDisplayName("io.kestra.plugin.ee.assets.VM", undefined, [{field: "TYPE"}])).toBe("VM")
        expect(categoryDisplayName("custom_type", undefined, [{field: "TYPE"}])).toBeUndefined()
    })

    it("labels each part of a stacked value by its own column, a configured label first", () => {
        const columns = [{field: "FLOW_ID"}, {field: "STATE"}]

        expect(categoryDisplayName("AB0309, SUCCESS", undefined, columns)).toBe("AB0309, Success")
        expect(categoryDisplayName("AB0309, FAILED", [{value: "FAILED", label: "Broken"}], columns)).toBe("AB0309, Broken")
        expect(categoryDisplayName("SUCCESS, AB0309", undefined, [{field: "STATE"}])).toBeUndefined()
    })

    it("matches a value the editor preview parsed from YAML as a number", () => {
        const parsed = YAML_UTILS.parse<ColorByValue[]>("- value: 500\n  label: Server error\n- value: 200\n  label: OK")

        expect(categoryDisplayName("500", parsed)).toBe("Server error")
        expect(["500", "200"].sort(byCategoryRank(parsed))).toEqual(["500", "200"])
    })
})

describe("formatNumber", () => {
    it.each([
        [1234, "1,234"],
        [1234567.891, "1,234,567.89"],
        [3, "3"],
        [1.5, "1.5"],
        [101.78234, "101.78"],
        [0.004, "0.004"],
        [0.004123, "0.0041"],
        [0.0123, "0.012"],
        [-0.004, "-0.004"],
        [0, "0"],
    ])("shows %s as %s", (value, expected) => {
        expect(formatNumber(value)).toBe(expected)
    })
})
