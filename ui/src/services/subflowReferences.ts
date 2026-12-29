import {isMap, isScalar, parseDocument, Scalar, visit, type Node, type YAMLMap} from "yaml"

const SUBFLOW_TASK_TYPES = new Set<string>([
    "io.kestra.plugin.core.flow.Subflow",
    "io.kestra.plugin.core.flow.ForEachItem",
    "io.kestra.core.tasks.flows.Subflow",
    "io.kestra.core.tasks.flows.ForEachItem",
])

export function isSubflowTaskType(type: string | undefined): boolean {
    return type !== undefined && SUBFLOW_TASK_TYPES.has(type)
}

const NAMESPACE_PATTERN = /^[a-z0-9][a-z0-9_-]*(\.[a-z0-9_-]+)*$/
const FLOW_ID_PATTERN = /^[a-zA-Z0-9][a-zA-Z0-9._-]*$/
const REVISION_PATTERN = /^[1-9][0-9]*$/
const NAMESPACE_MAX_LENGTH = 150
const FLOW_ID_MAX_LENGTH = 100

export function isValidNamespace(value: unknown): value is string {
    return typeof value === "string" && value.length <= NAMESPACE_MAX_LENGTH && NAMESPACE_PATTERN.test(value)
}

export function isValidFlowId(value: unknown): value is string {
    return typeof value === "string"
        && value.length <= FLOW_ID_MAX_LENGTH
        && FLOW_ID_PATTERN.test(value)
        && !value.includes("..")
}

export function parseRevision(value: unknown): number | undefined {
    const revision = typeof value === "string" && REVISION_PATTERN.test(value) ? Number(value) : value
    return typeof revision === "number" && Number.isSafeInteger(revision) && revision > 0 ? revision : undefined
}

export interface SubflowReference {
    namespace: string
    flowId: string
    revision?: number
}

export function toSubflowReference(value: {namespace: unknown; flowId: unknown; revision?: unknown}): SubflowReference | undefined {
    if (!isValidNamespace(value.namespace) || !isValidFlowId(value.flowId)) {
        return undefined
    }
    const revision = parseRevision(value.revision)
    return revision === undefined
        ? {namespace: value.namespace, flowId: value.flowId}
        : {namespace: value.namespace, flowId: value.flowId, revision}
}

export interface SubflowLink {
    range: [number, number]
    target: SubflowReference
}

function scalarString(node: unknown): string | undefined {
    return isScalar(node) && typeof node.value === "string" ? node.value : undefined
}

function isTemplated(value: string): boolean {
    return /\{\{|\{%/.test(value)
}

function valueRange(node: unknown): [number, number] | undefined {
    if (!isScalar(node) || !node.range) {
        return undefined
    }
    let [start, end] = [node.range[0], node.range[1]]
    if (node.type === Scalar.QUOTE_DOUBLE || node.type === Scalar.QUOTE_SINGLE) {
        start += 1
        end -= 1
    }
    return [start, end]
}

export function resolveSubflowLinks(source: string): SubflowLink[] {
    const links: SubflowLink[] = []

    let document
    try {
        document = parseDocument(source)
    } catch {
        return links
    }

    if (!document?.contents) {
        return links
    }

    const parentNamespace = isMap(document.contents)
        ? scalarString(document.contents.get("namespace", true))
        : undefined

    visit(document, {
        Map(_key, node: YAMLMap) {
            const type = scalarString(node.get("type", true) as Node)
            if (type === undefined || !SUBFLOW_TASK_TYPES.has(type)) {
                return
            }

            const flowIdNode = node.get("flowId", true) as Node
            const namespaceValue = scalarString(node.get("namespace", true) as Node)
            const flowId = scalarString(flowIdNode)

            if (!namespaceValue || !flowId) {
                return
            }

            // Resolve only the flow.namespace expression.
            // Other dynamic namespace expressions remain unsupported.
            const namespace = /^\{\{\s*flow\.namespace\s*\}\}$/.test(namespaceValue)
                ? parentNamespace
                : namespaceValue

            if (!namespace || isTemplated(namespace) || isTemplated(flowId)) {
                return
            }

            const revisionNode = node.get("revision", true)
            if (revisionNode !== undefined && !isScalar(revisionNode)) {
                return
            }
            const revisionSource = isScalar(revisionNode) && revisionNode.value !== null ? revisionNode.source : undefined
            const hasLiteralRevision = revisionSource !== undefined && !isTemplated(revisionSource)
            if (hasLiteralRevision && parseRevision(revisionSource) === undefined) {
                return
            }
            const target = toSubflowReference({namespace, flowId, revision: hasLiteralRevision ? revisionSource : undefined})
            const flowIdRange = valueRange(flowIdNode)
            if (target && flowIdRange) {
                links.push({range: flowIdRange, target})
            }
        },
    })

    return links
}
