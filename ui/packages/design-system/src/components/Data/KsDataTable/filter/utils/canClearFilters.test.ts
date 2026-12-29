import {describe, expect, test} from "vitest"
import {canClearFilters} from "./canClearFilters"
import {Comparators, type AppliedFilter, type FilterConfiguration, type FilterGroup} from "./filterTypes"

const executionConfig: FilterConfiguration = {
    title: "Execution filters",
    keys: [
        {
            key: "state",
            label: "State",
            comparators: [Comparators.IN, Comparators.NOT_IN],
            valueType: "multi-select",
            visibleByDefault: true,
        },
        {
            key: "timeRange",
            label: "Interval",
            comparators: [Comparators.EQUALS],
            valueType: "select",
            groupable: false,
            removable: false,
            clearedValue: "PT720H",
            dateFilterOptions: [
                {value: "START_DATE", label: "Start date"},
                {value: "END_DATE", label: "End date"},
            ],
        },
        {
            key: "namespace",
            label: "Namespace",
            comparators: [Comparators.IN],
            valueType: "multi-select",
        },
    ],
}

const makeFilter = (overrides: Partial<AppliedFilter>): AppliedFilter => ({
    id: "f1",
    key: "namespace",
    keyLabel: "Namespace",
    comparator: Comparators.IN,
    comparatorLabel: "in",
    value: ["io.kestra"],
    valueLabel: "io.kestra",
    ...overrides,
})

const singleLeaf = (filters: AppliedFilter[]): FilterGroup[] => [
    {id: "g1", kind: "leaf", filters},
]

describe("canClearFilters", () => {
    test("returns false when there are no filters and no search query", () => {
        expect(canClearFilters({
            appliedFilters: [],
            groups: singleLeaf([]),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(false)
    })

    test("returns false on Executions default state (empty visibleByDefault state + clearedValue timeRange)", () => {
        const filters = [
            makeFilter({id: "s1", key: "state", value: [], valueLabel: ""}),
            makeFilter({id: "t1", key: "timeRange", comparator: Comparators.EQUALS, value: "PT720H", valueLabel: "Last 30 days"}),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(false)
    })

    test("returns false when timeRange uses an alias of clearedValue and the default dateFilter", () => {
        const filters = [
            makeFilter({
                id: "t1",
                key: "timeRange",
                comparator: Comparators.EQUALS,
                value: "P30D",
                valueLabel: "Last 30 days",
                meta: {dateFilter: "START_DATE"},
            }),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(false)
    })

    test("returns true when timeRange differs from clearedValue", () => {
        const filters = [
            makeFilter({id: "t1", key: "timeRange", comparator: Comparators.EQUALS, value: "PT24H", valueLabel: "Last 24 hours"}),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(true)
    })

    test("returns true when timeRange uses a non-default dateFilter", () => {
        const filters = [
            makeFilter({
                id: "t1",
                key: "timeRange",
                comparator: Comparators.EQUALS,
                value: "PT720H",
                valueLabel: "Last 30 days",
                meta: {dateFilter: "END_DATE"},
            }),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(true)
    })

    test("returns true when a visibleByDefault filter has a value", () => {
        const filters = [
            makeFilter({id: "s1", key: "state", value: ["FAILED"], valueLabel: "FAILED"}),
            makeFilter({id: "t1", key: "timeRange", comparator: Comparators.EQUALS, value: "PT720H", valueLabel: "Last 30 days"}),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(true)
    })

    test("returns true when a non-default filter is applied", () => {
        const filters = [
            makeFilter({id: "n1", key: "namespace", value: ["company.team"]}),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(true)
    })

    test("returns true when a search query is present", () => {
        const filters = [
            makeFilter({id: "t1", key: "timeRange", comparator: Comparators.EQUALS, value: "PT720H", valueLabel: "Last 30 days"}),
        ]

        expect(canClearFilters({
            appliedFilters: filters,
            groups: singleLeaf(filters),
            configuration: executionConfig,
            searchQuery: "my-flow",
        })).toBe(true)
    })

    test("returns true when multiple filter groups exist", () => {
        expect(canClearFilters({
            appliedFilters: [],
            groups: [
                {id: "g1", kind: "leaf", filters: []},
                {id: "g2", kind: "leaf", filters: []},
            ],
            configuration: executionConfig,
            searchQuery: "",
        })).toBe(true)
    })
})
