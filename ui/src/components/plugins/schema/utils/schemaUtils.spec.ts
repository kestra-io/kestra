import {describe, expect, it} from "vitest"
import {extractTypeInfo} from "./schemaUtils"

describe("extractTypeInfo", () => {
    it("still says a list is one when its items take several types", () => {
        const property = {type: "array", items: {anyOf: [{$ref: "#/definitions/io.kestra.core.models.assets.AssetRelationRef"}, {type: "string"}]}}

        expect(extractTypeInfo(property).types).toEqual(["array", "#io.kestra.core.models.assets.AssetRelationRef", "string"])
    })
})
