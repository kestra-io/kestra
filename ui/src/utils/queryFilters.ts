import type {LocationQuery} from "vue-router"
import {parseFilterKey} from "@kestra-io/design-system"
import type {LogicalOperator} from "@kestra-io/design-system"
import type {QueryFilter, QueryFilterField, QueryFilterLogical, QueryFilterOp} from "@kestra-io/kestra-sdk"

const QUERY_FILTER_LOGICAL: Record<LogicalOperator, QueryFilterLogical> = {AND: "and", OR: "or"}

/** Coerces a query param to the leaf shape a filter takes, dropping the empty slots of a list. */
const filterLeafValue = (value: unknown): string | string[] =>
    Array.isArray(value)
        ? value.filter(item => item !== null && item !== undefined).map(String)
        : String(value)

/**
 * Builds a `QueryFilter` group node. TExecutions.tshe backend rejects a node that also carries a
 * `field`/`operation`/`value` (see `QueryFilter`'s canonical constructor), so a group is only ever
 * `logical` + `children`, with `logical` in the lowercase form its enum accepts.
 */
const queryFilterNode = (logical: LogicalOperator, children: QueryFilter[]): QueryFilter =>
    ({logical: QUERY_FILTER_LOGICAL[logical], children})

/**
 * Builds one logical position in the filter tree, mirroring the backend's
 * `QueryFilterFormatBinder.NodeBuilder`: direct leaves land here directly, LABELS leaves sharing an
 * operation are merged into one filter unless an IN/NOT_IN key repeats, and nested `[and|or][N]`
 * segments descend into a sub-node keyed by (logical, index) that is recursively flattened by
 * {@link build}.
 */
class FilterNodeBuilder {
    private readonly directLeaves: QueryFilter[] = []
    private readonly labelsByOp = new Map<QueryFilterOp, Record<string, string[]>>()
    private readonly subNodes = new Map<LogicalOperator, Map<number, FilterNodeBuilder>>()

    descend(logical: LogicalOperator, index: number): FilterNodeBuilder {
        const slots = this.subNodes.get(logical) ?? new Map<number, FilterNodeBuilder>()
        this.subNodes.set(logical, slots)
        const slot = slots.get(index) ?? new FilterNodeBuilder()
        slots.set(index, slot)
        return slot
    }

    addLeaf(field: QueryFilterField, operation: QueryFilterOp, subKey: string | undefined, value: string | string[]) {
        if (field === "labels") {
            const values = (Array.isArray(value) ? value : [value]).filter(Boolean)
            if (values.length === 0) return
            if (subKey !== undefined) {
                if (!subKey) return
                const map = this.labelsByOp.get(operation) ?? Object.create(null) as Record<string, string[]>
                map[subKey] = [...(map[subKey] ?? []), ...values]
                this.labelsByOp.set(operation, map)
                return
            }
            this.directLeaves.push({field, operation, value: Array.isArray(value) ? values : values[0]})
            return
        }

        if (field === "searchableData" && subKey) {
            const values = (Array.isArray(value) ? value : [value]).filter(Boolean)
            if (values.length === 0) return
            this.directLeaves.push({field, operation, value: {[subKey]: values.join(",")}})
            return
        }

        this.directLeaves.push({field, operation, value})
    }

    build(): QueryFilter[] {
        const items: QueryFilter[] = [...this.directLeaves]

        this.labelsByOp.forEach((valuesByKey, operation) => {
            const entries = Object.entries(valuesByKey)
            if (entries.length === 0) return

            const hasRepeatedKey = entries.some(([, values]) => values.length > 1)
            if (hasRepeatedKey && (operation === "IN" || operation === "NOT_IN")) {
                const children = entries.flatMap(([key, values]) =>
                    values.map(value => ({field: "labels", operation, value: {[key]: value}} as QueryFilter)),
                )
                items.push(queryFilterNode(operation === "IN" ? "OR" : "AND", children))
                return
            }

            items.push({
                field: "labels",
                operation,
                value: Object.fromEntries(entries.map(([key, values]) => [key, values[0]])),
            })
        })

        this.subNodes.forEach((slots, logical) => {
            const branches: QueryFilter[] = []
            slots.forEach((slot) => {
                const slotItems = slot.build()
                if (slotItems.length === 0) return
                branches.push(slotItems.length === 1
                    ? slotItems[0]
                    : queryFilterNode("AND", slotItems))
            })
            if (branches.length === 0) return
            items.push(branches.length === 1 && logical === "AND"
                ? branches[0]
                : queryFilterNode(logical, branches))
        })

        return items
    }
}

const wireKey = (filter: QueryFilter): string =>
    filter.logical ?? `${filter.field}[${filter.operation}]`

const groupWireCollisions = (filters: QueryFilter[]): QueryFilter[] => {
    const wireKeyCounts = new Map<string, number>()
    filters.forEach(filter => wireKeyCounts.set(wireKey(filter), (wireKeyCounts.get(wireKey(filter)) ?? 0) + 1))
    const collides = (filter: QueryFilter) => (wireKeyCounts.get(wireKey(filter)) ?? 0) > 1
    if (!filters.some(collides)) return filters

    return [
        ...filters.filter(filter => !collides(filter)),
        queryFilterNode("AND", filters.filter(collides)),
    ]
}

/**
 * Converts a route's raw `filters[...]` query params (as produced by the design system's
 * `encodeFiltersToQuery` / `encodeFilterGroupsToQuery`) into the `QueryFilter[]` array shape the
 * generated `@kestra-io/kestra-sdk` search functions expect. This lives in the app, not in the
 * design system: the design system owns the URL key format (and exposes `parseFilterKey` for it),
 * while the backend payload shape is the app's business.
 *
 * Unlike `decodeSearchParams` — which targets restoring `KsFilter` UI chips and lossily flattens a
 * labels `subKey` into a `"key:value"` string — this preserves the LABELS sub-key structure and
 * nested AND/OR grouping needed for a faithful backend request, by porting
 * `QueryFilterFormatBinder`'s tree-building.
 *
 * Accepts any bag, not just a `LocationQuery`: bulk actions hand over the list page's route query
 * with their own options (`latestRevision`, `newStatus`, ...) merged in, and only `filters[...]`
 * keys are read.
 */
export const routeQueryToQueryFilters = (query: Record<string, unknown>): QueryFilter[] => {
    const root = new FilterNodeBuilder()

    for (const [key, value] of Object.entries(query)) {
        if (!key.startsWith("filters[") || !value) continue
        const parsed = parseFilterKey(key)
        if (!parsed) continue

        let target = root
        for (const segment of parsed.chain) {
            target = target.descend(segment.logical, segment.index)
        }
        target.addLeaf(
            parsed.field as QueryFilterField,
            parsed.operation as QueryFilterOp,
            parsed.subKey,
            filterLeafValue(value),
        )
    }

    return groupWireCollisions(root.build())
}

const isKindLeaf = (filter: QueryFilter): boolean => filter.field === "kind"

const countKindLeaves = (filters: QueryFilter[]): number =>
    filters.reduce((count, filter) => count + (filter.children ? countKindLeaves(filter.children) : Number(isKindLeaf(filter))), 0)

const selectsNormalKindOnly = (filter: QueryFilter): boolean => {
    const values = [filter.value].flat()
    return isKindLeaf(filter)
        && (filter.operation === "EQUALS" || filter.operation === "IN")
        && values.length > 0
        && values.every(value => value === "NORMAL")
}

/**
 * Drops a top-level kind filter selecting NORMAL alone from an execution or log search: normal runs are stored with no
 * kind, which only the backend's no-kind-filter default matches (kestra-io/kestra#21536).
 */
export const withoutNormalOnlyKindFilter = (filters: QueryFilter[]): QueryFilter[] => {
    const normalOnly = filters.filter(selectsNormalKindOnly)
    return normalOnly.length > 0 && normalOnly.length === countKindLeaves(filters)
        ? filters.filter(filter => !normalOnly.includes(filter))
        : filters
}

export const routeQueryToExecutionQueryFilters = (query: Record<string, unknown>): QueryFilter[] =>
    withoutNormalOnlyKindFilter(routeQueryToQueryFilters(query))

/**
 * Keeps only the top-level `filters[...]` params of a route query that sit on one of `fields`.
 *
 * Use it to narrow a filter dropdown's own value lookup by the filters already applied to the list.
 * Because top-level filter params are ANDed together, forwarding a subset of them can only loosen
 * the lookup - so it never hides a value the list itself would show. That is also why members of a
 * nested AND/OR group are never forwarded: dropping one disjunct of an OR would tighten the lookup
 * instead, and could hide values the list shows.
 *
 * Pagination and sort params are dropped for free: they are not `filters[...]` keys.
 */
export const keepTopLevelFilters = (query: LocationQuery, fields: string[]): LocationQuery =>
    Object.fromEntries(
        Object.entries(query).filter(([key, value]) => {
            if (!key.startsWith("filters[") || !value) return false

            const parsed = parseFilterKey(key)
            return parsed !== null && parsed.chain.length === 0 && fields.includes(parsed.field)
        }),
    )

const isKeyedLabelLeaf = (filter: QueryFilter): filter is QueryFilter & {value: Record<string, unknown>} =>
    filter.logical === undefined && filter.field === "labels" && typeof filter.value === "object" && filter.value !== null && !Array.isArray(filter.value)

const mergeKeyedLabelLeaves = (leaves: Array<QueryFilter & {value: Record<string, unknown>}>): QueryFilter => {
    const valuesByKey: Record<string, unknown[]> = {}
    leaves.flatMap(leaf => Object.entries(leaf.value)).forEach(([key, value]) => {
        valuesByKey[key] = [...(valuesByKey[key] ?? []), ...(Array.isArray(value) ? value : [value])]
    })
    return {field: "labels", operation: leaves[0].operation, value: valuesByKey}
}

export const flattenLogicalFilters = (filters: QueryFilter[]): QueryFilter[] =>
    filters.flatMap((filter) => {
        if (filter.logical === undefined) return [filter]
        const children = filter.children ?? []
        const keyedLabelLeaves = children.filter(isKeyedLabelLeaf)
        const isRepeatedLabelIn = filter.logical === "or"
            && children.length > 0
            && keyedLabelLeaves.length === children.length
            && children.every(child => child.operation === "IN")
        return isRepeatedLabelIn ? [mergeKeyedLabelLeaves(keyedLabelLeaves)] : flattenLogicalFilters(children)
    })
