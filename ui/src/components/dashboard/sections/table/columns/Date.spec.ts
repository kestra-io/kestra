import {describe, expect, it, vi, beforeEach, afterEach} from "vitest"
import {mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {defineComponent} from "vue"
import moment from "moment-timezone"
import {storageKeys} from "../../../../../utils/constants"
import DateColumn from "./Date.vue"

vi.mock("@kestra-io/design-system", () => ({
    KsTooltip: defineComponent({
        name: "KsTooltip",
        props: {content: {type: String, default: undefined}},
        template: "<span data-test=\"tooltip\" :data-content=\"content\"><slot /></span>",
    }),
}))

const FIELD = "2026-07-24T13:16:00.000Z"
const TIMEZONE = "America/Los_Angeles"

const inTimezone = (format: string) => moment(FIELD).tz(TIMEZONE).format(format)

const mountColumn = (props: {field?: string; relative?: boolean}) => mount(DateColumn, {
    props,
    global: {
        plugins: [createI18n({legacy: false, locale: "en", messages: {en: {dashboards: {overdue: "Overdue — {date}"}}}})],
    },
})

describe("dashboard table Date column", () => {
    beforeEach(() => localStorage.clear())
    afterEach(() => localStorage.clear())

    it("should render the absolute date with a tooltip carrying the full value", () => {
        const wrapper = mountColumn({field: FIELD})

        const expected = moment(FIELD).tz(moment.tz.guess()).format("llll")
        const tooltip = wrapper.find("[data-test=tooltip]")
        expect(tooltip.exists()).toBe(true)
        expect(tooltip.attributes("data-content")).toBe(expected)
        expect(wrapper.find("span.date").text()).toBe(expected)
    })

    it("should render the relative date with the absolute value in the tooltip", () => {
        const upcoming = moment().add(1, "hour").toISOString()
        const wrapper = mountColumn({field: upcoming, relative: true})

        const tooltip = wrapper.find("[data-test=tooltip]")
        expect(tooltip.exists()).toBe(true)
        expect(tooltip.attributes("data-content")).toBe(moment(upcoming).tz(moment.tz.guess()).format("llll"))
        expect(wrapper.find("span.date").text())
            .toBe(moment(upcoming).tz(moment.tz.guess()).calendar(null, {sameElse: "L [at] LT"}))
        expect(wrapper.find("span.date").classes()).not.toContain("overdue")
    })

    it("should flag a relative date already past as overdue", () => {
        const past = moment().subtract(1, "hour").toISOString()
        const wrapper = mountColumn({field: past, relative: true})

        expect(wrapper.find("span.date").classes()).toContain("overdue")
        expect(wrapper.find("span.date").text()).toMatch(/^Overdue — /)
        expect(wrapper.find("[data-test=tooltip]").attributes("data-content"))
            .toBe(`Overdue — ${moment(past).tz(moment.tz.guess()).format("llll")}`)
    })

    it("should not flag an absolute date as overdue", () => {
        const wrapper = mountColumn({field: FIELD})

        expect(wrapper.find("span.date").classes()).not.toContain("overdue")
        expect(wrapper.find("[data-test=tooltip]").attributes("data-content")).not.toContain("Overdue")
    })

    it("should render nothing when there is no field", () => {
        const wrapper = mountColumn({})

        expect(wrapper.find("[data-test=tooltip]").exists()).toBe(false)
        expect(wrapper.text()).toBe("")
    })

    it("should format the absolute date in the timezone from settings", () => {
        localStorage.setItem(storageKeys.TIMEZONE_STORAGE_KEY, TIMEZONE)

        const wrapper = mountColumn({field: FIELD})

        expect(wrapper.find("span.date").text()).toBe(inTimezone("llll"))
        expect(wrapper.find("[data-test=tooltip]").attributes("data-content")).toBe(inTimezone("llll"))
    })

    it("should format the relative date in the timezone from settings", () => {
        localStorage.setItem(storageKeys.TIMEZONE_STORAGE_KEY, TIMEZONE)

        const wrapper = mountColumn({field: FIELD, relative: true})

        expect(wrapper.find("span.date").text())
            .toContain(moment(FIELD).tz(TIMEZONE).calendar(null, {sameElse: "L [at] LT"}))
    })

    it("should honour the date format from settings alongside the timezone", () => {
        localStorage.setItem(storageKeys.TIMEZONE_STORAGE_KEY, TIMEZONE)
        localStorage.setItem(storageKeys.DATE_FORMAT_STORAGE_KEY, "YYYY-MM-DD HH:mm")

        const wrapper = mountColumn({field: FIELD})

        // 13:16 UTC is 06:16 in Los Angeles, so a wrong timezone shows a different hour.
        expect(wrapper.find("span.date").text()).toBe("2026-07-24 06:16")
    })
})
