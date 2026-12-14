import * as path from "path"
import {fileURLToPath} from "url"
import {defineConfig} from "orval"
import {fixYamlSourceRequestBodyContentType, normalizeQueryFilterParams, replaceFlowLabels, unwrapEventStreamArrayResponses, widenQueryFilterValue} from "../hey-api-plugin/src/patch"

const __dirname = path.dirname(fileURLToPath(import.meta.url))

const HTTP_METHODS = ["get", "put", "post", "delete", "options", "head", "patch", "trace"]
// Must match TENANT_PLACEHOLDER in src/orval-client.ts, which swaps it for the selected tenant.
const TENANT_PLACEHOLDER = "__tenant__"

type Json = Record<string, unknown>

/** Types an SSE event as its `data` payload, which is all the generated stream yields, not as the `Event<T>` envelope. */
function unwrapEventEnvelope(operation: Json, schemas: Record<string, unknown>): void {
    for (const response of Object.values((operation.responses ?? {}) as Record<string, {content?: Record<string, {schema?: {$ref?: string}}>}>)) {
        const media = response.content?.["text/event-stream"]
        const envelope = schemas[media?.schema?.$ref?.split("/").pop() ?? ""] as {properties?: {data?: {$ref?: string}}} | undefined
        if (media && envelope?.properties?.data) media.schema = envelope.properties.data
    }
}

function isTenantPathParameter(parameter: unknown): boolean {
    const candidate = parameter as {in?: string; name?: string} | null
    return candidate?.in === "path" && candidate.name === "tenant"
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
                        if (Array.isArray(item.parameters)) item.parameters = item.parameters.filter((p) => !isTenantPathParameter(p))
                        for (const method of HTTP_METHODS) {
                            const operation = item[method] as Json | undefined
                            if (!operation) continue
                            fixYamlSourceRequestBodyContentType(method, route, operation)
                            normalizeQueryFilterParams(method, route, operation)
                            unwrapEventStreamArrayResponses(method, route, operation)
                            unwrapEventEnvelope(operation, schemas)
                            if (Array.isArray(operation.parameters)) operation.parameters = operation.parameters.filter((p) => !isTenantPathParameter(p))
                        }
                        paths[route.replace("{tenant}", TENANT_PLACEHOLDER)] = item
                    }
                    document.paths = paths
                    widenQueryFilterValue(schemas.QueryFilter)
                    for (const name of ["Flow", "AbstractFlow", "FlowWithSource"]) replaceFlowLabels(schemas[name])
                    return spec
                },
            },
        },
        output: {
            mode: "tags",
            client: "fetch",
            target: path.resolve(__dirname, "./src/orval-spike/kestra.ts"),
            clean: true,
            override: {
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
