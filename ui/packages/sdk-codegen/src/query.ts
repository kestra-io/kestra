interface QueryFilter {
    field?: string;
    operation?: string;
    value?: unknown;
    logical?: string;
    children?: QueryFilter[];
}

function serializeQueryValue(val: unknown): string | undefined {
    if (val == null) return undefined
    const serialized = val.toString()
    if (serialized === "[object Object]" || serialized === "[object Array]") {
        return JSON.stringify(val)
    }
    return serialized
}

/** The Kestra query string: `filters` as bracketed QueryFilter keys, arrays as repeated keys, no leading `?`. */
export function serializeKestraQuery(query: Record<string, unknown> | undefined): string {
    const queryParameters = new URLSearchParams()

    const isObjectRecord = (input: object): boolean => {
        const prototype = Object.getPrototypeOf(input)
        return prototype === null || prototype === Object.prototype || !Object.getOwnPropertyDescriptor(prototype, "constructor")
    }

    const snapshotQueryValue = (
        input: unknown,
        seen = new WeakMap<object, unknown>(),
        active = new WeakSet<object>(),
        snapshotCustomObject = false,
    ): unknown => {
        if (input == null || typeof input !== "object") return input

        const prototype = Object.getPrototypeOf(input)
        if (!snapshotCustomObject && !Array.isArray(input) && !isObjectRecord(input)) return input
        if (active.has(input)) throw new TypeError("Invalid QueryFilter array")

        const existing = seen.get(input)
        if (existing) return existing

        active.add(input)
        try {
            if (Array.isArray(input)) {
                const lengthDescriptor = Object.getOwnPropertyDescriptor(input, "length")
                const length = lengthDescriptor && "value" in lengthDescriptor ? lengthDescriptor.value : undefined
                if (!Number.isSafeInteger(length) || length < 0) throw new TypeError("Invalid QueryFilter array")

                const snapshot = new Array(length)
                seen.set(input, snapshot)
                for (let index = 0; index < length; index++) {
                    const descriptor = Object.getOwnPropertyDescriptor(input, String(index))
                    if (!descriptor || !("value" in descriptor) || !descriptor.enumerable) throw new TypeError("Invalid QueryFilter array")
                    snapshot[index] = snapshotQueryValue(descriptor.value, seen, active, snapshotCustomObject)
                }
                return snapshot
            }

            const snapshot = Object.create(snapshotCustomObject ? null : prototype)
            seen.set(input, snapshot)
            for (const key of Object.keys(input)) {
                const descriptor = Object.getOwnPropertyDescriptor(input, key)
                if (!descriptor || !("value" in descriptor)) throw new TypeError("Invalid QueryFilter array")
                Object.defineProperty(snapshot, key, {
                    value: snapshotQueryValue(
                        descriptor.value,
                        seen,
                        active,
                        snapshotCustomObject && key === "children",
                    ),
                    enumerable: true,
                    configurable: true,
                    writable: true,
                })
            }
            return snapshot
        } finally {
            active.delete(input)
        }
    }

    const serializeQueryFilterArray = (filters: QueryFilter[], prefix = "filters", indexed = false): Array<[string, string]> | undefined => {
        if (filters.length === 0) return undefined
        const parameters: Array<[string, string]> = []
        for (let index = 0; index < filters.length; index++) {
            if (!(index in filters)) return undefined
            const serialized = serializeQueryFilter(filters[index], indexed ? `${prefix}[${index}]` : prefix)
            if (!serialized) return undefined
            parameters.push(...serialized)
        }
        return parameters
    }

    const serializeQueryFilter = (filter: QueryFilter, prefix: string): Array<[string, string]> | undefined => {
        if (filter == null || typeof filter !== "object") return undefined

        const {field, operation, value, logical, children} = filter
        if (logical === "and" || logical === "or") {
            if (field !== undefined || operation !== undefined || value !== undefined || !Array.isArray(children)) return undefined
            return serializeQueryFilterArray(children, `${prefix}[${logical}]`, true)
        }

        if (typeof field !== "string" || typeof operation !== "string" || logical !== undefined || children !== undefined) return undefined
        if (Array.isArray(value)) {
            if (value.length === 0) return undefined
            const serializedValues: string[] = []
            for (let index = 0; index < value.length; index++) {
                if (!(index in value)) return undefined
                const serialized = serializeQueryValue(value[index])
                if (serialized === undefined || serialized === "") return undefined
                serializedValues.push(serialized)
            }
            return [[`${prefix}[${field}][${operation}]`, serializedValues.join(",")]]
        }
        if (typeof value === "object" && value != null && !Array.isArray(value) && isObjectRecord(value)) {
            const entries = Object.entries(value)
            if (entries.length === 0) return undefined
            const parameters: Array<[string, string]> = []
            for (const [key, entryValue] of entries) {
                const serialized = serializeQueryValue(entryValue)
                if (serialized === undefined) return undefined
                parameters.push([`${prefix}[${field}][${operation}][${key}]`, serialized])
            }
            return parameters
        }

        const serialized = serializeQueryValue(value)
        const isValueOptional = operation === "IS_NULL" || operation === "IS_NOT_NULL"
        if (serialized === undefined && !isValueOptional) return undefined
        return [[`${prefix}[${field}][${operation}]`, serialized ?? ""]]
    }

    for (const key in query ?? {}) {
        const param = query?.[key]
        if (param === undefined) {
            continue
        }
        if (key === "filters" && param !== null && !Array.isArray(param)) {
            throw new TypeError("Invalid QueryFilter array")
        }
        let serializedFilters: Array<[string, string]> | undefined
        let fallbackParam: unknown = param
        if (key === "filters" && Array.isArray(param)) {
            fallbackParam = snapshotQueryValue(param, new WeakMap(), new WeakSet(), true)
            try {
                structuredClone(param)
            } catch {
                throw new TypeError("Invalid QueryFilter array")
            }
            try {
                serializedFilters = serializeQueryFilterArray(fallbackParam as QueryFilter[])
            } catch {
                serializedFilters = undefined
            }
        }

        if (serializedFilters) {
            for (const [filterKey, filterValue] of serializedFilters) queryParameters.append(filterKey, filterValue)
        } else if (key === "filters" && Array.isArray(param) && Array.isArray(fallbackParam) && fallbackParam.length > 0) {
            throw new TypeError("Invalid QueryFilter array")
        } else if (Array.isArray(fallbackParam)) {
            fallbackParam.forEach((value: unknown) => {
                const ser = serializeQueryValue(value)
                if (ser !== undefined) {
                    queryParameters.append(key, ser)
                }
            })
        } else {
            const ser = serializeQueryValue(param)
            if (ser !== undefined) {
                queryParameters.append(key, ser)
            }
        }
    }
    return queryParameters.toString()
}
