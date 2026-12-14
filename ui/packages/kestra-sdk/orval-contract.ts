import type {ClientGeneratorsBuilder, GeneratorClients, GeneratorVerbOptions} from "orval"

const RUNTIME_VALUES = ["pick", "resolveTenant"]
const OPTIONS_TYPE = "KestraCallOptions"
// Names the contract suffixes with `_`: reserved words, and the global the hey-api output already avoided.
const SUFFIXED_NAMES = new Set(["history", "case", "default", "delete", "export", "import", "new", "package", "switch", "void"])

type Schema = {$ref?: string; type?: unknown; properties?: Record<string, unknown>}
type Parameter = {in?: string; name?: string}

function stripGetPrefix(operationId: string): string {
    if (operationId.length > 3 && operationId.startsWith("get") && /^[A-Z]/.test(operationId.charAt(3))) {
        return operationId.charAt(3).toLowerCase() + operationId.slice(4)
    }
    return operationId
}

function pascalTag(tag: string): string {
    return tag.charAt(0).toUpperCase() + tag.slice(1).replace(/[_ ][a-zA-Z0-9]/g, (match) => match.charAt(1).toUpperCase()).replace(/[^a-zA-Z0-9]/g, "")
}

/** The public name of an operation: the rules of `@kestra-io/hey-api-plugin`'s `methodNameBuilder`. */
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
    const content = (verb.body.originalSchema as {content?: Record<string, {schema?: Schema}>}).content
    return content?.[verb.body.contentType]?.schema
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
            args.push(`pick(parameters, ${quoted(keysOf(verb, prop.type === "queryParam" ? "query" : "header"))})`)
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

    if (args.length === 0) return `export const ${name} = (options?: ${optionsType}) => ${rawName}(options);\n`
    if (fields.length > 0) types.unshift(`{ ${fields.join("; ")} }`)
    const call = `${rawName}(${[...args, "options"].join(", ")})`
    return `export const ${name} = (parameters${required ? "" : "?"}: ${types.join(" & ")}, options?: ${optionsType}) =>\n  ${call};\n`
}

/** Orval client that keeps the fetch generator and publishes each operation under the Kestra SDK contract. */
export function kestraContractClient(runtimePath: string) {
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
            return {
                ...generated,
                docComment: "",
                implementation: `${generated.implementation.replace(declaration, `const ${rawName} = `)}\n${doc}${facade(verb, rawName, optionsType)}`,
            }
        },
        dependencies: (...parameters) => [
            ...(clients.fetch.dependencies?.(...parameters) ?? []),
            {exports: [...RUNTIME_VALUES.map((name) => ({name, values: true})), {name: OPTIONS_TYPE}], dependency: runtimePath},
        ],
    })
}
