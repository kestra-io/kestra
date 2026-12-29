import * as dagre from "dagre"
import {computeDagLayout} from "./dagLayout"
import {isLineageEdge} from "./relationKind"

export interface RoutedEdgeInput {
    id: string;
    source: string;
    target: string;
    kind?: string;
}

export interface Point {
    x: number;
    y: number;
}

export interface DagRouting {
    /** Centre of each card. */
    positions: Map<string, Point>;
    /** The points each edge runs through, from its source card to its target card. */
    routes: Map<string, Point[]>;
}

const TRUNK_SIZE = {width: 1, height: 8}
const TRUNK_PREFIX = "trunk:"
const GROUP_PREFIX = "group:"
const CHANNEL_SPACING = 12
const TURN_COST = 64

/** The edge the column ranking walks, or none for an undirected relation, which ranks nothing. */
function rankingEdge({source, target, kind}: RoutedEdgeInput): {source: string; target: string} | undefined {
    return isLineageEdge(kind) || kind === "PART_OF" || kind === "DEPENDS_ON" ? {source, target} : undefined
}

/**
 * Columns from {@link computeDagLayout}, then rows and edge routes from dagre. An edge spanning several columns runs
 * through one slot per column it crosses, so it never passes under a card, and the edges of one kind leaving the same
 * card share those slots: one trunk with a branch per target instead of a band of parallel lines.
 */
export function routeDag(
    nodeIDs: string[],
    edges: RoutedEdgeInput[],
    options: {
        width: number;
        height: number;
        columnGap: number;
        rowGap: number;
        priority?: (id: string) => number;
        ownColumn?: (id: string) => boolean;
    },
): DagRouting {
    const {width, height, columnGap, rowGap} = options
    const columns = computeDagLayout(
        nodeIDs,
        edges.flatMap((edge) => rankingEdge(edge) ?? []),
        {columnGap: 1, rowGap: 1, priority: options.priority, ownColumn: options.ownColumn},
    )
    const column = (id: string): number => columns.get(id)?.x ?? 0

    const graph = new dagre.graphlib.Graph({multigraph: true, compound: true})
    graph.setGraph({
        rankdir: "LR",
        ranker: "network-simplex",
        ranksep: columnGap - width,
        nodesep: rowGap - height,
        edgesep: 8,
    })
    graph.setDefaultEdgeLabel(() => ({}))
    columns.forEach((_, id) => graph.setNode(id, {width, height}))

    // A cluster per group keeps the members of one group next to each other in every column.
    const priority = options.priority
    if (priority && new Set([...columns.keys()].map(priority)).size > 1) {
        columns.forEach((_, id) => {
            const group = `${GROUP_PREFIX}${priority(id)}`
            if (!graph.hasNode(group)) {
                graph.setNode(group, {})
            }
            graph.setParent(id, group)
        })
    }

    const link = (from: string, to: string, name: string, weight: number): void => {
        const existing = graph.edge(from, to, name)
        graph.setEdge(from, to, {minlen: 1, weight: (existing?.weight ?? 0) + weight}, name)
    }

    /** The cards and trunk slots each edge runs through, left to right, and the bus it shares with its trunk. */
    const lanes = new Map<string, {stops: string[]; bus: string; first: number; forward: boolean}>()
    /** Edges joining two cards of one column, which run out and back through the gap on the column's right. */
    const sides = new Map<string, {source: string; target: string; bus: string}>()
    const ends = (edge: RoutedEdgeInput): {near: string; far: string; group: string; family: string} => {
        const forward = column(edge.target) > column(edge.source)
        const [near, far] = forward ? [edge.source, edge.target] : [edge.target, edge.source]
        const family = `${column(near)}:${edge.kind ?? ""}:${forward ? ">" : "<"}`
        return {near, far, group: `${near}:${family}`, family}
    }
    const routable = edges.filter((edge) => graph.hasNode(edge.source) && graph.hasNode(edge.target) && edge.source !== edge.target)
    const farsOf = new Map<string, {family: string; fars: Set<string>}>()
    routable.filter((edge) => Math.abs(column(edge.source) - column(edge.target)) > 1).forEach((edge) => {
        const {far, group, family} = ends(edge)
        const entry = farsOf.get(group) ?? {family, fars: new Set<string>()}
        entry.fars.add(far)
        farsOf.set(group, entry)
    })
    // A card whose far cards are all reached, with the same kind of edge, by another card of its column joins that card's
    // trunk, so two flows writing the same assets draw one line instead of two side by side.
    const busOfGroup = new Map<string, string>()
    const bySize = [...farsOf].sort(([, first], [, second]) => second.fars.size - first.fars.size)
    bySize.forEach(([group, {family, fars}]) => {
        const host = bySize.find(([other, candidate]) => other !== group && busOfGroup.has(other) && candidate.family === family
            && [...fars].every((far) => candidate.fars.has(far)))
        busOfGroup.set(group, host ? busOfGroup.get(host[0])! : `${TRUNK_PREFIX}${group}`)
    })
    const busOf = (edge: RoutedEdgeInput): string => {
        const {group} = ends(edge)
        return busOfGroup.get(group) ?? `${TRUNK_PREFIX}${group}`
    }

    routable.forEach((edge) => {
        const span = column(edge.target) - column(edge.source)
        if (span === 0) {
            sides.set(edge.id, {source: edge.source, target: edge.target, bus: `side:${edge.source}:${edge.kind ?? ""}`})
            return
        }
        const {near, far} = ends(edge)
        const weight = isLineageEdge(edge.kind) ? 2 : 1
        const bus = busOf(edge)

        const stops = [near]
        for (let step = 1; step < Math.abs(span); step++) {
            const stop = `${bus}:${step}`
            if (!graph.hasNode(stop)) {
                graph.setNode(stop, {...TRUNK_SIZE})
            }
            stops.push(stop)
        }
        stops.push(far)
        stops.slice(1).forEach((to, index) => link(stops[index], to, to === far ? edge.id : bus, weight))

        lanes.set(edge.id, {stops, bus, first: column(near), forward: span > 0})
    })

    dagre.layout(graph)
    placeTrunks(graph, lanes, height)

    /** One vertical channel per bus in each gap between two columns, top bus first. */
    const busesByGap = new Map<number, Map<string, number>>()
    lanes.forEach(({stops, bus, first}) => stops.slice(1).forEach((_, hop) => {
        const buses = busesByGap.get(first + hop) ?? new Map<string, number>()
        buses.set(bus, graph.node(stops[0]).y)
        busesByGap.set(first + hop, buses)
    }))
    sides.forEach(({source, bus}) => {
        const buses = busesByGap.get(column(source)) ?? new Map<string, number>()
        buses.set(bus, graph.node(source).y)
        busesByGap.set(column(source), buses)
    })

    // Each gap is as wide as its channels need, so a column with few edges around it does not push the graph apart.
    const lastColumn = Math.max(0, ...[...columns.keys()].map(column))
    const columnX = new Map<number, number>([[0, width / 2]])
    for (let gap = 0; gap <= lastColumn; gap++) {
        const channels = busesByGap.get(gap)?.size ?? 0
        const gapWidth = Math.max(columnGap - width, (channels + 1) * CHANNEL_SPACING)
        columnX.set(gap + 1, columnX.get(gap)! + width + gapWidth)
    }

    const positions = new Map<string, Point>()
    columns.forEach((_, id) => positions.set(id, {x: columnX.get(column(id))!, y: graph.node(id).y}))

    const channelX = new Map<string, number>()
    busesByGap.forEach((buses, gap) => {
        const left = columnX.get(gap)! + width / 2
        const right = columnX.get(gap + 1)! - width / 2
        const ordered = [...buses].sort(([, a], [, b]) => a - b)
        ordered.forEach(([bus], index) => channelX.set(`${gap}:${bus}`, left + ((right - left) * (index + 1)) / (ordered.length + 1)))
    })

    const routes = new Map<string, Point[]>()
    lanes.forEach(({stops, bus, first, forward}, id) => {
        const ys = stops.map((stop) => graph.node(stop).y)
        const points: Point[] = [{x: columnX.get(first)! + width / 2, y: ys[0]}]
        stops.slice(1).forEach((_, hop) => {
            const x = channelX.get(`${first + hop}:${bus}`)!
            points.push({x, y: ys[hop]}, {x, y: ys[hop + 1]})
        })
        points.push({x: columnX.get(first + stops.length - 1)! - width / 2, y: ys[ys.length - 1]})
        const corners = withoutStraightRuns(points)
        routes.set(id, forward ? corners : corners.reverse())
    })
    sides.forEach(({source, target, bus}, id) => {
        const right = columnX.get(column(source))! + width / 2
        const x = channelX.get(`${column(source)}:${bus}`)!
        const from = graph.node(source).y
        const to = graph.node(target).y
        routes.set(id, [{x: right, y: from}, {x, y: from}, {x, y: to}, {x: right, y: to}])
    })

    return {positions, routes}
}

/**
 * dagre puts a trunk slot wherever its crossing reduction left room, often at the top or the bottom of a column, so a
 * trunk can wrap the whole graph. Picks one clear row per column the trunk crosses, the rows that keep the trunk and
 * its branches shortest, widest trunk first.
 */
function placeTrunks(
    graph: dagre.graphlib.Graph,
    lanes: Map<string, {stops: string[]; bus: string}>,
    height: number,
): void {
    const trunks = new Map<string, {nears: Set<string>; slots: string[]; branches: Map<number, number[]>}>()
    lanes.forEach(({stops, bus}) => {
        const slots = stops.slice(1, -1)
        if (!slots.length) {
            return
        }
        const trunk = trunks.get(bus) ?? {nears: new Set<string>(), slots: [], branches: new Map<number, number[]>()}
        trunk.nears.add(stops[0])
        if (slots.length > trunk.slots.length) {
            trunk.slots = slots
        }
        const hop = slots.length - 1
        trunk.branches.set(hop, [...(trunk.branches.get(hop) ?? []), graph.node(stops[stops.length - 1]).y])
        trunks.set(bus, trunk)
    })

    const cards = graph.nodes().filter((id) => !id.startsWith(TRUNK_PREFIX) && !id.startsWith(GROUP_PREFIX)).map((id) => graph.node(id))
    const top = Math.min(...cards.map(({y}) => y)) - height
    const bottom = Math.max(...cards.map(({y}) => y)) + height
    const placed: {x: number; y: number}[] = []
    const clear = (x: number, y: number): boolean =>
        cards.every((card) => card.x !== x || Math.abs(card.y - y) >= height / 2 + TRUNK_SIZE.height)
        && placed.every((slot) => slot.x !== x || Math.abs(slot.y - y) >= TRUNK_SIZE.height)
    const outside = (y: number): number => Math.max(0, top + height - y, y - bottom + height)

    const rows: number[] = []
    for (let y = top; y <= bottom; y += TRUNK_SIZE.height / 2) {
        rows.push(y)
    }

    ;[...trunks.values()]
        .sort((first, second) => second.slots.length - first.slots.length)
        .forEach(({nears, slots, branches}) => {
            const xs = slots.map((slot) => graph.node(slot).x)
            const candidates = xs.map((x) => rows.filter((y) => clear(x, y)))
            if (candidates.some((column) => !column.length)) {
                return
            }
            const stay = (column: number, y: number): number =>
                (branches.get(column) ?? []).reduce((sum, target) => sum + Math.abs(target - y), 0) + 4 * outside(y)

            // A turn costs as much as a short run, so the trunk changes row only when that saves real length.
            const move = (before: number, after: number): number => (before === after ? 0 : Math.abs(before - after) + TURN_COST)

            let costs = candidates[0].map((y) => [...nears].reduce((sum, near) => sum + move(graph.node(near).y, y), 0) + stay(0, y))
            const from: number[][] = []
            for (let column = 1; column < slots.length; column++) {
                const previous = candidates[column - 1]
                const step = candidates[column].map((y) => {
                    let best = 0
                    previous.forEach((before, index) => {
                        if (costs[index] + move(before, y) < costs[best] + move(previous[best], y)) {
                            best = index
                        }
                    })
                    return {best, cost: costs[best] + move(previous[best], y) + stay(column, y)}
                })
                from.push(step.map(({best}) => best))
                costs = step.map(({cost}) => cost)
            }

            let index = costs.indexOf(Math.min(...costs))
            for (let column = slots.length - 1; column >= 0; column--) {
                const y = candidates[column][index]
                graph.node(slots[column]).y = y
                placed.push({x: xs[column], y})
                if (column > 0) {
                    index = from[column - 1][index]
                }
            }
        })
}

/** Drops every point that does not turn the path: a repeat, or one in line with its neighbours. */
function withoutStraightRuns(points: Point[]): Point[] {
    const distinct = points.filter((point, index) => index === 0 || point.x !== points[index - 1].x || point.y !== points[index - 1].y)
    return distinct.filter((point, index) => {
        const before = distinct[index - 1]
        const after = distinct[index + 1]
        return !before || !after || !((before.x === point.x && point.x === after.x) || (before.y === point.y && point.y === after.y))
    })
}

/** An orthogonal path through the points, its corners rounded. */
export function routedPath(points: Point[]): string {
    if (!points.length) {
        return ""
    }
    const radius = 8
    const path = [`M ${points[0].x} ${points[0].y}`]
    points.slice(1, -1).forEach((corner, index) => {
        const before = points[index]
        const after = points[index + 2]
        const inbound = Math.min(radius, Math.hypot(corner.x - before.x, corner.y - before.y) / 2)
        const outbound = Math.min(radius, Math.hypot(after.x - corner.x, after.y - corner.y) / 2)
        const toward = (from: Point, length: number): Point => {
            const distance = Math.hypot(from.x - corner.x, from.y - corner.y) || 1
            return {x: corner.x + ((from.x - corner.x) * length) / distance, y: corner.y + ((from.y - corner.y) * length) / distance}
        }
        const enter = toward(before, inbound)
        const leave = toward(after, outbound)
        path.push(`L ${enter.x} ${enter.y}`, `Q ${corner.x} ${corner.y} ${leave.x} ${leave.y}`)
    })
    const last = points[points.length - 1]
    path.push(`L ${last.x} ${last.y}`)
    return path.join(" ")
}
