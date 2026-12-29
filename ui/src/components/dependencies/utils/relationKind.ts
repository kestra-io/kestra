import {EDGE} from "./types"
import type {Element} from "./types"

const KIND_TOKENS: Record<string, string> = {
    PRODUCES:    "--ks-dependencies-edge-produces",
    CONSUMED_BY: "--ks-dependencies-edge-consumed-by",
    UPSTREAM_OF: "--ks-dependencies-edge-upstream-of",
    PART_OF:     "--ks-dependencies-edge-part-of",
    RELATED:     "--ks-dependencies-edge-related",
    DEPENDS_ON:  "--ks-dependencies-edge-depends-on",
}

/** The relation kinds that reach the dependency graph today; order also drives the legend. */
export const RELATION_KINDS: string[] = Object.keys(KIND_TOKENS)

export const edgeKindToken = (kind?: string): string | undefined => (kind ? KIND_TOKENS[kind] : undefined)

/** PART_OF, RELATED and DEPENDS_ON join two assets without describing a data-flow step, so a DAG rank walk must skip them. */
const NON_LINEAGE_KINDS = new Set(["PART_OF", "RELATED", "DEPENDS_ON"])

/** True for a lineage edge or a kindless one (Flow/Namespace/Execution views never carry a kind). */
export const isLineageEdge = (kind?: string): boolean => !kind || !NON_LINEAGE_KINDS.has(kind)

const PARENT_FIRST_KINDS = new Set(["PART_OF", "DEPENDS_ON"])

/** Both views draw PART_OF and DEPENDS_ON from the container or dependency to what it holds or serves, against their stored direction, so every arrow reads parent to child. */
export const drawnElements = (elements: Element[]): Element[] => elements.map((element) => {
    const {data} = element
    return data.type === EDGE && data.kind && PARENT_FIRST_KINDS.has(data.kind)
        ? {data: {...data, source: data.target, target: data.source}}
        : element
})
