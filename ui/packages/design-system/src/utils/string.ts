export function afterLastDot(str: string) {
    return str.split(".").pop()
}

/** Label of a constant of a Kestra enum, `SUCCESS` reading `Success`: for values the UI owns, never for data values. */
export function enumLabel(name: string): string {
    return name.charAt(0).toUpperCase() + name.slice(1).toLowerCase()
}
