import {describe, expect, it} from "vitest"
import {assetTools, TOOLS_METADATA_KEY} from "./assetTools"

describe("assetTools", () => {
    it("lists each tool that wrote the asset once, skipping blank and non-text entries", () => {
        const metadata = {[TOOLS_METADATA_KEY]: ["GCP", "Terraform", "GCP", " ", 3]}

        expect(assetTools(metadata)).toEqual(["GCP", "Terraform"])
    })
})
