import {describe, expect, it} from "vitest"
import {ASSET, FLOW, nodesOf, edgesOf} from "./types"
import type {Element} from "./types"
import {defaultShownStatuses, statusOptions, withShownStatuses} from "./lifecycleFilter"

const asset = (id: string, status?: string, retired = false): Element => ({
    data: {id, type: "NODE", flow: id, metadata: {subtype: ASSET, lifecycle: status ? {status, label: status.toUpperCase(), retired} : undefined}},
})
const flow = (id: string): Element => ({data: {id, type: "NODE", flow: id, namespace: "company", metadata: {subtype: FLOW}}})
const edge = (source: string, target: string): Element => ({data: {id: `${source}-${target}`, type: "EDGE", source, target}})

const GRAPH: Element[] = [
    asset("vm", "active"),
    asset("old-vm", "destroyed", true),
    asset("older-vm", "destroyed", true),
    asset("db", "pending"),
    asset("notes"),
    flow("deploy"),
    flow("old-deploy"),
    edge("deploy", "vm"),
    edge("old-deploy", "old-vm"),
    edge("vm", "old-vm"),
    edge("vm", "db"),
]

describe("lifecycleFilter", () => {
    it("lists each status of the graph's assets once, most common first, and shows every one whose resources still exist", () => {
        const options = statusOptions(GRAPH)

        expect(options.map(({status, count}) => [status, count])).toEqual([["destroyed", 2], ["active", 1], ["pending", 1]])
        expect(defaultShownStatuses(options)).toEqual(["active", "pending"])
    })

    it("hides the assets of a status not shown, their edges, and the nodes left with no neighbour, but keeps assets without a status", () => {
        const shown = withShownStatuses(GRAPH, ["active", "pending"])

        expect(nodesOf(shown).map((node) => node.id)).toEqual(["vm", "db", "notes", "deploy"])
        expect(edgesOf(shown).map((link) => link.id)).toEqual(["deploy-vm", "vm-db"])
    })

    it("keeps the node the graph is about even when its status is not shown", () => {
        expect(nodesOf(withShownStatuses(GRAPH, ["active"], "old-vm")).map((node) => node.id)).toContain("old-vm")
    })

    it("hides nothing when no status filter applies", () => {
        expect(withShownStatuses(GRAPH, null)).toBe(GRAPH)
    })
})
