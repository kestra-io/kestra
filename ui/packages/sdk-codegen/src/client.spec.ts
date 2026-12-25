import {afterEach, describe, expect, it} from "vitest"

import {applyKestraHeaders, createConfigureClient, pickQuery, toKestraError} from "./client"
import {EnterpriseFeatureError, SdkVersionMismatchError} from "./errors"

const enterpriseFeature = {
    matchRoute: (method: string, path: string) =>
        method === "GET" && path === "/api/v1/{tenant}/audit-logs/search" ? {feature: "audit-logs"} : undefined,
    docsUrl: (feature: string) => `https://kestra.io/docs/enterprise/${feature}`,
    contactSalesUrl: () => "https://kestra.io/demo",
}

const AUDIT_LOGS = "/api/v1/{tenant}/audit-logs/search"

function notFound(headers: Record<string, string>, route = AUDIT_LOGS): Error {
    return toKestraError(
        {message: "Not Found"},
        new Response(null, {status: 404, headers}),
        new Request("https://example.com/api/v1/main/audit-logs/search"),
        {route},
    )
}

describe("404 disambiguation", () => {
    afterEach(() => {
        createConfigureClient()()
    })

    it("never reports an Enterprise error when the route matched, whatever the edition", () => {
        createConfigureClient(enterpriseFeature)()

        const error = notFound({"X-Kestra-Edition": "EE", "X-Kestra-Route-Matched": "true"})

        expect(error).not.toBeInstanceOf(EnterpriseFeatureError)
        expect(error).not.toBeInstanceOf(SdkVersionMismatchError)
    })

    it("reports a version mismatch when an EE server did not match an Enterprise route", () => {
        createConfigureClient(enterpriseFeature)()

        const error = notFound({"X-Kestra-Edition": "EE", "X-Kestra-Route-Matched": "false"})

        expect(error).toBeInstanceOf(SdkVersionMismatchError)
        expect((error as SdkVersionMismatchError).feature).toBe("audit-logs")
    })

    it("reports an Enterprise feature when an OSS server did not match an Enterprise route", () => {
        createConfigureClient(enterpriseFeature)()

        expect(notFound({"X-Kestra-Edition": "OSS", "X-Kestra-Route-Matched": "false"})).toBeInstanceOf(EnterpriseFeatureError)
    })

    it("reports an Enterprise feature when both headers are absent, as on an older server", () => {
        createConfigureClient(enterpriseFeature)()

        expect(notFound({})).toBeInstanceOf(EnterpriseFeatureError)
    })

    it("leaves a route outside the Enterprise list alone", () => {
        createConfigureClient(enterpriseFeature)()

        const error = notFound({"X-Kestra-Edition": "OSS", "X-Kestra-Route-Matched": "false"}, "/api/v1/{tenant}/flows/{namespace}/{id}")

        expect(error).not.toBeInstanceOf(EnterpriseFeatureError)
        expect(error).not.toBeInstanceOf(SdkVersionMismatchError)
    })
})

describe("content type of a write", () => {
    it("is JSON when the caller sends no body, which Kestra requires", () => {
        expect(applyKestraHeaders(new Headers(), {method: "POST"}).get("content-type")).toBe("application/json")
    })

    it("is left out on a multipart route called without parts, which rejects JSON", () => {
        expect(applyKestraHeaders(new Headers(), {method: "POST", bodyType: "multipart/form-data"}).has("content-type")).toBe(false)
    })
})

describe("query of a flat parameter object", () => {
    it("forwards a $query_ key under its bare name next to the declared ones, and drops the rest", () => {
        const parameters = {page: 1, namespace: "infra", "$query_filters[status][EQUALS]": "OPEN"}

        expect(pickQuery(parameters, ["page"])).toEqual({page: 1, "filters[status][EQUALS]": "OPEN"})
    })
})
