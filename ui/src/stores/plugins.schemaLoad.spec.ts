import {describe, it, expect, vi, beforeEach} from "vitest"
import {setActivePinia, createPinia} from "pinia"
import type {usePluginsStore} from "./plugins"

const schemasFromTypeMock = vi.fn()

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({
        get: (url: string) => Promise.resolve(schemasFromTypeMock(url)).then((data: unknown) => ({data})),
        post: vi.fn(),
    }),
}))

vi.mock("@kestra-io/kestra-sdk/plugins", () => ({
    schemasFromType: schemasFromTypeMock,
}))

vi.mock("override/utils/route", () => ({
    apiUrl: () => "/api/v1",
    apiUrlWithoutTenants: () => "/api/v1",
    baseUrl: "/",
}))

vi.mock("../utils/tabTracking", () => ({
    trackPluginDocumentationView: vi.fn(),
}))

const FULL_SCHEMA = {$ref: "#/definitions/Flow", definitions: {Flow: {type: "object", properties: {id: {type: "string"}}}}}

describe("plugins store schema load", () => {
    let store: ReturnType<typeof usePluginsStore>
    let respond: (schema: unknown) => void
    let fail: (error: Error) => void

    beforeEach(async () => {
        vi.resetModules()
        schemasFromTypeMock.mockReset()
        schemasFromTypeMock.mockImplementation(() => new Promise((resolve, reject) => {
            respond = resolve
            fail = reject
        }))
        setActivePinia(createPinia())
        const {usePluginsStore} = await import("./plugins")
        store = usePluginsStore()
    })

    it("shares one request between panels asking for the same schema at the same time", async () => {
        const first = store.lazyLoadSchemaType({type: "flow"})
        const second = store.lazyLoadSchemaType({type: "flow"})
        respond(FULL_SCHEMA)

        expect(await first).toBe(await second)
        expect(schemasFromTypeMock).toHaveBeenCalledTimes(1)
    })

    it("serves the placeholder schema while the full one loads, then switches to it", async () => {
        const placeholder = store.flowSchema
        const load = store.lazyLoadSchemaType({type: "flow"})

        expect(store.isFlowSchemaLoading).toBe(true)
        expect(store.flowRootProperties).toHaveProperty("namespace")

        respond(FULL_SCHEMA)
        await load

        expect(store.isFlowSchemaLoading).toBe(false)
        expect(store.flowSchema).not.toBe(placeholder)
        expect(Object.keys(store.flowRootProperties ?? {})).toEqual(["id"])
    })

    it("stops reporting a load and lets the next panel retry when the request fails", async () => {
        const load = store.lazyLoadSchemaType({type: "flow"})
        fail(new Error("network"))
        await expect(load).rejects.toThrow("network")

        expect(store.isFlowSchemaLoading).toBe(false)
        void store.lazyLoadSchemaType({type: "flow"})
        expect(schemasFromTypeMock).toHaveBeenCalledTimes(2)
    })

    it("completes a stub of the flow schema with the definitions of its type", async () => {
        const load = store.lazyLoadSchemaType({type: "flow"})
        respond({$ref: "#/definitions/Flow", definitions: {
            Flow: {type: "object"},
            "a.Log": {$stub: true, properties: {type: {const: "a.Log"}}},
        }})
        await load
        expect([...store.flowStubTypes]).toEqual(["a.Log"])

        const completion = store.loadFlowDefinitions("a.Log")
        respond({
            "a.Log": {properties: {type: {const: "a.Log"}, message: {$ref: "#/definitions/shared-property-message@a.Log"}}},
            "shared-property-message@a.Log": {type: "string"},
        })
        await completion

        expect(store.flowDefinitions["a.Log"]).toEqual({properties: {type: {const: "a.Log"}, message: {type: "string"}}})
        expect([...store.flowStubTypes]).toEqual([])
    })

    it("fails instead of publishing a type its definitions leave stubbed, which would request it without end", async () => {
        const load = store.lazyLoadSchemaType({type: "flow"})
        respond({definitions: {"a.Log": {$stub: true, properties: {type: {const: "a.Log"}}}}})
        await load
        const schema = store.flowSchema

        const completion = store.loadFlowDefinitions("a.Log")
        respond({})

        await expect(completion).rejects.toThrow("a.Log")
        expect(store.flowSchema).toBe(schema)
    })

    it("reloads the schema once, not for each type, when definitions keep referring to what it lacks", async () => {
        const stub = (type: string) => ({$stub: true, properties: {type: {const: type}}})
        schemasFromTypeMock.mockImplementation((url: string) => {
            const type = url.split("/definitions/")[1]
            return type
                ? {[type]: {properties: {type: {const: type}, next: {$ref: "#/definitions/a.Elsewhere"}}}}
                : {definitions: {"a.One": stub("a.One"), "a.Two": stub("a.Two")}}
        })
        const schemaRequests = () => schemasFromTypeMock.mock.calls.filter(([url]) => !url.includes("/definitions/")).length
        await store.lazyLoadSchemaType({type: "flow"})

        await store.loadFlowDefinitions("a.One")
        await store.loadFlowDefinitions("a.Two")

        expect(schemaRequests()).toBe(2)
        expect([...store.flowStubTypes]).toEqual([])
    })

    it("reloads the schemas already loaded and increments the revision when the installed plugins change", async () => {
        let version = 1
        schemasFromTypeMock.mockImplementation(async () => ({definitions: {Version: {const: version}}}))
        await store.lazyLoadSchemaType({type: "flow"})
        await store.lazyLoadSchemaType({type: "dashboard"})
        schemasFromTypeMock.mockClear()
        version = 2

        await store.refreshSchemas()

        expect(store.schemaRevision).toBe(1)
        expect(schemasFromTypeMock).toHaveBeenCalledTimes(2)
        expect(store.schemaType?.flow.definitions.Version).toEqual({const: 2})
        expect(store.schemaType?.dashboard.definitions.Version).toEqual({const: 2})
    })

    // Topology also mounts read-only on an execution, where nothing ever needs the megabytes of schema.
    it("fetches the flow schema only once a form calls the loader, and reports it on its way", () => {
        expect(schemasFromTypeMock).not.toHaveBeenCalled()

        store.flowSchemaLoader.load()

        expect(schemasFromTypeMock).toHaveBeenCalledTimes(1)
        expect(store.flowSchemaLoader.isLoading.value).toBe(true)
    })
})
