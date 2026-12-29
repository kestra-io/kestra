import {afterEach, beforeEach, describe, expect, it} from "vitest"
import {
    buildScheduleDateParam,
    isBackfillDateDisabled,
    isPastScheduleDate,
    isScheduleDayDisabled,
} from "./scheduleDate"

const NOW = new Date("2026-09-03T12:00:00.000Z")

describe("scheduleDate", () => {
    it("shouldRejectAPastDateTime", () => {
        expect(isPastScheduleDate("2026-09-03T11:59:00.000Z", NOW)).toBe(true)
        expect(isPastScheduleDate("2026-09-01T10:00:00.000Z", NOW)).toBe(true)
    })

    it("shouldAcceptAFutureDateTime", () => {
        expect(isPastScheduleDate("2026-09-03T12:01:00.000Z", NOW)).toBe(false)
        expect(isPastScheduleDate("2026-12-01T00:00:00.000Z", NOW)).toBe(false)
    })

    it("shouldAcceptTheAbsenceOfASchedule", () => {
        expect(isPastScheduleDate(undefined, NOW)).toBe(false)
        expect(isPastScheduleDate("", NOW)).toBe(false)
    })

    it("shouldNotRejectAnUnparsableValue", () => {
        expect(isPastScheduleDate("not a date", NOW)).toBe(false)
    })

    it("shouldKeepTodaySelectableWhileDisablingEarlierDays", () => {
        const localNow = new Date(2026, 8, 3, 12, 0, 0)
        expect(isScheduleDayDisabled(new Date(2026, 8, 3, 0, 0, 0), localNow)).toBe(false)
        expect(isScheduleDayDisabled(new Date(2026, 8, 3, 23, 30, 0), localNow)).toBe(false)
        expect(isScheduleDayDisabled(new Date(2026, 8, 2, 23, 30, 0), localNow)).toBe(true)
        expect(isScheduleDayDisabled(new Date(2026, 8, 4, 0, 0, 0), localNow)).toBe(false)
    })

    it("shouldOmitTheParamWhenNoDateIsSet", () => {
        expect(buildScheduleDateParam(undefined, "UTC")).toBeUndefined()
        expect(buildScheduleDateParam("", "UTC")).toBeUndefined()
    })

    it("shouldBuildATimezoneAwareIsoStringWhenSet", () => {
        expect(buildScheduleDateParam("2026-09-03T12:00:00.000Z", "Europe/Paris"))
            .toBe("2026-09-03T14:00:00.000+02:00")
        expect(buildScheduleDateParam("2026-09-03T12:00:00.000Z", "UTC"))
            .toBe("2026-09-03T12:00:00.000+00:00")
    })
})

// https://github.com/kestra-io/kestra/issues/23085
describe("picker days follow the Time Zone preference", () => {
    const originalTz = process.env.TZ
    // 21:00 on the 24th in Europe/Paris, already 01:30 on the 25th in Asia/Kolkata.
    const PARIS_EVENING = new Date("2026-11-24T20:00:00.000Z")

    beforeEach(() => {
        process.env.TZ = "Asia/Kolkata"
    })

    afterEach(() => {
        if (originalTz === undefined) delete process.env.TZ
        else process.env.TZ = originalTz
    })

    it("shouldKeepTodayOfThePreferenceSelectableForASchedule", () => {
        expect(isScheduleDayDisabled(new Date(2026, 10, 24), PARIS_EVENING, "Europe/Paris")).toBe(false)
        expect(isScheduleDayDisabled(new Date(2026, 10, 23), PARIS_EVENING, "Europe/Paris")).toBe(true)
    })

    it("shouldDisableBackfillDaysAfterTodayOfThePreference", () => {
        expect(isBackfillDateDisabled(new Date(2026, 10, 24), {}, PARIS_EVENING, "Europe/Paris")).toBe(false)
        expect(isBackfillDateDisabled(new Date(2026, 10, 25), {}, PARIS_EVENING, "Europe/Paris")).toBe(true)
    })

    it("shouldReadTheOtherBackfillBoundInThePreference", () => {
        const bound = new Date("2026-11-20T23:30:00.000Z")

        expect(isBackfillDateDisabled(new Date(2026, 10, 21, 0, 0), {end: bound}, PARIS_EVENING, "Europe/Paris")).toBe(false)
        expect(isBackfillDateDisabled(new Date(2026, 10, 21, 3, 0), {end: bound}, PARIS_EVENING, "Europe/Paris")).toBe(true)
        expect(isBackfillDateDisabled(new Date(2026, 10, 21, 1, 0), {start: bound}, PARIS_EVENING, "Europe/Paris")).toBe(false)
        expect(isBackfillDateDisabled(new Date(2026, 10, 21, 0, 0), {start: bound}, PARIS_EVENING, "Europe/Paris")).toBe(true)
    })
})
