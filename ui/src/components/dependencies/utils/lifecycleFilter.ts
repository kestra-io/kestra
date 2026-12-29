import {ASSET, EDGE, NODE, edgesOf, nodesOf} from "./types"
import type {AssetLifecycle, Element, Node} from "./types"

export type StatusOption = {status: string; label: string; retired: boolean; count: number};

const lifecycleOf = (node: Node): AssetLifecycle | undefined =>
    node.metadata.subtype === ASSET ? node.metadata.lifecycle : undefined

/** The statuses of the graph's assets, most common first. */
export function statusOptions(elements: Element[]): StatusOption[] {
    const options = new Map<string, StatusOption>()
    nodesOf(elements).forEach((node) => {
        const lifecycle = lifecycleOf(node)
        if (!lifecycle?.status) return
        const option = options.get(lifecycle.status) ?? {status: lifecycle.status, label: lifecycle.label, retired: Boolean(lifecycle.retired), count: 0}
        option.count++
        options.set(lifecycle.status, option)
    })
    return [...options.values()].sort((a, b) => b.count - a.count)
}

/** Every status whose resources still exist. */
export const defaultShownStatuses = (options: StatusOption[]): string[] =>
    options.filter((option) => !option.retired).map((option) => option.status)

/**
 * The elements left once the assets of a status not shown are hidden, with their edges. A flow or other node
 * whose every neighbour was hidden goes too, and `keptID`, the node the graph is about, always stays.
 */
export function withShownStatuses(elements: Element[], shown: string[] | null, keptID?: string): Element[] {
    if (shown === null) return elements

    const shownSet = new Set(shown)
    const hidden = new Set(nodesOf(elements)
        .filter((node) => node.id !== keptID)
        .filter((node) => {
            const status = lifecycleOf(node)?.status
            return status !== undefined && !shownSet.has(status)
        })
        .map((node) => node.id))
    if (!hidden.size) return elements

    const neighbours = new Map<string, string[]>()
    const link = (from: string, to: string): void => {
        const list = neighbours.get(from)
        if (list) list.push(to)
        else neighbours.set(from, [to])
    }
    edgesOf(elements).forEach((edge) => {
        link(edge.source, edge.target)
        link(edge.target, edge.source)
    })
    nodesOf(elements)
        .filter((node) => node.id !== keptID && lifecycleOf(node)?.status === undefined)
        .filter((node) => (neighbours.get(node.id) ?? []).length > 0 && neighbours.get(node.id)!.every((id) => hidden.has(id)))
        .forEach((node) => hidden.add(node.id))

    return elements.filter(({data}) =>
        data.type === NODE ? !hidden.has(data.id) : data.type !== EDGE || (!hidden.has(data.source) && !hidden.has(data.target)))
}
