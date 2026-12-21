import {State, type Dayjs} from "@kestra-io/design-system"

export interface DurationHistoryEntry {
    date: Dayjs | string | number;
    state: string;
}

export interface DurationBreakdown {
    /** Total elapsed time in milliseconds, always equal to `queued + running + paused`; time stopped at a breakpoint is left out. */
    total: number;
    /** Time spent waiting to be picked up by a worker, including inter-attempt waiting. */
    queued: number;
    /** Time spent executing, including the teardown window while a run is being killed. */
    running: number;
    /** Time spent waiting on a human in a paused run. */
    paused: number;
    /** Whether the task run has not yet reached a terminal state. */
    isRunning: boolean;
}

/** A span during which the whole run was stopped at a breakpoint; `to` is missing while it still is. */
export interface BreakpointStop {
    from: number;
    to?: number;
}

type Bucket = "queued" | "running" | "paused"

const EXECUTING_STATES: string[] = [State.RUNNING, State.KILLING]
function bucketOf(state: string): Bucket | undefined {
    if (state === State.BREAKPOINT) return undefined
    if (EXECUTING_STATES.includes(state)) return "running"
    if (state === State.PAUSED) return "paused"
    return "queued"
}

function toMillis(date: Dayjs | string | number): number {
    if (typeof date === "number") return date
    if (typeof date === "string") return new Date(date).getTime()
    return date.valueOf()
}

function sortedEntries(histories: DurationHistoryEntry[]): {date: number; state: string}[] {
    return histories
        .map((history) => ({date: toMillis(history.date), state: history.state}))
        .filter((history) => Number.isFinite(history.date) && Boolean(history.state))
        .sort((a, b) => a.date - b.date)
}

/** The spans an execution spent stopped at a breakpoint, read from its own state history. */
export function breakpointStops(histories: DurationHistoryEntry[]): BreakpointStop[] {
    const entries = sortedEntries(histories)
    return entries.flatMap((entry, i) => entry.state === State.BREAKPOINT ? [{from: entry.date, to: entries[i + 1]?.date}] : [])
}

function stoppedWithin(from: number, to: number, stops: BreakpointStop[], now: number): number {
    return stops.reduce((sum, stop) => sum + Math.max(0, Math.min(to, stop.to ?? now) - Math.max(from, stop.from)), 0)
}

/**
 * Splits a task run's flat state-history transitions into queued, running and paused time.
 * Each transition opens a span that lasts until the next one and is attributed by the state that
 * opened it, so `queued + running + paused` is always exactly `total`. Time stopped at a breakpoint,
 * in the task run's own history or in `stops`, is left out.
 */
export function computeDurationBreakdown(
    histories: DurationHistoryEntry[],
    now: number = Date.now(),
    stops: BreakpointStop[] = [],
): DurationBreakdown {
    const entries = sortedEntries(histories)

    if (entries.length === 0) {
        return {total: 0, queued: 0, running: 0, paused: 0, isRunning: false}
    }

    const last = entries[entries.length - 1]
    const isRunning = Boolean(State.isRunning(last.state))

    const spans: Record<Bucket, number> = {queued: 0, running: 0, paused: 0}

    for (let i = 0; i < entries.length - 1; i++) {
        const bucket = bucketOf(entries[i].state)
        if (bucket) {
            const [from, to] = [entries[i].date, entries[i + 1].date]
            spans[bucket] += to - from - stoppedWithin(from, to, stops, now)
        }
    }

    const lastBucket = bucketOf(last.state)
    if (isRunning && lastBucket && now > last.date) {
        spans[lastBucket] += now - last.date - stoppedWithin(last.date, now, stops, now)
    }

    return {
        total: spans.queued + spans.running + spans.paused,
        queued: spans.queued,
        running: spans.running,
        paused: spans.paused,
        isRunning,
    }
}

export interface TaskRunLike {
    state?: {
        histories?: DurationHistoryEntry[] | null;
    } | null;
}

/**
 * The duration, in milliseconds, of the longest task run in the list — the denominator an
 * execution's task nodes scale their duration bar against so bar lengths are comparable.
 * A task run with no history (never started) or a zero-duration one does not raise it.
 */
export function computeLongestTaskRunDuration(
    taskRuns: TaskRunLike[],
    now: number = Date.now(),
): number {
    return taskRuns.reduce((longest, taskRun) => {
        const histories = taskRun.state?.histories
        if (!histories?.length) return longest
        const total = computeDurationBreakdown(histories, now).total
        return total > longest ? total : longest
    }, 0)
}
