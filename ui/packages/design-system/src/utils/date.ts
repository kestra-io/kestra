import dayjs, {type Dayjs} from "../date/dayjs"

export const DATE_FORMAT_STORAGE_KEY = "dateFormat"
export const TIMEZONE_STORAGE_KEY = "timezone"

const ISO_8601 = /^\d{4}-\d{2}-\d{2}([T ]\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})?)?$/

// "en" ships inside dayjs; every other locale is a separate chunk fetched only when selected.
const LOCALE_LOADERS: Record<string, () => Promise<unknown>> = {
    de: () => import("dayjs/locale/de"),
    es: () => import("dayjs/locale/es"),
    fr: () => import("dayjs/locale/fr"),
    hi: () => import("dayjs/locale/hi"),
    it: () => import("dayjs/locale/it"),
    ja: () => import("dayjs/locale/ja"),
    ko: () => import("dayjs/locale/ko"),
    pl: () => import("dayjs/locale/pl"),
    pt: () => import("dayjs/locale/pt"),
    "pt-br": () => import("dayjs/locale/pt-br"),
    ru: () => import("dayjs/locale/ru"),
    sv: () => import("dayjs/locale/sv"),
    tr: () => import("dayjs/locale/tr"),
    "zh-cn": () => import("dayjs/locale/zh-cn"),
}

/** Loads and activates a language, normalising Kestra's codes ("pt_BR") to dayjs's ("pt-br"). */
export async function setLocale(lang: string): Promise<void> {
    const key = lang.toLowerCase().replace(/_/g, "-")
    const loader = LOCALE_LOADERS[key]
    if (!loader) {
        dayjs.locale("en")
        return
    }
    await loader()
    dayjs.locale(key)
}

export function currentLocale(): string {
    return dayjs.locale()
}

export function currentTimezone(): string {
    return localStorage.getItem(TIMEZONE_STORAGE_KEY) || dayjs.tz.guess()
}

/**
 * The date picker edits a browser-local `Date`, so the digits it shows are the browser's wall clock.
 * Turns the instant held by the form into the `Date` whose local fields read as that instant does
 * in `timezone` (the Time Zone preference), so the picker shows the same zone as the rest of the UI.
 */
export function instantToPickerDate(value: unknown, timezone: string = currentTimezone()): Date | undefined {
    if (value === null || value === undefined || value === "") {
        return undefined
    }
    const zoned = dayjs(value as dayjs.ConfigType).tz(timezone)
    if (!zoned.isValid()) {
        return undefined
    }
    return new Date(zoned.year(), zoned.month(), zoned.date(), zoned.hour(), zoned.minute(), zoned.second(), zoned.millisecond())
}

/**
 * Inverse of {@link instantToPickerDate}: reads the picker's local fields as a wall clock in
 * `timezone` and returns the matching instant.
 */
export function pickerDateToInstant(value: Date | null | undefined, timezone: string = currentTimezone()): Date | undefined {
    if (!(value instanceof Date) || Number.isNaN(value.getTime())) {
        return undefined
    }
    const pad = (n: number, width = 2) => String(n).padStart(width, "0")
    const wallClock = `${pad(value.getFullYear(), 4)}-${pad(value.getMonth() + 1)}-${pad(value.getDate())} `
        + `${pad(value.getHours())}:${pad(value.getMinutes())}:${pad(value.getSeconds())}.${pad(value.getMilliseconds(), 3)}`
    return dayjs.tz(wallClock, timezone).toDate()
}

export interface TimezoneOffset {
    zone: string
    /** Minutes east of UTC, as of now. */
    offset: number
    /** The same offset as "+09:00". */
    formattedOffset: string
}

// Typed here rather than through the ES2022.Intl lib so that consuming apps (EE included) are not
// forced to widen their own tsconfig `lib` just to compile the design system.
function supportedTimeZones(): string[] {
    const intl = Intl as {supportedValuesOf?: (key: "timeZone") => string[]}
    return [...(intl.supportedValuesOf?.("timeZone") ?? [])]
}

function describeZone(zone: string): TimezoneOffset {
    const inZone = dayjs().tz(zone)
    return {zone, offset: inZone.utcOffset(), formattedOffset: inZone.format("Z")}
}

/**
 * Every IANA zone with its current offset, sorted west to east, plus `alsoInclude` when the list
 * omits it. `Intl.supportedValuesOf` returns canonical zones only, so a stored link name such as
 * "US/Eastern" has no entry and a picker bound to this list would silently drop the user's setting.
 */
export function timezonesWithOffset(alsoInclude?: string): TimezoneOffset[] {
    const zones = supportedTimeZones()

    if (alsoInclude && !zones.includes(alsoInclude)) zones.push(alsoInclude)

    return zones.map(describeZone).sort((a, b) => a.offset - b.offset)
}

/**
 * Parses strictly-ISO-8601 text, so anything else (an epoch number, a bare year, a label) comes
 * back invalid instead of being coerced into a date.
 */
export function parseIso(value: unknown): Dayjs {
    return typeof value === "string" && ISO_8601.test(value) ? dayjs(value) : dayjs(NaN)
}

/** ISO 8601 keeping the instance's own UTC offset, where `toISOString()` would convert to UTC. */
export function toIsoKeepOffset(date: Dayjs): string {
    return date.format("YYYY-MM-DDTHH:mm:ss.SSSZ")
}

/**
 * Formats an instant in the timezone and date format from Settings.
 *
 * Callers must not pre-serialise a timestamp with `toISOString()` — that throws on a non-finite
 * value, whereas this degrades to "Invalid Date".
 *
 * @param format a dayjs format, or "iso" for `YYYY-MM-DD HH:mm:ss.SSS`; defaults to the stored one
 */
export const dateFilter = (dateString: string | number | Date, format?: string): string => {
    const f = format === "iso"
        ? "YYYY-MM-DD HH:mm:ss.SSS"
        : format ?? localStorage.getItem(DATE_FORMAT_STORAGE_KEY) ?? "llll"

    return dayjs(dateString).tz(currentTimezone()).format(f)
}
