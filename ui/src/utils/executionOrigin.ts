import type {LocationQuery} from "vue-router"
import type {QueryFilter} from "@kestra-io/kestra-sdk"
import {SYSTEM_FROM_KEY} from "./executionLabels"
import {routeQueryToQueryFilters} from "./queryFilters"

export const ORIGIN_FILTER_KEY = "origin"

export enum ExecutionOrigin {
    MANUAL = "ui",
    TRIGGERED = "trigger",
}

const ORIGIN_KEY_PATTERN = new RegExp(`^(filters(?:\\[(?:and|or)]\\[\\d+])*)\\[${ORIGIN_FILTER_KEY}]\\[([^\\]]+)]$`)
type OriginOperation = Extract<QueryFilter["operation"], "IN" | "NOT_IN">
const ORIGIN_OPERATIONS: ReadonlySet<string> = new Set<OriginOperation>(["IN", "NOT_IN"])
const isOriginOperation = (operation?: string): operation is OriginOperation => !!operation && ORIGIN_OPERATIONS.has(operation)

const originValues = (value: unknown): string[] =>
    (Array.isArray(value) ? value : [value])
        .flatMap(item => typeof item === "string" ? item.split(",") : [])
        .map(item => item.trim())
        .filter(Boolean)

const nextAndSlot = (query: Record<string, unknown>, prefix: string): number => {
    const slotPrefix = `${prefix}[and][`
    const used = Object.keys(query)
        .filter(key => key.startsWith(slotPrefix))
        .map(key => Number.parseInt(key.slice(slotPrefix.length), 10))
        .filter(Number.isFinite)
    return used.length === 0 ? 0 : Math.max(...used) + 1
}

export const originFiltersAsLabelFilters = (query: Record<string, unknown>): Record<string, unknown> => {
    const rewritten: Record<string, unknown> = {}
    const slots = new Map<string, number>()

    for (const [key, value] of Object.entries(query)) {
        const match = key.match(ORIGIN_KEY_PATTERN)
        if (!match) {
            rewritten[key] = value
            continue
        }

        const [, prefix, operation] = match
        const values = originValues(value)
        if (!isOriginOperation(operation) || values.length === 0) continue

        const slot = slots.get(prefix) ?? nextAndSlot(query, prefix)
        slots.set(prefix, slot + 1)
        rewritten[`${prefix}[and][${slot}][labels][${operation}][${SYSTEM_FROM_KEY}]`] = values
    }

    return rewritten
}

export const chartFiltersFromQuery = (query: LocationQuery): QueryFilter[] =>
    routeQueryToQueryFilters(originFiltersAsLabelFilters(query))
