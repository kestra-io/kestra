import {describe, it, expect, vi, beforeEach} from "vitest"

const posthogMock = {
    __loaded: false,
    init: vi.fn(),
    register_for_session: vi.fn(),
    get_property: vi.fn(() => "alias"),
    alias: vi.fn(),
}

vi.mock("posthog-js", () => ({default: posthogMock}))
vi.mock("../stores/api", () => ({
    useApiStore: () => ({loadConfig: async () => ({id: "instance", posthog: {token: "phc_test", apiHost: "https://ph.test"}})}),
}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {}})}))
vi.mock("../utils/uid", () => ({ensureUid: () => "uid", getUid: () => "uid"}))

import type {CaptureResult} from "posthog-js"
import {dropNoiseExceptions, initPostHogForSetup} from "./usePosthog"

const exception = (values: unknown): CaptureResult => ({
    uuid: "1",
    event: "$exception",
    properties: {$exception_values: values},
}) as CaptureResult

describe("initPostHogForSetup", () => {
    beforeEach(() => vi.clearAllMocks())

    it("captures clicks on links and buttons only, without their text", async () => {
        await initPostHogForSetup({uuid: "instance", version: "1.0.0"})

        expect(posthogMock.init).toHaveBeenCalledWith("phc_test", expect.objectContaining({
            api_host: "https://ph.test",
            autocapture: {dom_event_allowlist: ["click"], element_allowlist: ["a", "button"]},
            mask_all_text: true,
            capture_exceptions: true,
            capture_dead_clicks: true,
            rageclick: true,
            capture_performance: {web_vitals: true},
        }))
    })

    it("registers the noise filter as before_send", async () => {
        await initPostHogForSetup({uuid: "instance", version: "1.0.0"})

        expect(posthogMock.init).toHaveBeenCalledWith("phc_test", expect.objectContaining({
            before_send: dropNoiseExceptions,
        }))
    })
})

describe("dropNoiseExceptions", () => {
    it.each(["Event", "CustomEvent", "ErrorEvent", "ProgressEvent"])(
        "drops the synthetic exception posthog-js builds from a bare DOM %s",
        (type) => {
            expect(dropNoiseExceptions(exception([`${type} captured as exception with keys: isTrusted`]))).toBeNull()
        },
    )

    it("keeps synthetic non-Error exceptions that carry other keys", () => {
        const event = exception(["Event captured as exception with keys: isTrusted, reason"])
        expect(dropNoiseExceptions(event)).toBe(event)
    })

    it.each(["Failed to fetch", "  failed to fetch ", "Load failed", "NetworkError when attempting to fetch resource."])(
        "drops the generic network failure %j",
        (message) => {
            expect(dropNoiseExceptions(exception([message]))).toBeNull()
        },
    )

    it("keeps other exceptions", () => {
        const event = exception(["Cannot read properties of undefined (reading 'id')"])
        expect(dropNoiseExceptions(event)).toBe(event)
    })

    it("keeps an exception chain that only partly matches", () => {
        const event = exception(["Failed to fetch", "Cannot read properties of undefined"])
        expect(dropNoiseExceptions(event)).toBe(event)
    })

    it("keeps exceptions without a readable message", () => {
        const event = exception(undefined)
        expect(dropNoiseExceptions(event)).toBe(event)
    })

    it("never touches other events", () => {
        const event = {uuid: "2", event: "$pageview", properties: {$exception_values: ["Failed to fetch"]}} as CaptureResult
        expect(dropNoiseExceptions(event)).toBe(event)
    })

    it("passes through an already dropped event", () => {
        expect(dropNoiseExceptions(null)).toBeNull()
    })
})
