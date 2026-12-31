import {describe, expect, it} from "vitest"
import {chartFiltersFromQuery, originFiltersAsLabelFilters} from "./executionOrigin"
import {routeQueryToQueryFilters} from "./queryFilters"

const SYSTEM_FROM_IN = "filters[and][0][labels][IN][system.from]"

describe("originFiltersAsLabelFilters", () => {
    it("should rewrite an origin filter to the system.from label in its own AND slot", () => {
        expect(originFiltersAsLabelFilters({
            "filters[origin][IN]": "ui,trigger",
            "filters[state][IN]": "FAILED",
        })).toEqual({
            [SYSTEM_FROM_IN]: ["ui", "trigger"],
            "filters[state][IN]": "FAILED",
        })
    })

    it("should keep the origin inside the group it was set in, after the slots that group already uses", () => {
        expect(originFiltersAsLabelFilters({
            "filters[or][1][and][0][state][IN]": "FAILED",
            "filters[or][1][origin][NOT_IN]": ["ui"],
        })).toEqual({
            "filters[or][1][and][0][state][IN]": "FAILED",
            "filters[or][1][and][1][labels][NOT_IN][system.from]": ["ui"],
        })
    })

    it("should drop an origin filter with no value or an operation the label cannot express", () => {
        expect(originFiltersAsLabelFilters({
            "filters[origin][IN]": "",
            "filters[origin][EQUALS]": "ui",
        })).toEqual({})
    })

    it("should match any of the origins for IN, even next to a label IN on another key", () => {
        expect(routeQueryToQueryFilters(originFiltersAsLabelFilters({
            "filters[origin][IN]": "ui,trigger",
            "filters[labels][IN][env]": "prod",
        }))).toEqual([
            {field: "labels", operation: "IN", value: {env: "prod"}},
            {
                logical: "or",
                children: [
                    {field: "labels", operation: "IN", value: {"system.from": "ui"}},
                    {field: "labels", operation: "IN", value: {"system.from": "trigger"}},
                ],
            },
        ])
    })

    it("should exclude every origin for NOT_IN", () => {
        expect(routeQueryToQueryFilters(originFiltersAsLabelFilters({"filters[origin][NOT_IN]": "ui,trigger"}))).toEqual([
            {
                logical: "and",
                children: [
                    {field: "labels", operation: "NOT_IN", value: {"system.from": "ui"}},
                    {field: "labels", operation: "NOT_IN", value: {"system.from": "trigger"}},
                ],
            },
        ])
    })
})

describe("chartFiltersFromQuery", () => {
    it("should send chart filters in the same shape as search, with label keys kept as maps", () => {
        const query = {"filters[state][IN]": "FAILED", "filters[labels][EQUALS][env]": "prod"}
        expect(chartFiltersFromQuery(query)).toEqual(routeQueryToQueryFilters(query))
        expect(chartFiltersFromQuery(query)).toContainEqual({field: "labels", operation: "EQUALS", value: {env: "prod"}})
    })

    it("should send the origin to charts as a keyed system.from label filter", () => {
        expect(chartFiltersFromQuery({
            "filters[state][IN]": "FAILED",
            "filters[origin][IN]": "trigger",
        })).toEqual([
            {field: "state", operation: "IN", value: "FAILED"},
            {field: "labels", operation: "IN", value: {"system.from": "trigger"}},
        ])
    })

    it("should send several origins as an OR group of system.from label filters", () => {
        expect(chartFiltersFromQuery({"filters[origin][IN]": "ui,trigger"})).toEqual([
            {
                logical: "or",
                children: [
                    {field: "labels", operation: "IN", value: {"system.from": "ui"}},
                    {field: "labels", operation: "IN", value: {"system.from": "trigger"}},
                ],
            },
        ])
    })

    it("should keep an OR group, origin included, instead of flattening it", () => {
        expect(chartFiltersFromQuery({
            "filters[or][0][state][IN]": "FAILED",
            "filters[or][1][origin][IN]": "ui",
        })).toEqual([
            {
                logical: "or",
                children: [
                    {field: "state", operation: "IN", value: "FAILED"},
                    {field: "labels", operation: "IN", value: {"system.from": "ui"}},
                ],
            },
        ])
    })
})

describe("originFiltersAsLabelFilters with several origin filters", () => {
    it("should give IN and NOT_IN their own AND slots and accept arrays and spaced lists", () => {
        expect(originFiltersAsLabelFilters({
            "filters[and][2][state][IN]": "FAILED",
            "filters[origin][IN]": ["ui", "trigger"],
            "filters[origin][NOT_IN]": "ui, trigger",
        })).toEqual({
            "filters[and][2][state][IN]": "FAILED",
            "filters[and][3][labels][IN][system.from]": ["ui", "trigger"],
            "filters[and][4][labels][NOT_IN][system.from]": ["ui", "trigger"],
        })
    })
})
