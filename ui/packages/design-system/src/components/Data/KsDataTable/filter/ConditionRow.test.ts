import {describe, test, expect, vi} from "vitest"
import {nextTick, type ComponentPublicInstance} from "vue"
import {flushPromises} from "@vue/test-utils"
import ConditionRow from "./ConditionRow.vue"
import FilterMultiSelect from "./layout/FilterMultiSelect.vue"
import FilterNumber from "./layout/FilterNumber.vue"
import {Comparators, type AppliedFilter, type FilterKeyConfig} from "./utils/filterTypes"
import {i18nMount} from "../../../../../tests/units/i18nMount"

const popoverStub = {template: "<div><slot name=\"reference\" /><slot /></div>"}
const globalConfig = {stubs: {KsPopover: popoverStub}}

const multiKey: FilterKeyConfig = {
    key: "state",
    label: "State",
    valueType: "multi-select",
    comparators: [Comparators.IN],
    valueProvider: async () => [
        {label: "RUNNING", value: "RUNNING"},
        {label: "FAILED", value: "FAILED"},
    ],
}

const baseFilter: AppliedFilter = {
    id: "f1",
    key: "state",
    keyLabel: "State",
    comparator: Comparators.IN,
    comparatorLabel: "In",
    value: [],
    valueLabel: "",
}

const mountRow = (filter: AppliedFilter) =>
    i18nMount(ConditionRow, {props: {filter, allKeys: [multiKey]}, global: globalConfig})

const rangeAndSetKey: FilterKeyConfig = {
    key: "level",
    label: "Level",
    valueType: "multi-select",
    comparators: [
        Comparators.GREATER_THAN_OR_EQUAL_TO,
        Comparators.LESS_THAN_OR_EQUAL_TO,
        Comparators.IN,
        Comparators.NOT_IN,
    ],
    valueProvider: async () => [
        {label: "WARN", value: "WARN"},
        {label: "ERROR", value: "ERROR"},
    ],
}

const mountLevelRow = (filter: AppliedFilter) =>
    i18nMount(ConditionRow, {props: {filter, allKeys: [rangeAndSetKey]}, global: globalConfig})

const labelsKey: FilterKeyConfig = {
    key: "labels",
    label: "Labels",
    valueType: "key-value",
    comparators: [Comparators.EQUALS, Comparators.NOT_EQUALS, Comparators.IN, Comparators.NOT_IN],
}

describe("ConditionRow range comparators on a multi-select field", () => {
    test("renders a plain select (not the multi-select popover) for GREATER_THAN_OR_EQUAL_TO", () => {
        const wrapper = mountLevelRow({
            id: "f1",
            key: "level",
            keyLabel: "Level",
            comparator: Comparators.GREATER_THAN_OR_EQUAL_TO,
            comparatorLabel: "At or Above",
            value: "WARN",
            valueLabel: "WARN",
        })

        expect(wrapper.findComponent(FilterMultiSelect).exists()).toBe(false)
        expect(wrapper.find(".cond-value-select").exists()).toBe(true)
    })

    test("renders the multi-select popover for IN", () => {
        const wrapper = mountLevelRow({
            id: "f1",
            key: "level",
            keyLabel: "Level",
            comparator: Comparators.IN,
            comparatorLabel: "In",
            value: ["WARN", "ERROR"],
            valueLabel: "WARN, ERROR",
        })

        expect(wrapper.findComponent(FilterMultiSelect).exists()).toBe(true)
        expect(wrapper.find(".cond-value-select").exists()).toBe(false)
    })

    test("resets a stale multi-value when switching from IN to GREATER_THAN_OR_EQUAL_TO", async () => {
        const wrapper = mountLevelRow({
            id: "f1",
            key: "level",
            keyLabel: "Level",
            comparator: Comparators.IN,
            comparatorLabel: "In",
            value: ["WARN", "ERROR"],
            valueLabel: "WARN, ERROR",
        })

        const opSelect = wrapper.findComponent(".cond-op")
        opSelect.vm.$emit("update:modelValue", Comparators.GREATER_THAN_OR_EQUAL_TO)
        await nextTick()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]> | undefined
        expect(updates).toBeTruthy()
        expect(updates!.at(-1)![0]).toMatchObject({
            comparator: Comparators.GREATER_THAN_OR_EQUAL_TO,
            value: "",
            valueLabel: "",
        })
    })

    test("resets a stale scalar value when switching from GREATER_THAN_OR_EQUAL_TO to IN", async () => {
        const wrapper = mountLevelRow({
            id: "f1",
            key: "level",
            keyLabel: "Level",
            comparator: Comparators.GREATER_THAN_OR_EQUAL_TO,
            comparatorLabel: "At or Above",
            value: "WARN",
            valueLabel: "WARN",
        })

        const opSelect = wrapper.findComponent(".cond-op")
        opSelect.vm.$emit("update:modelValue", Comparators.IN)
        await nextTick()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]> | undefined
        expect(updates).toBeTruthy()
        expect(updates!.at(-1)![0]).toMatchObject({
            comparator: Comparators.IN,
            value: [],
            valueLabel: "",
        })
    })

    test("keeps the value when switching between the two range comparators", async () => {
        const wrapper = mountLevelRow({
            id: "f1",
            key: "level",
            keyLabel: "Level",
            comparator: Comparators.GREATER_THAN_OR_EQUAL_TO,
            comparatorLabel: "At or Above",
            value: "WARN",
            valueLabel: "WARN",
        })

        const opSelect = wrapper.findComponent(".cond-op")
        opSelect.vm.$emit("update:modelValue", Comparators.LESS_THAN_OR_EQUAL_TO)
        await nextTick()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]> | undefined
        expect(updates).toBeTruthy()
        expect(updates!.at(-1)![0]).toMatchObject({
            comparator: Comparators.LESS_THAN_OR_EQUAL_TO,
            value: "WARN",
        })
    })
})

describe("ConditionRow multi-select commit on close", () => {
    test("commits a staged multi-select selection when unmounted (e.g. modal dismissed by overlay click)", async () => {
        const wrapper = mountRow(baseFilter)

        const multi = wrapper.findComponent(FilterMultiSelect)
        expect(multi.exists()).toBe(true)
        multi.vm.$emit("update:modelValue", ["RUNNING"])
        await nextTick()

        wrapper.unmount()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]> | undefined
        expect(updates).toBeTruthy()
        expect(updates!.at(-1)![0].value).toEqual(["RUNNING"])
    })

    test("does not emit on unmount when the multi-select draft is unchanged", async () => {
        const wrapper = mountRow({...baseFilter, value: ["RUNNING"], valueLabel: "RUNNING"})
        await nextTick()

        wrapper.unmount()

        expect(wrapper.emitted("update")).toBeFalsy()
    })
})

describe("ConditionRow key-value comparator changes", () => {
    test("normalizes repeated keys without mounting the lazy value popover", async () => {
        const wrapper = i18nMount(ConditionRow, {
            props: {
                filter: {
                    id: "f1",
                    key: "labels",
                    keyLabel: "Labels",
                    comparator: Comparators.IN,
                    comparatorLabel: "In",
                    value: [
                        "invalid",
                        ":missing-key",
                        "empty-value:",
                        "environment:production",
                        "environment:staging",
                        "team:core",
                        "team:platform",
                    ],
                    valueLabel: "environment:production",
                },
                allKeys: [labelsKey],
            },
            global: {
                ...globalConfig,
                stubs: {KsPopover: {template: "<div><slot name=\"reference\" /></div>"}},
            },
        })

        const opSelect = wrapper.findComponent<ComponentPublicInstance>(".cond-op")
        opSelect.vm.$emit("update:modelValue", Comparators.EQUALS)
        await nextTick()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]> | undefined
        expect(updates!.at(-1)![0]).toMatchObject({
            comparator: Comparators.EQUALS,
            value: ["environment:staging", "team:platform"],
            valueLabel: "environment:staging",
        })
    })
})

describe("ConditionRow number field", () => {
    const attemptsKey: FilterKeyConfig = {
        key: "attempts",
        label: "Attempts",
        valueType: "number",
        comparators: [Comparators.GREATER_THAN, Comparators.BETWEEN],
    }

    test("shouldSwapTheSingleValueForAnEmptyRangeWhenSwitchingToBetween", async () => {
        const wrapper = i18nMount(ConditionRow, {
            props: {
                filter: {id: "f1", key: "attempts", keyLabel: "Attempts", comparator: Comparators.GREATER_THAN, comparatorLabel: "Greater Than", value: "3", valueLabel: "3"},
                allKeys: [attemptsKey],
            },
            global: globalConfig,
        })
        expect(wrapper.findComponent(FilterNumber).props("range")).toBe(false)

        wrapper.findComponent(".cond-op").vm.$emit("update:modelValue", Comparators.BETWEEN)
        await nextTick()

        const updates = wrapper.emitted("update") as Array<[AppliedFilter]>
        expect(updates.at(-1)![0]).toMatchObject({comparator: Comparators.BETWEEN, value: [], valueLabel: ""})
    })

    test("shouldOfferAHiddenKeyOnlyToTheConditionAlreadyUsingIt", () => {
        const hiddenKey: FilterKeyConfig = {key: "scope", label: "Scope", valueType: "multi-select", comparators: [Comparators.IN], hidden: true}
        const keyOptions = (filter: AppliedFilter) => i18nMount(ConditionRow, {
            props: {filter, allKeys: [multiKey, hiddenKey]},
            global: globalConfig,
        }).findComponent({name: "KsSelect"}).findAllComponents({name: "KsOption"}).map(option => option.props("value"))

        expect(keyOptions(baseFilter)).toEqual(["state"])
        expect(keyOptions({...baseFilter, key: "scope", keyLabel: "Scope"})).toEqual(["state", "scope"])
    })
})

describe("ConditionRow value labels", () => {
    const originKey: FilterKeyConfig = {
        key: "origin",
        label: "Origin",
        valueType: "multi-select",
        comparators: [Comparators.IN, Comparators.NOT_IN],
        valueProvider: async () => [
            {label: "Manual", value: "ui"},
            {label: "Triggered", value: "trigger"},
        ],
        staticOptions: true,
    }

    test("shouldShowTheOptionLabelsOfAStaticListBeforeItsPopoverOpens", async () => {
        const wrapper = i18nMount(ConditionRow, {
            props: {
                filter: {id: "f1", key: "origin", keyLabel: "Origin", comparator: Comparators.IN, comparatorLabel: "In", value: ["ui", "trigger"], valueLabel: "ui, trigger"},
                allKeys: [originKey],
            },
            global: globalConfig,
        })
        await flushPromises()

        expect(wrapper.find(".cond-value-trigger").text()).toContain("Manual, Triggered")
    })

    test("shouldNotLoadAMultiSelectListUpFrontWithoutStaticOptions", async () => {
        let calls = 0
        const remoteKey: FilterKeyConfig = {...originKey, staticOptions: undefined, valueProvider: async () => { calls++; return [] }}
        i18nMount(ConditionRow, {
            props: {
                filter: {id: "f1", key: "origin", keyLabel: "Origin", comparator: Comparators.IN, comparatorLabel: "In", value: ["ui"], valueLabel: "ui"},
                allKeys: [remoteKey],
            },
            global: globalConfig,
        })
        await flushPromises()

        expect(calls).toBe(0)
    })
})

describe("ConditionRow select with typed values", () => {
    const valueProvider = vi.fn(async (options?: {search?: string}) =>
        ["aws.ec2.Instance", "gcp.compute.Instance"].filter(value => value.includes(options?.search ?? "")).map(value => ({label: value, value})))

    const mountTypeRow = () => i18nMount(ConditionRow, {
        props: {
            filter: {id: "f1", key: "type", keyLabel: "Type", comparator: Comparators.EQUALS, comparatorLabel: "Equals", value: "", valueLabel: ""},
            allKeys: [{key: "type", label: "Type", valueType: "select", allowCustomValue: true, comparators: [Comparators.EQUALS], valueProvider}],
        },
        global: globalConfig,
    })

    test("searches the options and uses a typed value that is not one of them", async () => {
        const wrapper = mountTypeRow()
        await flushPromises()
        const select = wrapper.findComponent<ComponentPublicInstance>(".cond-value-select")

        await (select.props("remoteMethod") as (search: string) => Promise<void>)("gcp")
        await nextTick()
        expect(select.findAllComponents({name: "KsOption"}).map(option => option.props("value"))).toEqual(["gcp.compute.Instance"])

        select.vm.$emit("update:modelValue", "AWS::EC2::VPC")
        expect((wrapper.emitted("update") as Array<[AppliedFilter]>).at(-1)![0]).toMatchObject({value: "AWS::EC2::VPC", valueLabel: "AWS::EC2::VPC"})
    })

    test("keeps the results of the latest search when an earlier one resolves after it", async () => {
        const wrapper = mountTypeRow()
        await flushPromises()
        const select = wrapper.findComponent<ComponentPublicInstance>(".cond-value-select")
        const search = select.props("remoteMethod") as (search: string) => Promise<void>

        let resolveFirst: (values: {label: string, value: string}[]) => void = () => {}
        valueProvider.mockImplementationOnce(() => new Promise(resolve => { resolveFirst = resolve }))
        const first = search("aws")
        await search("gcp")
        resolveFirst([{label: "aws.ec2.Instance", value: "aws.ec2.Instance"}])
        await first
        await nextTick()

        expect(select.findAllComponents({name: "KsOption"}).map(option => option.props("value"))).toEqual(["gcp.compute.Instance"])
    })
})
