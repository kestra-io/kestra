import * as path from "path"
import {fileURLToPath} from "url"
import {defineConfig} from "orval"
import {kestraContractClient} from "./orval-contract"
import {fixYamlSourceRequestBodyContentType, normalizeQueryFilterParams, replaceFlowLabels, unwrapEventStreamArrayResponses, widenQueryFilterValue} from "../hey-api-plugin/src/patch"

const __dirname = path.dirname(fileURLToPath(import.meta.url))

const HTTP_METHODS = ["get", "put", "post", "delete", "options", "head", "patch", "trace"]

type Json = Record<string, unknown>

/** Types an SSE event as its `data` payload, which is all the generated stream yields, not as the `Event<T>` envelope. */
function unwrapEventEnvelope(operation: Json, schemas: Record<string, unknown>): void {
    for (const response of Object.values((operation.responses ?? {}) as Record<string, {content?: Record<string, {schema?: {$ref?: string}}>}>)) {
        const media = response.content?.["text/event-stream"]
        const envelope = schemas[media?.schema?.$ref?.split("/").pop() ?? ""] as {properties?: {data?: {$ref?: string}}} | undefined
        if (media && envelope?.properties?.data) media.schema = envelope.properties.data
    }
}

/** A header is sent or absent, never null, and Orval's fetch runtime rejects the nullable type it generates otherwise. */
function dropNullableHeaders(operation: Json): void {
    for (const parameter of (operation.parameters ?? []) as {in?: string; schema?: {type?: unknown; nullable?: boolean}}[]) {
        if (parameter.in !== "header" || !parameter.schema) continue
        delete parameter.schema.nullable
        if (Array.isArray(parameter.schema.type)) parameter.schema.type = parameter.schema.type.find((type) => type !== "null")
    }
}

/** `KVEntry` to `KvEntry`: the casing the published type names already have. */
function contractTypeName(name: string): string {
    return name.replace(/([A-Z])([A-Z]+)(?=[A-Z][a-z]|[^a-zA-Z]|$)/g, (_, first: string, rest: string) => first + rest.toLowerCase())
}

/** Renames component schemas, and every `$ref` to them, to their contract name. */
function renameSchemas(document: {components?: {schemas?: Record<string, unknown>}}): void {
    const schemas = document.components?.schemas ?? {}
    const renamed = new Map(Object.keys(schemas).map((name) => [`#/components/schemas/${name}`, `#/components/schemas/${contractTypeName(name)}`]))
    const visit = (node: unknown): void => {
        if (node === null || typeof node !== "object") return
        const record = node as Record<string, unknown>
        if (typeof record.$ref === "string") record.$ref = renamed.get(record.$ref) ?? record.$ref
        if (record.mapping && typeof record.mapping === "object") for (const [key, ref] of Object.entries(record.mapping)) (record.mapping as Record<string, unknown>)[key] = renamed.get(String(ref)) ?? ref
        Object.values(record).forEach(visit)
    }
    visit(document)
    if (document.components?.schemas) document.components.schemas = Object.fromEntries(Object.entries(schemas).map(([name, schema]) => [contractTypeName(name), schema]))
}

/** Spike of Orval beside hey-api: same spec, same in-memory patches, output in src/orval-spike. */
export default defineConfig({
    kestra: {
        input: {
            target: path.resolve(__dirname, "../../../openapi.yml"),
            // GET /cluster/metrics/{serviceType} declares its path parameter `in: query`, which Orval cannot generate.
            // The operation is excluded rather than patched, and validation is off because it checks the whole document.
            unsafeDisableValidation: true,
            filters: {
                mode: "exclude",
                operationIds: ["metrics"],
                includeUnreferencedSchemas: true,
            },
            override: {
                transformer: (spec) => {
                    const document = spec as unknown as {paths?: Record<string, Json>; components?: {schemas?: Record<string, unknown>}}
                    const schemas = document.components?.schemas ?? {}
                    const paths: Record<string, Json> = {}
                    for (const [route, item] of Object.entries(document.paths ?? {})) {
                        for (const method of HTTP_METHODS) {
                            const operation = item[method] as Json | undefined
                            if (!operation) continue
                            fixYamlSourceRequestBodyContentType(method, route, operation)
                            normalizeQueryFilterParams(method, route, operation)
                            unwrapEventStreamArrayResponses(method, route, operation)
                            unwrapEventEnvelope(operation, schemas)
                            dropNullableHeaders(operation)
                            // The contract publishes a numbered operationId (`get_1`) from `<tag>-admin`, under its bare name.
                            if (/_\d+$/.test(String(operation.operationId))) operation.tags = [`${(operation.tags as string[] | undefined)?.[0] ?? "default"} Admin`]
                        }
                        paths[route] = item
                    }
                    document.paths = paths
                    widenQueryFilterValue(schemas.QueryFilter)
                    for (const name of ["Flow", "AbstractFlow", "FlowWithSource"]) replaceFlowLabels(schemas[name])
                    renameSchemas(document)
                    return spec
                },
            },
        },
        output: {
            mode: "tags",
            client: kestraContractClient("../orval-client"),
            headers: true,
            target: path.resolve(__dirname, "./src/orval-spike/kestra.ts"),
            clean: true,
            override: {
                useTypeOverInterfaces: true,
                mutator: {
                    path: path.resolve(__dirname, "./src/orval-client.ts"),
                    name: "kestraFetch",
                },
                // The generated encoder for these root-array multipart bodies references an undeclared variable.
                formData: {
                    path: path.resolve(__dirname, "./src/orval-client.ts"),
                    name: "kestraFormData",
                },
                fetch: {
                    includeHttpResponseReturnType: false,
                    runtimeImplementationStyle: "shared",
                },
            },
        },
    },
})
