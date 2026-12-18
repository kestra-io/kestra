import {describe, test, expect} from "vitest"
import {
    readRouteLevelFilter,
    hasUnsupportedRouteLevelComparator,
    readAppliedLevelFilter,
    normalizeRouteLevelFilter,
    levelToRequestParams,
} from "./logLevelQuery"
import {Comparators} from "./filterTypes"
import type {AppliedFilter} from "./filterTypes"

const applied = (filters: Array<{key: string; value: unknown; comparator?: unknown}>) =>
    filters as unknown as AppliedFilter[]

describe("logLevelQuery", () => {
    describe("readRouteLevelFilter", () => {
        test("reads the GREATER_THAN_OR_EQUAL_TO filter as a min direction", () => {
            expect(
                readRouteLevelFilter({"filters[level][GREATER_THAN_OR_EQUAL_TO]": "WARN"}),
            ).toEqual({value: "WARN", direction: "min"})
        })

        test("reads the LESS_THAN_OR_EQUAL_TO filter as a max direction", () => {
            expect(
                readRouteLevelFilter({"filters[level][LESS_THAN_OR_EQUAL_TO]": "INFO"}),
            ).toEqual({value: "INFO", direction: "max"})
        })

        test("prefers the LESS_THAN_OR_EQUAL_TO filter over GREATER_THAN_OR_EQUAL_TO", () => {
            expect(
                readRouteLevelFilter({
                    "filters[level][LESS_THAN_OR_EQUAL_TO]": "INFO",
                    "filters[level][GREATER_THAN_OR_EQUAL_TO]": "ERROR",
                }),
            ).toEqual({value: "INFO", direction: "max"})
        })

        test("reads the NOT_IN filter as a not_in direction", () => {
            expect(
                readRouteLevelFilter({"filters[level][NOT_IN]": "TRACE,DEBUG"}),
            ).toEqual({value: "TRACE,DEBUG", direction: "not_in"})
        })

        test("joins repeated NOT_IN route values in their original order", () => {
            expect(
                readRouteLevelFilter({"filters[level][NOT_IN]": ["TRACE", "DEBUG"]}),
            ).toEqual({value: "TRACE,DEBUG", direction: "not_in"})
        })

        test("reads the IN filter as an in direction", () => {
            expect(
                readRouteLevelFilter({"filters[level][IN]": "WARN,ERROR"}),
            ).toEqual({value: "WARN,ERROR", direction: "in"})
        })

        test("joins repeated IN route values and ignores empty entries", () => {
            const level = readRouteLevelFilter({
                "filters[level][IN]": ["WARN", "", null, "ERROR"],
            })

            expect(level).toEqual({value: "WARN,ERROR", direction: "in"})
            expect(levelToRequestParams(level)).toEqual({
                "filters[level][IN]": "WARN,ERROR",
            })
        })

        test("keeps the first value for repeated scalar threshold filters", () => {
            expect(
                readRouteLevelFilter({"filters[level][GREATER_THAN_OR_EQUAL_TO]": ["WARN", "ERROR"]}),
            ).toEqual({value: "WARN", direction: "min"})
        })

        test("prefers GREATER_THAN_OR_EQUAL_TO/LESS_THAN_OR_EQUAL_TO over IN/NOT_IN", () => {
            expect(
                readRouteLevelFilter({
                    "filters[level][GREATER_THAN_OR_EQUAL_TO]": "INFO",
                    "filters[level][IN]": "WARN,ERROR",
                }),
            ).toEqual({value: "INFO", direction: "min"})
        })

        test("reads the legacy EQUALS filter as a min direction", () => {
            expect(
                readRouteLevelFilter({"filters[level][EQUALS]": "WARN"}),
            ).toEqual({value: "WARN", direction: "min"})
        })

        test("falls back to the legacy level key as a min direction", () => {
            expect(readRouteLevelFilter({level: "ERROR"})).toEqual({value: "ERROR", direction: "min"})
        })

        test("returns undefined when absent or empty", () => {
            expect(readRouteLevelFilter({})).toBeUndefined()
            expect(readRouteLevelFilter({"filters[level][GREATER_THAN_OR_EQUAL_TO]": ""})).toBeUndefined()
        })
    })

    describe("hasUnsupportedRouteLevelComparator", () => {
        test("flags the legacy level key", () => {
            expect(hasUnsupportedRouteLevelComparator({level: "INFO"})).toBe(true)
        })

        test("flags an unsupported level comparator", () => {
            expect(hasUnsupportedRouteLevelComparator({"filters[level][CONTAINS]": "INFO"})).toBe(true)
        })

        test("accepts the GREATER_THAN_OR_EQUAL_TO comparator", () => {
            expect(
                hasUnsupportedRouteLevelComparator({"filters[level][GREATER_THAN_OR_EQUAL_TO]": "INFO"}),
            ).toBe(false)
        })

        test("accepts the LESS_THAN_OR_EQUAL_TO comparator", () => {
            expect(
                hasUnsupportedRouteLevelComparator({"filters[level][LESS_THAN_OR_EQUAL_TO]": "INFO"}),
            ).toBe(false)
        })

        test("accepts the IN comparator", () => {
            expect(hasUnsupportedRouteLevelComparator({"filters[level][IN]": "WARN,ERROR"})).toBe(false)
        })

        test("accepts the NOT_IN comparator", () => {
            expect(hasUnsupportedRouteLevelComparator({"filters[level][NOT_IN]": "WARN,ERROR"})).toBe(false)
        })

        test("accepts the legacy EQUALS comparator", () => {
            expect(
                hasUnsupportedRouteLevelComparator({"filters[level][EQUALS]": "INFO"}),
            ).toBe(false)
        })

        test("accepts a query with no level filter", () => {
            expect(
                hasUnsupportedRouteLevelComparator({"filters[namespace][EQUALS]": "demo"}),
            ).toBe(false)
        })
    })

    describe("readAppliedLevelFilter", () => {
        test("reads a scalar level value as a min direction by default", () => {
            expect(
                readAppliedLevelFilter(applied([{key: "level", value: "WARN"}])),
            ).toEqual({value: "WARN", direction: "min"})
        })

        test("reads a LESS_THAN_OR_EQUAL_TO comparator as a max direction", () => {
            expect(
                readAppliedLevelFilter(
                    applied([{key: "level", value: "INFO", comparator: Comparators.LESS_THAN_OR_EQUAL_TO}]),
                ),
            ).toEqual({value: "INFO", direction: "max"})
        })

        test("reads the first value of an array", () => {
            expect(
                readAppliedLevelFilter(applied([{key: "level", value: ["ERROR", "WARN"]}])),
            ).toEqual({value: "ERROR", direction: "min"})
        })

        test("reads an IN comparator as an in direction, joining the array", () => {
            expect(
                readAppliedLevelFilter(
                    applied([{key: "level", value: ["WARN", "ERROR"], comparator: Comparators.IN}]),
                ),
            ).toEqual({value: "WARN,ERROR", direction: "in"})
        })

        test("reads a NOT_IN comparator as a not_in direction, joining the array", () => {
            expect(
                readAppliedLevelFilter(
                    applied([{key: "level", value: ["TRACE", "DEBUG"], comparator: Comparators.NOT_IN}]),
                ),
            ).toEqual({value: "TRACE,DEBUG", direction: "not_in"})
        })

        test("returns undefined when no level filter is present", () => {
            expect(
                readAppliedLevelFilter(applied([{key: "namespace", value: "demo"}])),
            ).toBeUndefined()
        })

        test("returns undefined for an empty value", () => {
            expect(readAppliedLevelFilter(applied([{key: "level", value: ""}]))).toBeUndefined()
        })
    })

    describe("normalizeRouteLevelFilter", () => {
        test("sets a GREATER_THAN_OR_EQUAL_TO filter for a plain string level (min default)", () => {
            expect(normalizeRouteLevelFilter({}, "WARN")).toEqual({
                "filters[level][GREATER_THAN_OR_EQUAL_TO]": "WARN",
            })
        })

        test("sets a LESS_THAN_OR_EQUAL_TO filter for a max-direction level", () => {
            expect(normalizeRouteLevelFilter({}, {value: "INFO", direction: "max"})).toEqual({
                "filters[level][LESS_THAN_OR_EQUAL_TO]": "INFO",
            })
        })

        test("sets an IN filter for an in-direction level", () => {
            expect(normalizeRouteLevelFilter({}, {value: "WARN,ERROR", direction: "in"})).toEqual({
                "filters[level][IN]": "WARN,ERROR",
            })
        })

        test("sets a NOT_IN filter for a not_in-direction level", () => {
            expect(normalizeRouteLevelFilter({}, {value: "TRACE,DEBUG", direction: "not_in"})).toEqual({
                "filters[level][NOT_IN]": "TRACE,DEBUG",
            })
        })

        test("replaces any existing level filters with the resolved one", () => {
            expect(
                normalizeRouteLevelFilter(
                    {
                        "filters[level][IN]": "INFO",
                        "filters[level][EQUALS]": "DEBUG",
                        "filters[level][LESS_THAN_OR_EQUAL_TO]": "TRACE",
                    },
                    "ERROR",
                ),
            ).toEqual({"filters[level][GREATER_THAN_OR_EQUAL_TO]": "ERROR"})
        })

        test("removes the legacy level key", () => {
            expect(normalizeRouteLevelFilter({level: "INFO"}, "WARN")).toEqual({
                "filters[level][GREATER_THAN_OR_EQUAL_TO]": "WARN",
            })
        })

        test("drops the level filter entirely when level is undefined", () => {
            expect(
                normalizeRouteLevelFilter({"filters[level][GREATER_THAN_OR_EQUAL_TO]": "INFO"}, undefined),
            ).toEqual({})
        })

        test("preserves unrelated filters", () => {
            expect(
                normalizeRouteLevelFilter(
                    {
                        "filters[namespace][EQUALS]": "demo",
                        "filters[level][GREATER_THAN_OR_EQUAL_TO]": "INFO",
                    },
                    "ERROR",
                ),
            ).toEqual({
                "filters[namespace][EQUALS]": "demo",
                "filters[level][GREATER_THAN_OR_EQUAL_TO]": "ERROR",
            })
        })
    })

    describe("levelToRequestParams", () => {
        test("maps a min direction to GREATER_THAN_OR_EQUAL_TO", () => {
            expect(levelToRequestParams({value: "WARN", direction: "min"})).toEqual({
                "filters[level][GREATER_THAN_OR_EQUAL_TO]": "WARN",
            })
        })

        test("maps a max direction to LESS_THAN_OR_EQUAL_TO", () => {
            expect(levelToRequestParams({value: "INFO", direction: "max"})).toEqual({
                "filters[level][LESS_THAN_OR_EQUAL_TO]": "INFO",
            })
        })

        test("maps an in direction to IN", () => {
            expect(levelToRequestParams({value: "WARN,ERROR", direction: "in"})).toEqual({
                "filters[level][IN]": "WARN,ERROR",
            })
        })

        test("maps a not_in direction to NOT_IN", () => {
            expect(levelToRequestParams({value: "TRACE,DEBUG", direction: "not_in"})).toEqual({
                "filters[level][NOT_IN]": "TRACE,DEBUG",
            })
        })

        test("returns an empty object when level is undefined", () => {
            expect(levelToRequestParams(undefined)).toEqual({})
        })
    })
})
