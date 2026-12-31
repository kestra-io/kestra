import {describe, expect, it} from "vitest"
import {parseValueCompletion} from "./valueCompletion"

describe("parseValueCompletion", () => {
    it("reads a completion ending with a colon as a key", () => {
        expect(parseValueCompletion("region:")).toEqual({label: "region", isKey: true})
    })

    it.each(["STRING", "AWS::EC2::VPC", "https://kestra.io"])("keeps the colons of %j as part of the value", (completion) => {
        expect(parseValueCompletion(completion)).toEqual({label: completion, isKey: false})
    })
})
