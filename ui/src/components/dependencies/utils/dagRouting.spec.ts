import {describe, expect, it} from "vitest"
import {routeDag} from "./dagRouting"
import type {DagRouting, Point, RoutedEdgeInput} from "./dagRouting"
import {drawnElements} from "./relationKind"
import {edgesOf, EDGE} from "./types"

const CARD = {width: 240, height: 64}

/** The asset graph of a Cloud SQL database provisioned by Terraform and filled by dbt, as the gpdemo demo tenant serves it. */
const CLOUD_SQL = [
    "pg:analytics.marts.orders PART_OF pg:analytics",
    "pg:analytics.marts.revenue PART_OF pg:analytics",
    "destroy_gpdemo PRODUCES pg:analytics",
    "pg:analytics.marts.customers PART_OF pg:analytics",
    "deploy_gpdemo PRODUCES pg:analytics",
    "pg:analytics PART_OF tf:google_sql_database.analytics",
    "destroy_gpdemo PRODUCES tf:google_sql_database_instance.pg",
    "deploy_gpdemo PRODUCES gpdemo-11192345",
    "destroy_gpdemo PRODUCES tf:google_sql_user.dbt",
    "destroy_gpdemo PRODUCES tf:google_sql_database.analytics",
    "destroy_gpdemo PRODUCES gpdemo-11192345",
    "deploy_gpdemo PRODUCES tf:google_compute_firewall.ssh",
    "deploy_gpdemo PRODUCES tf:google_compute_instance.app",
    "deploy_gpdemo PRODUCES tf:google_compute_network.net",
    "destroy_gpdemo PRODUCES tf:google_compute_network.net",
    "deploy_gpdemo PRODUCES tf:google_sql_database.analytics",
    "destroy_gpdemo PRODUCES tf:google_compute_firewall.ssh",
    "destroy_gpdemo PRODUCES tf:google_compute_instance.app",
    "deploy_gpdemo PRODUCES tf:google_compute_subnetwork.subnet",
    "deploy_gpdemo PRODUCES tf:google_sql_database_instance.pg",
    "deploy_gpdemo PRODUCES tf:google_sql_user.dbt",
    "destroy_gpdemo PRODUCES tf:google_compute_subnetwork.subnet",
    "configure_gpdemo PRODUCES tf:google_compute_instance.app",
    "tf:google_compute_firewall.ssh DEPENDS_ON tf:google_compute_network.net",
    "tf:google_compute_instance.app DEPENDS_ON tf:google_compute_network.net",
    "tf:google_compute_instance.app DEPENDS_ON tf:google_compute_subnetwork.subnet",
    "tf:google_compute_firewall.ssh PART_OF gpdemo-11192345",
    "tf:google_compute_instance.app PART_OF gpdemo-11192345",
    "tf:google_sql_database.analytics PART_OF gpdemo-11192345",
    "tf:google_sql_database_instance.pg PART_OF gpdemo-11192345",
    "tf:google_sql_user.dbt DEPENDS_ON tf:google_sql_database_instance.pg",
    "tf:google_compute_subnetwork.subnet DEPENDS_ON tf:google_compute_network.net",
    "tf:google_sql_database.analytics DEPENDS_ON tf:google_sql_database_instance.pg",
    "tf:google_sql_user.dbt PART_OF gpdemo-11192345",
    "tf:google_compute_network.net PART_OF gpdemo-11192345",
    "tf:google_compute_subnetwork.subnet PART_OF gpdemo-11192345"].map((line): RoutedEdgeInput => {
    const [source, kind, target] = line.split(" ")
    return {id: line, source, target, kind}
})
const FLOWS = ["configure_gpdemo", "deploy_gpdemo", "destroy_gpdemo"]

/** The asset graph of a dbt project building three tables in that database, as the gpdemo demo tenant serves it. */
const DBT_FLOW = "gpdemo_company.data_dbt_carts"
const DBT = [
    `${DBT_FLOW} PRODUCES dbt:company.data:carts`,
    "dbt:company.data:carts RELATED pg:analytics.marts.customers",
    "dbt:company.data:carts RELATED pg:analytics.marts.orders",
    "dbt:company.data:carts RELATED pg:analytics.marts.revenue",
    `pg:analytics.marts.customers CONSUMED_BY ${DBT_FLOW}`,
    `pg:analytics.marts.orders CONSUMED_BY ${DBT_FLOW}`,
    `${DBT_FLOW} PRODUCES pg:analytics.marts.customers`,
    `${DBT_FLOW} PRODUCES pg:analytics.marts.orders`,
    `${DBT_FLOW} PRODUCES pg:analytics.marts.revenue`,
    "pg:analytics.marts.customers UPSTREAM_OF pg:analytics.marts.revenue",
    "pg:analytics.marts.orders UPSTREAM_OF pg:analytics.marts.revenue",
    "pg:analytics.marts.orders PART_OF pg:analytics",
    "pg:analytics.marts.revenue PART_OF pg:analytics",
    "pg:analytics.marts.customers PART_OF pg:analytics",
].map((line): RoutedEdgeInput => {
    const [source, kind, target] = line.split(" ")
    return {id: line, source, target, kind}
})

// The fixtures hold relations as stored; the canvas routes them as drawn.
const route = (stored: RoutedEdgeInput[], flows: string[] = []): DagRouting => {
    const edges = edgesOf(drawnElements(stored.map((edge) => ({data: {...edge, type: EDGE}}))))
    const ids = [...new Set(edges.flatMap(({source, target}) => [source, target]))]
    return routeDag(ids, edges, {
        ...CARD,
        columnGap: CARD.width + 48,
        rowGap: CARD.height + 32,
        ownColumn: (id) => flows.includes(id),
    })
}

/** Each segment of each route that enters a card it does not start or end on, as `edge @ card`. */
const throughCards = ({positions, routes}: DagRouting): string[] => {
    const inside = (from: Point, to: Point, card: Point): boolean => {
        const [left, right, top, bottom] = [card.x - CARD.width / 2, card.x + CARD.width / 2, card.y - CARD.height / 2, card.y + CARD.height / 2]
        return Math.min(from.x, to.x) < right && Math.max(from.x, to.x) > left
            && Math.min(from.y, to.y) < bottom && Math.max(from.y, to.y) > top
    }
    return [...routes].flatMap(([id, points]) => [...positions]
        .filter(([, card]) => points.slice(1).some((to, index) => inside(points[index], to, card)))
        .map(([card]) => `${id} @ ${card}`))
}

const column = (routing: DagRouting, id: string): number => routing.positions.get(id)!.x

describe("routeDag", () => {
    it("should route no edge through a card", () => {
        const routing = route(CLOUD_SQL, FLOWS)

        expect(routing.routes.size).toBe(CLOUD_SQL.length)
        expect(throughCards(routing)).toEqual([])
    })

    it("should route an edge between two cards of one column around the card between them", () => {
        const edges: RoutedEdgeInput[] = [
            {id: "load", source: "flow", target: "project", kind: "PRODUCES"},
            ...["customers", "orders", "revenue"].map((table) => ({id: `writes ${table}`, source: "flow", target: table, kind: "PRODUCES"})),
            ...["customers", "orders", "revenue"].map((table) => ({id: `holds ${table}`, source: "project", target: table, kind: "RELATED"})),
        ]
        const routing = route(edges, ["flow"])

        expect(column(routing, "project")).toBe(column(routing, "orders"))
        expect(routing.routes.size).toBe(edges.length)
        expect(throughCards(routing)).toEqual([])
    })

    it("should lead with the container and the dependency, then what they hold or serve", () => {
        const routing = route(CLOUD_SQL, FLOWS)

        expect(column(routing, "gpdemo-11192345")).toBeLessThan(column(routing, "tf:google_compute_network.net"))
        expect(column(routing, "tf:google_compute_network.net")).toBeLessThan(column(routing, "tf:google_compute_subnetwork.subnet"))
        expect(column(routing, "tf:google_compute_subnetwork.subnet")).toBeLessThan(column(routing, "tf:google_compute_instance.app"))
        expect(column(routing, "tf:google_sql_database.analytics")).toBeLessThan(column(routing, "pg:analytics"))
        expect(column(routing, "pg:analytics")).toBeLessThan(column(routing, "pg:analytics.marts.orders"))
    })

    it("should run the edges of one kind leaving one card along a single trunk", () => {
        const routing = route(CLOUD_SQL, FLOWS)
        const crossing = column(routing, "gpdemo-11192345")
        const rows = CLOUD_SQL
            .filter(({source}) => source === "deploy_gpdemo")
            .map(({id}) => routing.routes.get(id)!)
            .flatMap((points) => points.slice(1)
                .filter((to, index) => points[index].x < crossing && to.x > crossing)
                .map((to) => to.y))

        expect(rows.length).toBeGreaterThan(1)
        expect(new Set(rows).size).toBe(1)
    })

    it("should keep the members of one group next to each other in a column", () => {
        const tables = ["a1", "b1", "a2", "b2", "a3", "b3"]
        const edges: RoutedEdgeInput[] = tables.map((table) => ({id: table, source: "flow", target: table, kind: "PRODUCES"}))
        const ids = ["flow", ...tables]
        const {positions} = routeDag(ids, edges, {
            ...CARD,
            columnGap: CARD.width + 48,
            rowGap: CARD.height + 32,
            priority: (id) => (id.startsWith("b") ? 1 : 0),
        })
        const order = [...tables].sort((first, second) => positions.get(first)!.y - positions.get(second)!.y).map((id) => id[0]).join("")

        expect(["aaabbb", "bbbaaa"]).toContain(order)
    })

    it("should let a flow writing some of the assets another flow writes join that flow's trunk", () => {
        const edges = CLOUD_SQL.filter(({source, target}) => source !== "destroy_gpdemo" || target !== "tf:google_sql_user.dbt")
        const routing = route(edges, FLOWS)
        const crossing = column(routing, "gpdemo-11192345")
        const rows = edges
            .filter(({source}) => source === "deploy_gpdemo" || source === "destroy_gpdemo")
            .map(({id}) => routing.routes.get(id)!)
            .flatMap((points) => points.slice(1)
                .filter((to, index) => points[index].x < crossing && to.x > crossing)
                .map((to) => to.y))

        expect(new Set(rows).size).toBe(1)
    })

    it("should keep every edge within the rows the cards span instead of wrapping around the graph", () => {
        const wrapping = [route(CLOUD_SQL, FLOWS), route(DBT, [DBT_FLOW])].flatMap(({positions, routes}) => {
            const rows = [...positions.values()].map(({y}) => y)
            const [top, bottom] = [Math.min(...rows) - CARD.height / 2, Math.max(...rows) + CARD.height / 2]
            return [...routes].filter(([, points]) => points.some(({y}) => y < top || y > bottom)).map(([id]) => id)
        })

        expect(wrapping).toEqual([])
    })
})
