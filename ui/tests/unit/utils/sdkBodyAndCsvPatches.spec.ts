import {describe, expect, it} from "vitest"
import {fixYamlSourceRequestBodyContentType, typeCsvResponsesAsText, typeMultipartInputsAsRecord, typeYamlRequestBodiesAsText} from "../../../packages/hey-api-plugin/src/patch"

const csvExport = (schema: unknown) => ({
    operationId: "exportFlows",
    responses: {200: {description: "exportFlows 200 response", content: {"text/csv": {schema}}}},
})

describe("typeCsvResponsesAsText", () => {
    it("types a streamed CSV declared as an array of lines as the text the client returns", () => {
        const operation = csvExport({type: "array", items: {type: "string"}})

        typeCsvResponsesAsText("get", "/flows/export/by-query/csv", operation)

        expect(operation.responses[200].content["text/csv"].schema).toEqual({type: "string"})
    })

    it("leaves a CSV response already declared as a string untouched", () => {
        const operation = csvExport({type: "string"})

        typeCsvResponsesAsText("get", "/triggers/export/by-query/csv", operation)

        expect(operation.responses[200].content["text/csv"].schema).toEqual({type: "string"})
    })
})

describe("typeYamlRequestBodiesAsText", () => {
    it("types a YAML body declared as an object as the YAML text sent, and lets the YAML variant win", () => {
        const operation = {
            operationId: "validateTask",
            requestBody: {
                content: {
                    "application/x-yaml": {schema: {type: "object"}},
                    "application/yaml": {schema: {type: "object"}},
                    "application/json": {schema: {type: "object"}},
                },
            },
        }

        typeYamlRequestBodiesAsText("post", "/flows/validate/task", operation)
        fixYamlSourceRequestBodyContentType("post", "/flows/validate/task", operation)

        expect(operation.requestBody.content).toEqual({"application/x-yaml": {schema: {type: "string"}}})
    })

    it("leaves a JSON-only object body untouched", () => {
        const operation = {requestBody: {content: {"application/json": {schema: {type: "object"}}}}}

        typeYamlRequestBodiesAsText("post", "/flows", operation)

        expect(operation.requestBody.content["application/json"].schema).toEqual({type: "object"})
    })
})

describe("typeMultipartInputsAsRecord", () => {
    it("types execution inputs declared as an array of files as the record of input values the form carries", () => {
        const operation = {
            operationId: "createExecution",
            requestBody: {content: {"multipart/form-data": {schema: {type: "array", items: {type: "string", format: "binary"}}}}},
        }

        typeMultipartInputsAsRecord("post", "/executions/{namespace}/{id}", operation)

        expect(operation.requestBody.content["multipart/form-data"].schema).toEqual({type: "object", additionalProperties: true})
    })

    it("leaves a multipart body with named parts untouched", () => {
        const schema = {type: "object", properties: {fileUpload: {type: "string", format: "binary"}}}
        const operation = {requestBody: {content: {"multipart/form-data": {schema}}}}

        typeMultipartInputsAsRecord("post", "/flows/import", operation)

        expect(operation.requestBody.content["multipart/form-data"].schema).toBe(schema)
    })
})
