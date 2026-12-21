
export interface TimelineExecution {
    id: string;
    namespace: string;
    flowId: string;
    state: string;
    startMs: number;
    endMs: number;
    ongoing?: boolean;
}

export interface TimelineExecutionWithLane extends TimelineExecution {
    lane: number;
}

export interface NamespaceGroup {
    namespace: string;
    total: number;
    failed: number;
    flows: FlowGroup[];
}

export interface FlowGroup {
    namespace: string;
    flowId: string;
    total: number;
    failed: number;
    executions: TimelineExecution[];
}

export interface StateBucket {
    startMs: number;
    endMs: number;
    total: number;
    byState: Record<string, number>;
    dominantState: string;
}

const FAILED_LIKE_STATES = new Set(["FAILED", "KILLED", "KILLING", "WARNING"])

export function isFailedLikeState(state: string): boolean {
    return FAILED_LIKE_STATES.has(state)
}

export function groupByNamespace(executions: TimelineExecution[]): NamespaceGroup[] {
    const namespaces = new Map<string, Map<string, TimelineExecution[]>>()

    for (const execution of executions) {
        let flows = namespaces.get(execution.namespace)
        if (!flows) {
            flows = new Map()
            namespaces.set(execution.namespace, flows)
        }
        const bucket = flows.get(execution.flowId) ?? []
        bucket.push(execution)
        flows.set(execution.flowId, bucket)
    }

    return [...namespaces.entries()]
        .map(([namespace, flows]) => {
            const flowGroups: FlowGroup[] = [...flows.entries()]
                .map(([flowId, flowExecutions]) => ({
                    namespace,
                    flowId,
                    total: flowExecutions.length,
                    failed: flowExecutions.filter(e => isFailedLikeState(e.state)).length,
                    executions: flowExecutions,
                }))
                .sort((a, b) => b.total - a.total)

            return {
                namespace,
                total: flowGroups.reduce((sum, f) => sum + f.total, 0),
                failed: flowGroups.reduce((sum, f) => sum + f.failed, 0),
                flows: flowGroups,
            }
        })
        .sort((a, b) => b.total - a.total)
}

export function assignLanes(executions: TimelineExecution[]): TimelineExecutionWithLane[] {
    const sorted = [...executions].sort((a, b) => a.startMs - b.startMs)
    const laneEndMs: number[] = []
    const result: TimelineExecutionWithLane[] = []

    for (const execution of sorted) {
        let lane = laneEndMs.findIndex(end => end <= execution.startMs)
        if (lane === -1) {
            lane = laneEndMs.length
            laneEndMs.push(execution.endMs)
        } else {
            laneEndMs[lane] = execution.endMs
        }
        result.push({...execution, lane})
    }

    return result
}

export const MIN_DISCRETE_BAR_WIDTH_PX = 3

function slotResolution(rangeSpanMs: number, availableWidthPx: number): {slotCount: number; slotSpanMs: number} {
    const slotCount = Math.max(1, Math.floor(availableWidthPx / MIN_DISCRETE_BAR_WIDTH_PX))
    return {slotCount, slotSpanMs: rangeSpanMs / slotCount}
}

function slotIndexFor(startMs: number, rangeStartMs: number, rangeEndMs: number, slotCount: number, slotSpanMs: number): number {
    const anchor = Math.min(Math.max(startMs, rangeStartMs), rangeEndMs - 1)
    return Math.min(slotCount - 1, Math.floor((anchor - rangeStartMs) / slotSpanMs))
}

export function shouldBucketRow(
    executions: TimelineExecution[],
    rangeStartMs: number,
    rangeEndMs: number,
    availableWidthPx: number,
): boolean {
    const span = rangeEndMs - rangeStartMs
    if (executions.length <= 0 || availableWidthPx <= 0 || span <= 0) return false

    const {slotCount, slotSpanMs} = slotResolution(span, availableWidthPx)
    const occupiedSlots = new Set<number>()

    for (const execution of executions) {
        const slot = slotIndexFor(execution.startMs, rangeStartMs, rangeEndMs, slotCount, slotSpanMs)
        if (occupiedSlots.has(slot)) return true
        occupiedSlots.add(slot)
    }

    return false
}

export function shouldCollapseLanes(
    executions: TimelineExecution[],
    rangeStartMs: number,
    rangeEndMs: number,
    availableWidthPx: number,
): boolean {
    const span = rangeEndMs - rangeStartMs
    if (executions.length <= 1 || availableWidthPx <= 0 || span <= 0) return false

    const {slotCount, slotSpanMs} = slotResolution(span, availableWidthPx)
    const occupiedSlots = new Set<number>()
    let hasCollision = false

    for (const execution of executions) {
        const visibleSpan = Math.min(execution.endMs, rangeEndMs) - Math.max(execution.startMs, rangeStartMs)
        if (visibleSpan >= slotSpanMs) return false

        const slot = slotIndexFor(execution.startMs, rangeStartMs, rangeEndMs, slotCount, slotSpanMs)
        if (occupiedSlots.has(slot)) hasCollision = true
        else occupiedSlots.add(slot)
    }

    return hasCollision
}

export interface DensityPoint {
    startMs: number;
    state: string;
    count: number;
}

function fillBuckets(
    points: DensityPoint[],
    rangeStartMs: number,
    rangeEndMs: number,
    bucketCount: number,
    bucketSpanMs: number,
): StateBucket[] {
    const buckets: StateBucket[] = Array.from({length: bucketCount}, (_, i) => ({
        startMs: rangeStartMs + i * bucketSpanMs,
        endMs: rangeStartMs + (i + 1) * bucketSpanMs,
        total: 0,
        byState: {},
        dominantState: "",
    }))

    for (const point of points) {
        const index = slotIndexFor(point.startMs, rangeStartMs, rangeEndMs, bucketCount, bucketSpanMs)
        const bucket = buckets[index]
        bucket.total += point.count
        bucket.byState[point.state] = (bucket.byState[point.state] ?? 0) + point.count
    }

    for (const bucket of buckets) {
        let max = 0
        for (const [state, count] of Object.entries(bucket.byState)) {
            if (count > max) {
                max = count
                bucket.dominantState = state
            }
        }
    }

    return buckets
}

export function densityPointsFrom(rows: Record<string, unknown>[]): DensityPoint[] {
    return rows
        .map(row => ({startMs: Date.parse(String(row.date)), state: String(row.state), count: Number(row.total)}))
        .filter(point => !Number.isNaN(point.startMs) && point.count > 0)
}

export interface RowDensityPoint extends DensityPoint {
    namespace: string;
    flowId: string;
}

export interface AggregatedFlowGroup {
    namespace: string;
    flowId: string;
    total: number;
    failed: number;
    points: DensityPoint[];
}

export interface AggregatedNamespaceGroup {
    namespace: string;
    total: number;
    failed: number;
    flows: AggregatedFlowGroup[];
}

export function rowDensityPointsFrom(rows: Record<string, unknown>[]): RowDensityPoint[] {
    return rows.flatMap(row => {
        const [point] = densityPointsFrom([row])
        return point ? [{...point, namespace: String(row.namespace), flowId: String(row.flowId)}] : []
    })
}

export function groupDensityByNamespace(points: RowDensityPoint[]): AggregatedNamespaceGroup[] {
    const namespaces = new Map<string, Map<string, DensityPoint[]>>()

    for (const {namespace, flowId, ...point} of points) {
        let flows = namespaces.get(namespace)
        if (!flows) {
            flows = new Map()
            namespaces.set(namespace, flows)
        }
        const flowPoints = flows.get(flowId) ?? []
        flowPoints.push(point)
        flows.set(flowId, flowPoints)
    }

    const countOf = (flowPoints: DensityPoint[], keep: (point: DensityPoint) => boolean = () => true) =>
        flowPoints.reduce((sum, point) => keep(point) ? sum + point.count : sum, 0)

    return [...namespaces.entries()]
        .map(([namespace, flows]) => {
            const flowGroups: AggregatedFlowGroup[] = [...flows.entries()]
                .map(([flowId, flowPoints]) => ({
                    namespace,
                    flowId,
                    total: countOf(flowPoints),
                    failed: countOf(flowPoints, point => isFailedLikeState(point.state)),
                    points: flowPoints,
                }))
                .sort((a, b) => b.total - a.total)

            return {
                namespace,
                total: flowGroups.reduce((sum, f) => sum + f.total, 0),
                failed: flowGroups.reduce((sum, f) => sum + f.failed, 0),
                flows: flowGroups,
            }
        })
        .sort((a, b) => b.total - a.total)
}

const toPoint = (execution: TimelineExecution): DensityPoint => ({startMs: execution.startMs, state: execution.state, count: 1})

export function bucketize(
    executions: TimelineExecution[],
    rangeStartMs: number,
    rangeEndMs: number,
    availableWidthPx: number,
): StateBucket[] {
    const span = rangeEndMs - rangeStartMs
    if (span <= 0 || availableWidthPx <= 0) return []

    const {slotCount, slotSpanMs} = slotResolution(span, availableWidthPx)
    return fillBuckets(executions.map(toPoint), rangeStartMs, rangeEndMs, slotCount, slotSpanMs).filter(bucket => bucket.total > 0)
}

export function bucketizeDensity(
    points: DensityPoint[],
    rangeStartMs: number,
    rangeEndMs: number,
    availableWidthPx: number,
    granularityMs: number,
): StateBucket[] {
    const span = rangeEndMs - rangeStartMs
    if (span <= 0 || availableWidthPx <= 0) return []

    const bucketSpanMs = Math.max(slotResolution(span, availableWidthPx).slotSpanMs, granularityMs)
    const visiblePoints = points.filter(point => point.startMs + granularityMs > rangeStartMs && point.startMs < rangeEndMs)
    return fillBuckets(visiblePoints, rangeStartMs, rangeEndMs, Math.ceil(span / bucketSpanMs), bucketSpanMs).filter(bucket => bucket.total > 0)
}

export function densitySeries(
    points: DensityPoint[],
    rangeStartMs: number,
    rangeEndMs: number,
    bucketCount: number,
): StateBucket[] {
    const span = rangeEndMs - rangeStartMs
    if (span <= 0 || bucketCount <= 0) return []

    return fillBuckets(points, rangeStartMs, rangeEndMs, bucketCount, span / bucketCount)
}

const MINUTE_MS = 60_000
const HOUR_MS = 60 * MINUTE_MS
const DAY_MS = 24 * HOUR_MS
const WEEK_MS = 7 * DAY_MS
const FIRST_EPOCH_MONDAY_MS = 4 * DAY_MS

const DENSITY_LEVELS = [
    {granularityMs: MINUTE_MS, chunkMs: 3 * HOUR_MS, alignMs: HOUR_MS, alignOffsetMs: 0},
    {granularityMs: HOUR_MS, chunkMs: 23 * HOUR_MS, alignMs: HOUR_MS, alignOffsetMs: 0},
    {granularityMs: DAY_MS, chunkMs: 90 * DAY_MS, alignMs: DAY_MS, alignOffsetMs: 0},
    {granularityMs: WEEK_MS, chunkMs: 26 * WEEK_MS, alignMs: WEEK_MS, alignOffsetMs: FIRST_EPOCH_MONDAY_MS},
]
const MIN_DENSITY_BUCKETS = 24
export const MAX_DENSITY_REQUESTS = 8

export interface DensityRequest {
    startMs: number;
    endMs: number;
    isOpenEnded: boolean;
}

export interface DensityPlan {
    granularityMs: number;
    requests: DensityRequest[];
}

export function planDensityRequests(rangeStartMs: number, rangeEndMs: number, nowMs: number = Date.now()): DensityPlan {
    const span = Math.max(rangeEndMs - rangeStartMs, 1)
    const affordable = DENSITY_LEVELS.filter(level => Math.ceil(span / level.chunkMs) + 1 <= MAX_DENSITY_REQUESTS)
    const detailed = affordable.filter(level => span / level.granularityMs >= MIN_DENSITY_BUCKETS)
    const level = detailed.at(-1) ?? affordable[0] ?? DENSITY_LEVELS[DENSITY_LEVELS.length - 1]
    const endsAtNow = nowMs - rangeEndMs < MINUTE_MS

    const requests: DensityRequest[] = []
    const alignedOriginMs = Math.floor((rangeStartMs - level.alignOffsetMs) / level.alignMs) * level.alignMs + level.alignOffsetMs
    let startMs = rangeStartMs
    for (let boundary = alignedOriginMs + level.chunkMs; startMs < rangeEndMs; boundary += level.chunkMs) {
        const endMs = Math.min(boundary, rangeEndMs)
        const isLast = endMs >= rangeEndMs
        requests.push({
            startMs,
            endMs,
            isOpenEnded: isLast && endsAtNow,
        })
        startMs = endMs
    }

    return {granularityMs: level.granularityMs, requests}
}

export interface StateCount {
    state: string;
    count: number;
}

function sortedStateCounts(counts: Map<string, number>): StateCount[] {
    return [...counts.entries()]
        .map(([state, count]) => ({state, count}))
        .sort((a, b) => b.count - a.count)
}

export function countByState(executions: TimelineExecution[]): StateCount[] {
    const counts = new Map<string, number>()
    for (const execution of executions) {
        counts.set(execution.state, (counts.get(execution.state) ?? 0) + 1)
    }
    return sortedStateCounts(counts)
}

export function countPointsByState(points: DensityPoint[]): StateCount[] {
    const counts = new Map<string, number>()
    for (const point of points) {
        counts.set(point.state, (counts.get(point.state) ?? 0) + point.count)
    }
    return sortedStateCounts(counts)
}

export type FetchMode = "raw" | "aggregated"

export const MAX_RAW_EXECUTIONS = 1000
export const RAW_MODE_REENTRY_THRESHOLD = 800

export function resolveFetchMode(total: number, previousMode: FetchMode): FetchMode {
    if (total > MAX_RAW_EXECUTIONS) return "aggregated"
    if (previousMode === "aggregated" && total > RAW_MODE_REENTRY_THRESHOLD) return "aggregated"
    return "raw"
}

export interface AxisTick {
    ms: number;
    isNow: boolean;
}

export function axisTickFormat(rangeSpanMs: number, tickCount: number): string {
    if (rangeSpanMs / tickCount < MINUTE_MS) return "LTS"
    if (rangeSpanMs < DAY_MS) return "LT"
    if (rangeSpanMs < 7 * DAY_MS) return "MMM D, LT"
    return "MMM D"
}

export function isWithinNamespace(namespace: string, parent: string): boolean {
    return namespace === parent || namespace.startsWith(`${parent}.`)
}

const MAX_AXIS_TICKS = 6
const MIN_AXIS_TICK_SPACING_PX = 96

export function axisTickCount(availableWidthPx: number): number {
    return Math.min(MAX_AXIS_TICKS, Math.max(1, Math.floor(availableWidthPx / MIN_AXIS_TICK_SPACING_PX)))
}

export function buildAxisTicks(rangeStartMs: number, rangeEndMs: number, tickCount: number, nowMs: number): AxisTick[] {
    const span = rangeEndMs - rangeStartMs
    if (span <= 0) return []

    const isPinnedToNow = nowMs - rangeEndMs < 60_000
    return Array.from({length: tickCount + 1}, (_, i) => ({
        ms: rangeStartMs + (span * i) / tickCount,
        isNow: i === tickCount && isPinnedToNow,
    }))
}

const CHART_TOKEN_BY_STATE: Record<string, string> = {
    SUBMITTED: "created",
    RESUBMITTED: "restarted",
}

export function stateChartColor(state: string): string {
    return `var(--ks-chart-${CHART_TOKEN_BY_STATE[state] ?? state.toLowerCase()})`
}
