/**
 * A raw YAML source body also declares an `application/json` variant, which a generator sends it as (#340).
 * For string-schema YAML bodies, drop the JSON variant and put the YAML one first.
 */
// A spec advertises `application/yaml` since the backend Micronaut migration and `application/x-yaml`
// before it; match both, emit the one every Kestra server and every other SDK accepts (client-sdk #444).
const YAML_MEDIA_TYPES = ["application/x-yaml", "application/yaml"] as const
const CANONICAL_YAML_MEDIA_TYPE = "application/x-yaml"
const JSON_MEDIA_TYPE = "application/json"
const MULTIPART_MEDIA_TYPE = "multipart/form-data"
const EVENT_STREAM_MEDIA_TYPE = "text/event-stream"

function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === "object" && value !== null
}

function isPlainString(schema: unknown): boolean {
    return isRecord(schema) && schema.type === "string" && schema.format !== "binary"
}

export function fixYamlSourceRequestBodyContentType(_method: string, _path: string, operation: unknown): void {
    if (!isRecord(operation) || !isRecord(operation.requestBody)) return
    const requestBody = operation.requestBody
    const content = requestBody.content
    if (!isRecord(content)) return

    const schemaOf = (mediaType: string) => {
        const media = content[mediaType]
        return isRecord(media) ? media.schema : undefined
    }
    const declaredYamlMediaType = YAML_MEDIA_TYPES.find((mediaType) => isPlainString(schemaOf(mediaType)))
    if (!declaredYamlMediaType) return

    const yamlBody = content[declaredYamlMediaType]
    if (isPlainString(schemaOf(JSON_MEDIA_TYPE))) delete content[JSON_MEDIA_TYPE]
    for (const mediaType of YAML_MEDIA_TYPES) delete content[mediaType]

    requestBody.content = {[CANONICAL_YAML_MEDIA_TYPE]: yamlBody, ...content}
}

/** A string body that also declares a multipart variant loses its content type in the generated call: keep the string one. */
export function dropMultipartVariantOfStringBody(_method: string, _path: string, operation: unknown): void {
    if (!isRecord(operation) || !isRecord(operation.requestBody) || !isRecord(operation.requestBody.content)) return
    const content = operation.requestBody.content
    const [first] = Object.values(content)
    if (Object.keys(content).length > 1 && isRecord(first) && isPlainString(first.schema)) delete content[MULTIPART_MEDIA_TYPE]
}

/**
 * Makes a required `filters` (QueryFilter[]) query parameter optional and nullable, so a caller can omit an empty one.
 * Mirrors what the published client-sdk has always exposed.
 */
export function normalizeQueryFilterParams(_method: string, _path: string, operation: unknown): void {
    if (!isRecord(operation) || !Array.isArray(operation.parameters)) return

    for (const param of operation.parameters) {
        if (!isRecord(param) || param.in !== "query") continue
        const schema = param.schema
        if (!isRecord(schema) || schema.type !== "array") continue
        if (!isRecord(schema.items) || typeof schema.items.$ref !== "string" || !schema.items.$ref.endsWith("/QueryFilter")) continue

        if (param.required === true && !schema.nullable) {
            delete param.required
            schema.nullable = true
        }
    }
}

/**
 * Widen `QueryFilter.value` from `type: object` (which generators turn into `{ [key: string]:
 * unknown }`) to an empty schema, so it maps to `unknown`. The value carries strings, numbers,
 * booleans, or arrays depending on the operator, so `unknown` is the accurate shape and lets callers
 * assign a scalar/array directly. Mirrors the client-sdk customizer's `widenQueryFilterValue`.
 */
export function widenQueryFilterValue(schema: unknown): void {
    if (isRecord(schema) && isRecord(schema.properties) && schema.properties.value) {
        schema.properties.value = {}
    }
}

/**
 * Replace a flow-like schema's `labels` property with an array of `Label` refs.
 *
 * The backend serializes `labels` as a map (`{ [key]: object }` → `MapObjectObject`) in the raw
 * spec, but the UI (and the client-sdk consumers) treat labels as a `Label[]`. Mirrors the client-sdk
 * customizer's `replaceFlowLabelsSpec`. Handles the property both directly and inside allOf/anyOf/oneOf
 * composition blocks.
 */
export function replaceFlowLabels(schema: unknown): void {
    if (!isRecord(schema)) return

    const labelsAsArray = () => ({type: "array", items: {$ref: "#/components/schemas/Label"}})

    if (isRecord(schema.properties) && schema.properties.labels) {
        schema.properties.labels = labelsAsArray()
    }
    for (const composition of ["allOf", "anyOf", "oneOf"] as const) {
        const parts = schema[composition]
        if (Array.isArray(parts)) {
            for (const part of parts) {
                if (isRecord(part) && isRecord(part.properties) && part.properties.labels) {
                    part.properties.labels = labelsAsArray()
                }
            }
        }
    }
}

/**
 * Unwraps a `text/event-stream` response declared as an array of events to the event schema itself.
 * Micronaut 4.10.18 renders a `Publisher<Event<T>>` as an array, a shape a stream never yields.
 */
export function unwrapEventStreamArrayResponses(_method: string, _path: string, operation: unknown): void {
    if (!isRecord(operation) || !isRecord(operation.responses)) return

    for (const response of Object.values(operation.responses)) {
        if (!isRecord(response) || !isRecord(response.content)) continue
        const media = response.content[EVENT_STREAM_MEDIA_TYPE]
        if (!isRecord(media) || !isRecord(media.schema)) continue
        const schema = media.schema
        if (schema.type === "array" && isRecord(schema.items)) {
            media.schema = schema.items
        }
    }
}

const HTTP_METHODS = ["get", "put", "post", "delete", "options", "head", "patch", "trace"] as const

/** Types each SSE event as the `{id, event, data}` envelope the runtime yields, with `data` from the declared `Event<T>`. */
export function typeEventStreamEnvelope(operation: unknown, schemas: Record<string, unknown>): void {
    if (!isRecord(operation) || !isRecord(operation.responses)) return
    for (const response of Object.values(operation.responses)) {
        if (!isRecord(response) || !isRecord(response.content)) continue
        const media = response.content[EVENT_STREAM_MEDIA_TYPE]
        if (!isRecord(media) || !isRecord(media.schema) || typeof media.schema.$ref !== "string") continue
        const event = schemas[media.schema.$ref.split("/").pop() ?? ""]
        if (!isRecord(event) || !isRecord(event.properties) || !event.properties.data) continue
        media.schema = {
            type: "object",
            required: ["data"],
            properties: {id: {type: "string"}, event: {type: "string"}, data: event.properties.data},
        }
    }
}

/** A header is sent or absent, never null, and Orval's fetch runtime rejects the nullable type it generates otherwise. */
export function dropNullableHeaders(operation: unknown): void {
    if (!isRecord(operation) || !Array.isArray(operation.parameters)) return
    for (const parameter of operation.parameters) {
        if (!isRecord(parameter) || parameter.in !== "header" || !isRecord(parameter.schema)) continue
        delete parameter.schema.nullable
        if (Array.isArray(parameter.schema.type)) parameter.schema.type = parameter.schema.type.find((type) => type !== "null")
    }
}

/** A request body declared without `content` describes no body at all, and fails OpenAPI validation. */
export function dropContentlessRequestBody(operation: unknown): void {
    if (!isRecord(operation) || !isRecord(operation.requestBody)) return
    if (!("$ref" in operation.requestBody) && !isRecord(operation.requestBody.content)) delete operation.requestBody
}

/** A multipart part whose schema is a plain string is text, whatever binary `encoding` the spec declares for it. */
export function dropBinaryEncodingOfTextParts(operation: unknown): void {
    if (!isRecord(operation) || !isRecord(operation.requestBody) || !isRecord(operation.requestBody.content)) return
    const media = operation.requestBody.content["multipart/form-data"]
    if (!isRecord(media) || !isRecord(media.encoding) || !isRecord(media.schema) || !isRecord(media.schema.properties)) return
    for (const [name, property] of Object.entries(media.schema.properties)) {
        if (isRecord(property) && property.type === "string" && property.format === undefined) delete media.encoding[name]
    }
}

/** `KVEntry` to `KvEntry`: the casing the published type names already have. */
export function contractTypeName(name: string): string {
    return name.replace(/([A-Z])([A-Z]+)(?=[A-Z][a-z]|[^a-zA-Z]|$)/g, (_, first: string, rest: string) => first + rest.toLowerCase())
}

/** Renames component schemas, and every `$ref` to them, to their contract name. */
export function renameSchemas(document: unknown): void {
    if (!isRecord(document) || !isRecord(document.components) || !isRecord(document.components.schemas)) return
    const schemas = document.components.schemas
    const prefix = "#/components/schemas/"
    const renamed = new Map(Object.keys(schemas).map((name) => [`${prefix}${name}`, `${prefix}${contractTypeName(name)}`]))
    const visit = (node: unknown): void => {
        if (!isRecord(node)) return
        if (typeof node.$ref === "string") node.$ref = renamed.get(node.$ref) ?? node.$ref
        if (isRecord(node.mapping)) for (const [key, ref] of Object.entries(node.mapping)) node.mapping[key] = renamed.get(String(ref)) ?? ref
        Object.values(node).forEach(visit)
    }
    visit(document)
    document.components.schemas = Object.fromEntries(Object.entries(schemas).map(([name, schema]) => [contractTypeName(name), schema]))
}

/** The tag an operation is filed under: words split so the file is `worker-queues`, and `Admin` for a numbered operationId. */
export function contractTag(operation: unknown): void {
    if (!isRecord(operation)) return
    const tag = (Array.isArray(operation.tags) ? String(operation.tags[0] ?? "") : "") || "default"
    const spaced = tag.replace(/([a-z])([A-Z])/g, "$1 $2")
    // Micronaut numbers an operationId two controllers share (`get_1`), and the contract publishes it from `<tag>-admin`.
    operation.tags = [/_\d+$/.test(String(operation.operationId)) ? `${spaced} Admin` : spaced]
}

/** Every in-memory change a Kestra spec needs before Orval reads it. `customize` runs first, on the raw document. */
export function transformKestraSpec<Spec>(spec: Spec, customize?: (document: Record<string, unknown>) => void): Spec {
    if (!isRecord(spec)) return spec
    customize?.(spec)
    const schemas = isRecord(spec.components) && isRecord(spec.components.schemas) ? spec.components.schemas : {}
    for (const [route, item] of Object.entries(isRecord(spec.paths) ? spec.paths : {})) {
        if (!isRecord(item)) continue
        for (const method of HTTP_METHODS) {
            const operation = item[method]
            if (!isRecord(operation)) continue
            fixYamlSourceRequestBodyContentType(method, route, operation)
            dropMultipartVariantOfStringBody(method, route, operation)
            normalizeQueryFilterParams(method, route, operation)
            unwrapEventStreamArrayResponses(method, route, operation)
            typeEventStreamEnvelope(operation, schemas)
            dropNullableHeaders(operation)
            dropContentlessRequestBody(operation)
            dropBinaryEncodingOfTextParts(operation)
            contractTag(operation)
        }
    }
    widenQueryFilterValue(schemas.QueryFilter)
    for (const name of ["Flow", "AbstractFlow", "FlowWithSource"]) replaceFlowLabels(schemas[name])
    renameSchemas(spec)
    return spec
}
