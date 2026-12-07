import {describe, expect, it} from "vitest"

import {assetTypeLabel} from "./assetType"

describe("assetTypeLabel", () => {
    it("shows the simple name of a Java class", () => {
        expect(assetTypeLabel("io.kestra.plugin.ee.assets.Deployment")).toBe("Deployment")
    })

    it("keeps a Kubernetes type whole, dotted API group included", () => {
        expect(assetTypeLabel("networking.k8s.io/v1/Ingress")).toBe("networking.k8s.io/v1/Ingress")
        expect(assetTypeLabel("apps/v1/Deployment")).toBe("apps/v1/Deployment")
    })

    it("keeps a Terraform resource type whole", () => {
        expect(assetTypeLabel("google_compute_instance")).toBe("google_compute_instance")
    })

    it("returns an empty label for a missing type", () => {
        expect(assetTypeLabel(undefined)).toBe("")
    })
})
