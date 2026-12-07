import {describe, expect, it} from "vitest"
import {assetTools, manualTools, MANUAL_TOOLS_METADATA_KEY, TOOLS_METADATA_KEY} from "./assetTools"

describe("assetTools", () => {
    it("lists the tools that wrote the asset, then the ones added by hand, each once", () => {
        const metadata = {[TOOLS_METADATA_KEY]: ["GCP", "Terraform"], [MANUAL_TOOLS_METADATA_KEY]: ["Terraform", "AWS"]}

        expect(assetTools(metadata)).toEqual(["GCP", "Terraform", "AWS"])
    })

    it("lets only the tools no tool wrote be removed by hand", () => {
        const metadata = {[TOOLS_METADATA_KEY]: ["Terraform"], [MANUAL_TOOLS_METADATA_KEY]: ["Terraform", "AWS"]}

        expect(manualTools(metadata)).toEqual(["AWS"])
    })
})
