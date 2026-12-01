import {afterEach, describe, test, expect} from "vitest"
import {flushPromises} from "@vue/test-utils"
import FilterChip from "./FilterChip.vue"
import {Comparators, type AppliedFilter, type FilterKeyConfig} from "../utils/filterTypes"
import {i18nMount} from "../../../../../../tests/units/i18nMount"
import {TIMEZONE_STORAGE_KEY} from "../../../../../utils/date"

const timeRangeChip = (value: AppliedFilter["value"]) => ({
    id: "f1",
    key: "timeRange",
    keyLabel: "Started",
    comparator: Comparators.EQUALS,
    comparatorLabel: "Equals",
    value,
    valueLabel: "",
} as AppliedFilter)

const mountChip = (value: AppliedFilter["value"]) =>
    i18nMount(FilterChip, {
        props: {filter: timeRangeChip(value)},
    })

describe("FilterChip relative date labels", () => {
    test.each([
        ["PT720H", "datepicker.last30days"],
        ["P30D", "datepicker.last30days"],
        ["PT168H", "datepicker.last7days"],
    ])("labels %s as %s rather than the raw duration", (value, label) => {
        const wrapper = mountChip(value)

        expect(wrapper.text()).toContain(label)
        expect(wrapper.text()).not.toContain(value)
    })

    test("falls back to the raw duration for a value with no matching option", () => {
        expect(mountChip("PT3H").text()).toContain("PT3H")
    })
})

describe("FilterChip absolute range timezone", () => {
    afterEach(() => {
        localStorage.removeItem(TIMEZONE_STORAGE_KEY)
    })

    test("renders an absolute Started range in the Settings timezone", () => {
        localStorage.setItem(TIMEZONE_STORAGE_KEY, "America/New_York")

        const wrapper = mountChip({
            startDate: new Date("2026-08-01T00:00:00.000Z"),
            endDate: new Date("2026-08-02T00:00:00.000Z"),
        })

        expect(wrapper.text()).toContain("Jul 31, 2026 8:00 PM")
        expect(wrapper.text()).toContain("Aug 1, 2026 8:00 PM")
    })
})

describe("FilterChip remove action", () => {
    const mountWithKey = (removable?: boolean) =>
        i18nMount(FilterChip, {
            props: {
                filter: timeRangeChip("P30D"),
                filterKey: {key: "timeRange", label: "Interval", valueType: "select", comparators: [Comparators.EQUALS], removable},
            },
        })

    test("offers no way to remove a non-removable chip", async () => {
        const wrapper = mountWithKey(false)

        await wrapper.trigger("auxclick", {button: 1})

        expect(wrapper.find("[data-test='filter-chip-remove']").exists()).toBe(false)
        expect(wrapper.emitted("remove")).toBeUndefined()
    })

    test("keeps the remove button on a regular chip", () => {
        expect(mountWithKey().find("[data-test='filter-chip-remove']").exists()).toBe(true)
    })
})

describe("FilterChip option labels", () => {
    const originKey = (valueProvider: NonNullable<FilterKeyConfig["valueProvider"]>, staticOptions = true): FilterKeyConfig => ({
        key: "origin",
        label: "Origin",
        valueType: "multi-select",
        comparators: [Comparators.IN, Comparators.NOT_IN],
        valueProvider,
        staticOptions,
    })
    const originChip = (value: string[]): AppliedFilter => ({
        id: "f1",
        key: "origin",
        keyLabel: "Origin",
        comparator: Comparators.IN,
        comparatorLabel: "In",
        value,
        valueLabel: value.join(", "),
    })
    const staticOptions = async () => [
        {label: "Manual", value: "ui"},
        {label: "Triggered", value: "trigger"},
    ]

    test("shouldShowTheOptionLabelOfAStaticListRatherThanTheRawValue", async () => {
        const wrapper = i18nMount(FilterChip, {props: {filter: originChip(["ui"]), filterKey: originKey(staticOptions)}})
        await flushPromises()

        expect(wrapper.find(".value").text()).toBe("Manual")
    })

    test("shouldNotCallTheValueProviderOfAKeyThatDoesNotDeclareStaticOptions", async () => {
        let calls = 0
        const remoteList = async () => {
            calls++
            return staticOptions()
        }
        const wrapper = i18nMount(FilterChip, {props: {filter: originChip(["ui"]), filterKey: originKey(remoteList, false)}})
        await flushPromises()

        expect(calls).toBe(0)
        expect(wrapper.find(".value").text()).toBe("ui")
    })

    test("shouldKeepTheRawValueWhenTheStaticListFailsToLoad", async () => {
        const failing = async (): Promise<never> => { throw new Error("unavailable") }
        const wrapper = i18nMount(FilterChip, {props: {filter: originChip(["ui"]), filterKey: originKey(failing)}})
        await flushPromises()

        expect(wrapper.find(".value").text()).toBe("ui")
    })

    test("shouldRelabelTheChipWhenItsKeyChanges", async () => {
        const wrapper = i18nMount(FilterChip, {props: {filter: originChip(["ui"]), filterKey: undefined}})
        await flushPromises()
        expect(wrapper.find(".value").text()).toBe("ui")

        await wrapper.setProps({filterKey: originKey(staticOptions)})
        await flushPromises()

        expect(wrapper.find(".value").text()).toBe("Manual")
    })

    test("shouldIgnoreTheOptionsOfAKeyReplacedBeforeTheyLoaded", async () => {
        let resolveSlowList: (options: Awaited<ReturnType<typeof staticOptions>>) => void = () => {}
        const slowList = () => new Promise<Awaited<ReturnType<typeof staticOptions>>>((resolve) => { resolveSlowList = resolve })
        const wrapper = i18nMount(FilterChip, {props: {filter: originChip(["ui"]), filterKey: originKey(slowList)}})

        await wrapper.setProps({filterKey: originKey(async () => [{label: "From the UI", value: "ui"}])})
        await flushPromises()
        resolveSlowList([{label: "Manual", value: "ui"}])
        await flushPromises()

        expect(wrapper.find(".value").text()).toBe("From the UI")
    })
})
