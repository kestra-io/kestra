import {createHash} from "node:crypto"
import {readFileSync} from "node:fs"
import * as path from "node:path"
import type {ClientGeneratorsBuilder, GeneratorClients, GeneratorVerbOptions} from "orval"

const RUNTIME_VALUES = ["pick", "pickQuery", "resolveTenant", "operationOptions"]
const OPTIONS_TYPE = "KestraCallOptions"
// Names the contract suffixes with `_`: reserved words, and `history`, which shadows the browser global.
const SUFFIXED_NAMES = new Set(["history", "case", "default", "delete", "export", "import", "new", "package", "switch", "void"])

type Schema = {$ref?: string; type?: unknown; properties?: Record<string, unknown>}
type Parameter = {in?: string; name?: string}
type Content = Record<string, {schema?: Schema}>

function stripGetPrefix(operationId: string): string {
    if (operationId.length > 3 && operationId.startsWith("get") && /^[A-Z]/.test(operationId.charAt(3))) {
        return operationId.charAt(3).toLowerCase() + operationId.slice(4)
    }
    return operationId
}

function pascalTag(tag: string): string {
    return tag.charAt(0).toUpperCase() + tag.slice(1).replace(/[_ ][a-zA-Z0-9]/g, (match) => match.charAt(1).toUpperCase()).replace(/[^a-zA-Z0-9]/g, "")
}

/** The public name of an operation: no `get` prefix, no numeric suffix, and no reserved word. */
export function contractName(operationId: string, tag = "default"): string {
    // Micronaut numbers a repeated operationId (`get_1`); files are per tag, so the bare name is unique there.
    const name = stripGetPrefix(operationId).replace(/_\d+$/, "")
    if (name === "namespace") return "loadNamespace"
    if (name === "delete") return `delete${pascalTag(tag.replace(/ Admin$/, ""))}`
    return SUFFIXED_NAMES.has(name) ? `${name}_` : name
}

function keysOf(verb: GeneratorVerbOptions, location: "query" | "header"): string[] {
    return ((verb.originalOperation.parameters ?? []) as Parameter[]).filter((parameter) => parameter.in === location).map((parameter) => String(parameter.name))
}

function bodySchema(verb: GeneratorVerbOptions): Schema | undefined {
    const content = (verb.body.originalSchema as {content?: Content}).content
    return content?.[verb.body.contentType]?.schema
}

/** What the runtime cannot read off a call: the reader and Accept header of the answer, and a multipart body left out. */
function operationHint(verb: GeneratorVerbOptions): string {
    const {contentTypes, isBlob} = verb.response
    const hint: Record<string, string> = {}
    // The server answers 406 to a YAML endpoint unless YAML is asked for.
    if (contentTypes[0]?.includes("yaml")) Object.assign(hint, {parseAs: "text", accept: "application/yaml"})
    // Declared as octet-stream with a plain string schema: text, which the runtime would read as a Blob.
    else if (contentTypes.includes("application/octet-stream") && !isBlob) hint.parseAs = "text"
    if (verb.body.contentType === "multipart/form-data") hint.bodyType = verb.body.contentType
    return Object.keys(hint).length > 0 ? `, ${JSON.stringify(hint)}` : ""
}

/** The file Orval writes a tag to. */
function tagFile(tag: string): string {
    return tag.replace(/([a-z0-9])([A-Z])/g, "$1-$2").replace(/[^a-zA-Z0-9]+/g, "-").replace(/^-|-$/g, "").toLowerCase()
}

/** The barrel behind an SDK's `/all` entry: every operation once, a name two tags share numbered from its second file on. */
function barrel(verbs: GeneratorVerbOptions[]): string {
    const files = new Map<string, string[]>()
    for (const verb of verbs) {
        const file = tagFile(verb.tags[0] ?? "default")
        files.set(file, [...(files.get(file) ?? []), contractName(verb.operationId, verb.tags[0])])
    }
    const seen = new Map<string, number>()
    const lines = [...files.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([file, names]) => {
        const exports = names.sort().map((name) => {
            const count = (seen.get(name) ?? 0) + 1
            seen.set(name, count)
            return count === 1 ? name : `${name} as ${name}${count}`
        })
        return `export { ${exports.join(", ")} } from './${file}';`
    })
    return [...lines, "export * from './shared';", ""].join("\n")
}

const quoted = (keys: string[]) => `[${keys.map((key) => JSON.stringify(key)).join(", ")}]`

/** Emits `name(parameters, options)` with flat parameters and an optional tenant, over Orval's positional function. */
function facade(verb: GeneratorVerbOptions, rawName: string, optionsType: string): string {
    const name = contractName(verb.operationId, verb.tags[0])
    const types: string[] = []
    const fields: string[] = []
    const args: string[] = []
    let required = false

    for (const prop of verb.props) {
        if (prop.type === "param") {
            const isTenant = prop.name === "tenant"
            fields.push(isTenant ? "tenant?: string" : prop.definition)
            args.push(isTenant ? "resolveTenant(parameters?.tenant)" : `parameters.${prop.name}`)
            required ||= !isTenant
        } else if (prop.type === "queryParam" || prop.type === "header") {
            const schema = prop.type === "queryParam" ? verb.queryParams : verb.headers
            types.push(schema?.schema.name ?? "unknown")
            args.push(prop.type === "queryParam" ? `pickQuery(parameters, ${quoted(keysOf(verb, "query"))})` : `pick(parameters, ${quoted(keysOf(verb, "header"))})`)
            required ||= prop.required
        } else if (prop.type === "body") {
            const schema = bodySchema(verb)
            if (schema?.$ref) {
                types.push(verb.body.definition)
                args.push("parameters")
            } else if (schema?.properties) {
                types.push(verb.body.definition)
                args.push(`pick(parameters, ${quoted(Object.keys(schema.properties))})`)
            } else {
                fields.push(`body${prop.required ? "" : "?"}: ${verb.body.definition}`)
                args.push("parameters?.body")
            }
            required ||= prop.required
        } else {
            throw new Error(`Unsupported ${prop.type} parameter on ${verb.operationId}.`)
        }
    }

    const options = `operationOptions(options, ${JSON.stringify(verb.pathRoute)}${operationHint(verb)})`
    if (args.length === 0) return `export const ${name} = (options?: ${optionsType}) => ${rawName}(${options});\n`
    if (fields.length > 0) types.unshift(`{ ${fields.join("; ")} }`)
    const call = `${rawName}(${[...args, options].join(", ")})`
    return `export const ${name} = (parameters${required ? "" : "?"}: ${types.join(" & ")}, options?: ${optionsType}) =>\n  ${call};\n`
}

export interface KestraContractOptions {
    /** Import specifier of the runtime the generated files call, e.g. "@kestra-io/sdk-codegen/runtime". */
    runtime: string
    /** The spec file, hashed into `OPENAPI_SPEC_HASH` of the generated `shared` module. */
    specPath: string
}

/** Orval client that keeps the fetch generator and publishes each operation under the Kestra SDK contract. */
export function kestraContractClient({runtime, specPath}: KestraContractOptions) {
    return (clients: GeneratorClients): ClientGeneratorsBuilder => ({
        ...clients.fetch,
        client: async (verb, options, outputClient, output) => {
            const generated = await clients.fetch.client(verb, options, outputClient, output)
            const declaration = `export const ${verb.operationName} = `
            const rawName = `${verb.operationName}Raw`
            if (!generated.implementation.includes(declaration)) throw new Error(`Cannot find the declaration of ${verb.operationName} in the generated client.`)
            const doc = generated.docComment ?? verb.doc
            // A stream keeps Orval's reconnection options on top of the contract's.
            const optionsType = generated.implementation.includes("SseCallOptions") ? `${OPTIONS_TYPE} & SseCallOptions` : OPTIONS_TYPE
            const implementation = generated.implementation
                .replace(declaration, `const ${rawName} = `)
                // The URL helpers are not part of the contract, and `export *` of every tag would collide on them.
                .replace(/^export const (get\w+Url) = /gm, "const $1 = ")
                // Orval types a body with several binary content types as the open `Response`; the runtime reads it.
                .replace("execute<Response>(", "execute<Blob | string>(")
            return {
                ...generated,
                docComment: "",
                implementation: `${implementation}\n${doc}${facade(verb, rawName, optionsType)}`,
            }
        },
        dependencies: (...parameters) => [
            ...(clients.fetch.dependencies?.(...parameters) ?? []),
            {exports: [...RUNTIME_VALUES.map((name) => ({name, values: true})), {name: OPTIONS_TYPE}], dependency: runtime},
        ],
        extraFiles: async (verbs, output, context, ...rest) => {
            const hash = createHash("sha256").update(readFileSync(specPath)).digest("hex").slice(0, 16)
            const content = [
                `export const OPENAPI_SPEC_HASH = ${JSON.stringify(hash)};`,
                `export { setSelectedTenant, resolveTenant, addTenantToParameters } from ${JSON.stringify(runtime)};`,
                "",
            ].join("\n")
            const directory = path.dirname(String(output.target))
            return [
                ...(await clients.fetch.extraFiles?.(verbs, output, context, ...rest) ?? []),
                {path: path.join(directory, "shared.ts"), content},
                {path: path.join(directory, "index.ts"), content: barrel(Object.values(verbs))},
            ]
        },
    })
}
