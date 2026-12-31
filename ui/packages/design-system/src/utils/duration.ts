import dayjs from "../date/dayjs"
import humanizeDuration, {type Options as HumanizeDurationOptions} from "humanize-duration"

const humanizeDurationLanguages = {
    en: {
        y: () => "y",
        mo: () => "mo",
        w: () => "w",
        d: () => "d",
        h: () => "h",
        m: () => "m",
        s: () => "s",
        ms: () => "ms",
    },
    fr: {
        y: () => "a",
        mo: () => "mo",
        w: () => "se",
        d: () => "j",
        h: () => "h",
        m: () => "m",
        s: () => "s",
        ms: () => "ms",
    },
    sv: {
        y: () => "år",
        mo: () => "mån",
        w: () => "v",
        d: () => "d",
        h: () => "tim",
        m: () => "min",
        s: () => "s",
        ms: () => "ms",
    },
    tr: {
        y: () => "y",
        mo: () => "ay",
        w: () => "hf",
        d: () => "g",
        h: () => "sa",
        m: () => "dk",
        s: () => "sn",
        ms: () => "ms",
    },
    "zh_CN": {
        y: () => "年",
        mo: () => "月",
        w: () => "周",
        d: () => "天",
        h: () => "小时",
        m: () => "分钟",
        s: () => "秒",
        ms: () => "毫秒",
    },
}

const ISO_8601_DURATION = /^-?P(?!$)(\d+(?:\.\d+)?Y)?(\d+(?:\.\d+)?M)?(\d+(?:\.\d+)?W)?(\d+(?:\.\d+)?D)?(T(?!$)(\d+(?:\.\d+)?H)?(\d+(?:\.\d+)?M)?(\d+(?:\.\d+)?S)?)?$/

/** Whether the text is an ISO 8601 duration; dayjs coerces anything else to null rather than failing. */
export function isValidDuration(value: string): boolean {
    return ISO_8601_DURATION.test(value)
}

export function duration(isoString: string) {
    if (!isValidDuration(isoString)) return 0

    // dayjs parses "-PT5S" as a positive 5s, so the leading sign has to be reapplied.
    const seconds = dayjs.duration(isoString).asMilliseconds() / 1000
    return isoString.startsWith("-") ? -seconds : seconds
}

export function humanDuration(
    value: number | string,
    options?: HumanizeDurationOptions & {languages?: typeof humanizeDurationLanguages},
) {
    options = options || {maxDecimalPoints: 2}
    options.spacer = ""
    const language = localStorage.getItem("lang") || "en"
    options.language = language
    // humanize-duration has no regional variants such as pt_BR, so fall back to the base language, then English.
    options.fallbacks = [language.split("_")[0], "en"]
    options.languages = humanizeDurationLanguages
    options.largest = 2

    if (typeof value !== "number") {
        value = duration(value)
    }

    return humanizeDuration(value * 1000, options).replace(
        /\.([0-9])s$/i,
        ".$10s",
    )
}