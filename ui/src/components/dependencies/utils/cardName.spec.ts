import {describe, expect, it} from "vitest"

import {cardName} from "./cardName"

describe("cardName", () => {
    it("names a card after the asset's display name, else the last segment of its id", () => {
        expect(cardName("postgres:analytics.35-189-255-73.sslip.io:analytics", "analytics")).toBe("analytics")
        expect(cardName("company.team.orders", undefined)).toBe("orders")
        expect(cardName("company.team.orders", "")).toBe("orders")
    })
})
