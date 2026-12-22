import {dateUtils, dayjs} from "@kestra-io/design-system"

export function isPastScheduleDate(value: string | undefined | null, now: Date = new Date()): boolean {
    if (!value) {
        return false
    }

    const parsed = dayjs(value)

    return parsed.isValid() && parsed.valueOf() < now.getTime()
}

function toPickerDate(instant: Date | null | undefined, timezone: string): Date | undefined {
    return instant ? dateUtils.instantToPickerDate(instant, timezone) : undefined
}

export function isScheduleDayDisabled(day: Date, now: Date = new Date(), timezone: string = dateUtils.currentTimezone()): boolean {
    const today = toPickerDate(now, timezone) ?? now
    return dayjs(day).startOf("day").isBefore(dayjs(today).startOf("day"))
}

export function isBackfillDateDisabled(
    date: Date,
    range: {start?: Date | null, end?: Date | null},
    now: Date = new Date(),
    timezone: string = dateUtils.currentTimezone(),
): boolean {
    const today = toPickerDate(now, timezone) ?? now
    const start = toPickerDate(range.start, timezone)
    const end = toPickerDate(range.end, timezone)
    return today < date || (end !== undefined && date > end) || (start !== undefined && start > date)
}

export function buildScheduleDateParam(value: string | undefined | null, timezone: string): string | undefined {
    if (!value) {
        return undefined
    }

    return dateUtils.toIsoKeepOffset(dayjs(value).tz(timezone))
}
