import {describe, it, expect, vi, beforeEach, afterEach} from "vitest"

// vi.mock(...) below is hoisted above these declarations, so the fixtures it
// references must come from vi.hoisted() rather than plain top-level consts.
const {fakeClient, fakeAxiosClient, nprogressStart, nprogressSet, nprogressDone} = vi.hoisted(() => ({
    fakeClient: {
        interceptors: {
            request: {use: vi.fn()},
            response: {use: vi.fn()},
            error: {use: vi.fn()},
        },
        get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn(), request: vi.fn(),
    },
    fakeAxiosClient: {get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn(), stream: vi.fn()},
    nprogressStart: vi.fn(),
    nprogressSet: vi.fn(),
    nprogressDone: vi.fn(),
}))

vi.mock("@kestra-io/kestra-sdk", () => ({
    configureClient: vi.fn(() => fakeClient),
    useClient: vi.fn(() => fakeAxiosClient),
    // Stands in for the real helper: recognises a problem document the SDK flattened onto the Error.
    asProblem: (error: Record<string, unknown>) => (error?.type
        ? {type: error.type, title: error.title, detail: error.detail, status: error.status}
        : undefined),
}))

vi.mock("nprogress", () => ({
    default: {start: nprogressStart, set: nprogressSet, done: nprogressDone},
}))

import type {Router} from "vue-router"
import {handled, handledIf, isReportedCentrally, PROGRESS_DELAY_MS, setupKestraHttp, type KestraHttpError} from "./kestraHttp"
import {markServerReachable, markServerUnreachable, UNREACHABLE_DELAY, useServerReachability} from "../composables/useServerReachability"
import {isReauthOpen, requestReauth, resolveReauth} from "../composables/useReauthDialog"

describe("setupKestraHttp router NProgress hooks", () => {
    let beforeEachCb: () => void
    let afterEachCb: () => void
    let onErrorCb: () => void
    const router = {
        beforeEach: vi.fn((cb: () => void) => { beforeEachCb = cb }),
        afterEach: vi.fn((cb: () => void) => { afterEachCb = cb }),
        onError: vi.fn((cb: () => void) => { onErrorCb = cb }),
    }

    let setupFreshKestraHttp: typeof setupKestraHttp

    // The progress counters and their timers are module state that other tests leave unbalanced.
    beforeEach(async () => {
        vi.resetModules()
        ;({setupKestraHttp: setupFreshKestraHttp} = await import("./kestraHttp"))
        vi.useFakeTimers()
        nprogressStart.mockClear()
        nprogressSet.mockClear()
        nprogressDone.mockClear()
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    function startRequest() {
        const onRequest = fakeClient.interceptors.request.use.mock.calls.at(-1)![0]
        const onResponse = fakeClient.interceptors.response.use.mock.calls.at(-1)![0]
        const request = new Request("http://example.test/x")
        onRequest(request, {})
        return () => onResponse(new Response(), request, {})
    }

    it("settles the progress counter via afterEach on a slow navigation", async () => {
        setupFreshKestraHttp({}, {router: router as unknown as Router})

        beforeEachCb()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS)
        afterEachCb()
        vi.advanceTimersByTime(60)

        expect(nprogressStart).toHaveBeenCalledTimes(1)
        expect(nprogressDone).toHaveBeenCalledTimes(1)
    })

    it("settles the progress counter via onError when a navigation throws instead of completing", async () => {
        setupFreshKestraHttp({}, {router: router as unknown as Router})

        // A guard throwing, or a failed async-component chunk import, rejects the
        // navigation and never calls afterEach - onError is the only place left to
        // settle the counter and unstick the loading bar.
        beforeEachCb()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS)
        onErrorCb()
        vi.advanceTimersByTime(60)

        expect(nprogressDone).toHaveBeenCalledTimes(1)
    })

    it("never shows the progress bar when every request settles before the delay", async () => {
        setupFreshKestraHttp({})

        const settleFirst = startRequest()
        const settleSecond = startRequest()
        vi.advanceTimersByTime(100)
        settleFirst()
        settleSecond()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS * 2)

        expect(nprogressStart).not.toHaveBeenCalled()
        expect(nprogressSet).not.toHaveBeenCalled()
        expect(nprogressDone).not.toHaveBeenCalled()
    })

    it("shows the progress bar once a request is still pending after the delay, and finishes it when the request settles", async () => {
        setupFreshKestraHttp({})

        const settle = startRequest()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS - 1)
        expect(nprogressStart).not.toHaveBeenCalled()

        vi.advanceTimersByTime(1)
        expect(nprogressStart).toHaveBeenCalledTimes(1)
        expect(nprogressDone).not.toHaveBeenCalled()

        settle()
        vi.advanceTimersByTime(60)
        expect(nprogressDone).toHaveBeenCalledTimes(1)
    })

    it("never shows the progress bar when the last request settles just before the delay", async () => {
        setupFreshKestraHttp({})

        const settle = startRequest()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS - 20)
        settle()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS)

        expect(nprogressStart).not.toHaveBeenCalled()
        expect(nprogressDone).not.toHaveBeenCalled()
    })

    it("tracks a chain of short calls as one load", () => {
        setupFreshKestraHttp({})
        for (let i = 0; i < 4; i++) {
            const finish = startRequest()
            vi.advanceTimersByTime(120)
            finish()
            vi.advanceTimersByTime(5)
        }
        vi.advanceTimersByTime(60)
        expect(nprogressStart).toHaveBeenCalledOnce()
        expect(nprogressDone).toHaveBeenCalledOnce()
    })

    it("waits for the next request when the delay expires during a short gap", () => {
        setupFreshKestraHttp({})
        const first = startRequest()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS - 10)
        first()
        vi.advanceTimersByTime(20)
        expect(nprogressStart).not.toHaveBeenCalled()
        const second = startRequest()
        expect(nprogressStart).toHaveBeenCalledOnce()
        second()
        vi.advanceTimersByTime(60)
        expect(nprogressDone).toHaveBeenCalledOnce()
    })

    it("does not flash when parallel requests finish just before the threshold", () => {
        setupFreshKestraHttp({})
        const first = startRequest()
        const second = startRequest()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS - 25)
        first()
        vi.advanceTimersByTime(15)
        second()
        vi.advanceTimersByTime(100)
        expect(nprogressStart).not.toHaveBeenCalled()
    })

    it("never shows the progress bar for a redirected navigation that settles before the delay", async () => {
        setupFreshKestraHttp({}, {router: router as unknown as Router})

        beforeEachCb()
        beforeEachCb()
        afterEachCb()
        vi.advanceTimersByTime(PROGRESS_DELAY_MS * 2)

        expect(nprogressStart).not.toHaveBeenCalled()
    })

    it("opts stream() out of NProgress, matching generated sse methods", async () => {
        const innerStream = vi.fn().mockResolvedValue(new Response())
        fakeAxiosClient.stream = innerStream
        setupFreshKestraHttp({})

        await fakeAxiosClient.stream("/stream", {id: 1}, {signal: new AbortController().signal})

        expect(innerStream).toHaveBeenCalledWith(
            "/stream",
            {id: 1},
            expect.objectContaining({__kestraSkipProgress: true}),
        )
    })

    it("opts the generated sse methods out of NProgress", async () => {
        const watch = vi.fn().mockResolvedValue(undefined)
        Object.assign(fakeClient, {sse: {watch}})
        setupFreshKestraHttp({})

        await Reflect.get(fakeClient, "sse").watch({id: 1})
        Reflect.deleteProperty(fakeClient, "sse")

        expect(watch).toHaveBeenCalledWith({id: 1, __kestraSkipProgress: true})
    })

    it("does not start NProgress when a request opts out with __kestraSkipProgress", async () => {
        setupFreshKestraHttp({})
        const onRequest = fakeClient.interceptors.request.use.mock.calls.at(-1)![0]
        const onResponse = fakeClient.interceptors.response.use.mock.calls.at(-1)![0]
        const onError = fakeClient.interceptors.error.use.mock.calls.at(-1)![0]
        const skip = {__kestraSkipProgress: true}

        onRequest(new Request("http://example.test/x"), skip)
        onResponse(new Response(), new Request("http://example.test/x"), skip)
        onError(new DOMException("Aborted", "AbortError"), undefined, new Request("http://example.test/x"), skip)
        vi.advanceTimersByTime(60)

        expect(nprogressStart).not.toHaveBeenCalled()
        expect(nprogressDone).not.toHaveBeenCalled()
    })
})

describe("setupKestraHttp request headers", () => {
    it("marks same-origin requests as scripted so the backend skips the WWW-Authenticate challenge", () => {
        setupKestraHttp({})
        const onRequest = fakeClient.interceptors.request.use.mock.calls.at(-1)![0]

        const request = onRequest(new Request(`${window.location.origin}/api/v1/x`, {headers: {Accept: "application/json"}}), {})

        expect(request.headers.get("X-Requested-With")).toBe("XMLHttpRequest")
        expect(request.headers.get("Accept")).toBe("application/json")
    })

    it("leaves cross-origin requests alone so they never trigger a CORS preflight", () => {
        setupKestraHttp({})
        const onRequest = fakeClient.interceptors.request.use.mock.calls.at(-1)![0]

        const request = onRequest(new Request("https://api.example.test/v1/x"), {})

        expect(request.headers.has("X-Requested-With")).toBe(false)
    })
})

describe("setupKestraHttp central 404 handling", () => {
    const notFoundResponse = {
        status: 404,
        statusText: "Not Found",
        url: "http://localhost:8080/api/v1/main/flows/io.kestra/missing",
        headers: {forEach: () => {}},
    }
    const request = {method: "get", url: "/api/v1/main/flows/io.kestra/missing"}

    function triggerNotFound(opts?: Record<string, unknown>) {
        const coreStore = {message: undefined as unknown, error: undefined as unknown}
        setupKestraHttp({}, {coreStore})
        const onErrorInterceptor = fakeClient.interceptors.error.use.mock.calls.at(-1)![0]

        const notFound = Object.assign(new Error("404 Not Found"), {
            status: 404,
            type: "https://kestra.io/problems/not-found",
            title: "Resource not found",
            detail: "Flow io.kestra.missing not found",
        })
        onErrorInterceptor(notFound, notFoundResponse, request, opts)

        return {coreStore, notFound}
    }

    it("does not report to the global store if handled(error) is called by the local catch block", async () => {
        const {coreStore, notFound} = triggerNotFound()
        handled(notFound) // The caller's synchronous catch block executes and flags it
        
        await new Promise(r => setTimeout(r, 0))
        expect(coreStore.message).toBeUndefined()
    })

    it("does not report when handled(error) is called after the rejection crosses an async wrapper", async () => {
        const {coreStore, notFound} = triggerNotFound()
        const call = async () => { throw notFound }

        await (async () => await call())().catch((e) => handled(e))
        await new Promise((r) => setTimeout(r))

        expect(coreStore.message).toBeUndefined()
    })

    it("reports to the global store if handled(error) is NOT called", async () => {
        const {coreStore} = triggerNotFound()
        
        await new Promise(r => setTimeout(r, 0))
        expect(coreStore.message).not.toBeUndefined()
    })

    beforeEach(() => {
        vi.spyOn(console, "error").mockImplementation(() => {})
    })

    it("shows the failed request as a toast and logs it, instead of swapping the page for the not-found screen", async () => {
        const {coreStore} = triggerNotFound()
        await new Promise(r => setTimeout(r, 0))

        expect(coreStore.message).toMatchObject({
            variant: "error",
            status: 404,
            request: {method: "get", url: "/api/v1/main/flows/io.kestra/missing"},
            problem: {type: "https://kestra.io/problems/not-found", detail: "Flow io.kestra.missing not found"},
        })
        // The full-page error screen is driven by coreStore.error - a 404 must not reach it.
        expect(coreStore.error).toBeUndefined()
        expect(console.error).toHaveBeenCalledWith(
            expect.stringContaining("GET /api/v1/main/flows/io.kestra/missing failed with 404"),
            expect.anything(),
        )
    })

})

describe("handledIf", () => {
    it.each([
        {status: 404},
        {response: {status: 404}},
    ])("marks an accepted status as handled: %j", (error) => {
        expect(handledIf(error, [409, 404])).toBe(true)
        expect(error).toHaveProperty("__kestra_handled", true)
    })

    it.each([
        {status: 500},
        {response: {status: 500}},
        new Error("Network Error"),
        undefined,
        null,
    ])("leaves an unexpected or missing status unhandled: %j", (error) => {
        expect(handledIf(error, [404])).toBe(false)
        if (error) expect(error).not.toHaveProperty("__kestra_handled")
    })
})

describe("isReportedCentrally", () => {
    const failure = (status: number, config?: Record<string, unknown>) => ({
        status,
        response: {data: {title: "problem"}},
        config: {method: "put", url: "/api/v1/main/flows/io.kestra/gone", ...config},
    }) as KestraHttpError

    // What a caller reporting its own failures asks before adding a toast of its own: the flow
    // editor's save handler would otherwise duplicate the global toast on a deleted flow.
    it("claims the failures the interceptor toasts and leaves the caller the rest", () => {
        expect(isReportedCentrally(failure(404))).toBe(true)
        expect(isReportedCentrally(failure(500))).toBe(true)

        expect(isReportedCentrally(failure(400))).toBe(false)
        expect(isReportedCentrally(failure(401))).toBe(false)
        expect(isReportedCentrally({status: 0} as KestraHttpError)).toBe(false)
    })
})

describe("setupKestraHttp server reachability", () => {
    const kestraApiRequest = () => new Request(`${window.location.origin}/api/v1/x`)

    function interceptors() {
        setupKestraHttp({}, {})
        return {
            onResponse: fakeClient.interceptors.response.use.mock.calls.at(-1)![0],
            onError: fakeClient.interceptors.error.use.mock.calls.at(-1)![0],
        }
    }

    beforeEach(() => {
        vi.useFakeTimers()
        markServerReachable()
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it("flags the server unreachable once a response-less failure outlasts the delay, and clears it on the next response", () => {
        const {onResponse, onError} = interceptors()
        const {unreachable} = useServerReachability()

        onError(new TypeError("Failed to fetch"), undefined, kestraApiRequest(), {})
        expect(unreachable.value).toBe(false)
        vi.advanceTimersByTime(UNREACHABLE_DELAY)
        expect(unreachable.value).toBe(true)

        onResponse({status: 200}, kestraApiRequest(), {})
        expect(unreachable.value).toBe(false)
    })

    it("does not flag a lone failure that a response clears within the delay, such as a request cut by a page unload", () => {
        const {onResponse, onError} = interceptors()

        onError(new TypeError("Failed to fetch"), undefined, kestraApiRequest(), {})
        onResponse({status: 200}, kestraApiRequest(), {})
        vi.advanceTimersByTime(UNREACHABLE_DELAY)

        expect(useServerReachability().unreachable.value).toBe(false)
    })

    it("ignores failures and successes of requests that are not Kestra API calls", () => {
        const {onResponse, onError} = interceptors()
        const {unreachable} = useServerReachability()

        onError(new TypeError("Failed to fetch"), undefined, new Request("https://api.example.test/v1/reports/events"), {})
        vi.advanceTimersByTime(UNREACHABLE_DELAY)
        expect(unreachable.value).toBe(false)

        markServerUnreachable()
        vi.advanceTimersByTime(UNREACHABLE_DELAY)
        onResponse({status: 200}, new Request("https://api.example.test/v1/feeds"), {})
        expect(unreachable.value).toBe(true)
    })

    it("flags the server unreachable when a gateway answers 503 in its place", () => {
        const {onError} = interceptors()
        const gatewayResponse = {status: 503, statusText: "Service Unavailable", url: "http://x/api", headers: new Headers({"content-type": "text/html"})}

        onError(Object.assign(new Error("503"), {status: 503}), gatewayResponse, kestraApiRequest(), {})
        vi.advanceTimersByTime(UNREACHABLE_DELAY)

        expect(useServerReachability().unreachable.value).toBe(true)
    })

    it("does not flag the server unreachable when Kestra itself answers a 502 with a JSON body", () => {
        const {onError} = interceptors()
        const kestraResponse = {status: 502, statusText: "Bad Gateway", url: "http://x/api", headers: new Headers({"content-type": "application/json"})}

        onError(Object.assign(new Error("502"), {status: 502}), kestraResponse, kestraApiRequest(), {})
        vi.advanceTimersByTime(UNREACHABLE_DELAY)

        expect(useServerReachability().unreachable.value).toBe(false)
    })

    it("ignores a request the caller aborted", () => {
        const {onError} = interceptors()
        const controller = new AbortController()
        controller.abort()

        onError(new DOMException("aborted", "AbortError"), undefined, new Request(`${window.location.origin}/api/v1/x`, {signal: controller.signal}), {})
        vi.advanceTimersByTime(UNREACHABLE_DELAY)

        expect(useServerReachability().unreachable.value).toBe(false)
    })
})

describe("setupKestraHttp 401 retry", () => {
    it("replays the failed request once onUnauthorized reports a successful re-authentication", async () => {
        const unauthorized = Object.assign(new Error("401"), {status: 401})
        const get = vi.fn().mockRejectedValueOnce(unauthorized).mockResolvedValueOnce({data: "ok"})
        fakeAxiosClient.get = get
        const onUnauthorized = vi.fn().mockResolvedValue(true)

        setupKestraHttp({}, {isLoggedIn: () => false, onUnauthorized})

        await expect(fakeAxiosClient.get("/executions", {q: 1})).resolves.toEqual({data: "ok"})
        expect(onUnauthorized).toHaveBeenCalledTimes(1)
        expect(get).toHaveBeenCalledTimes(2)
    })

    it("replays a 401 that was in flight while the user signed back in, without opening the dialog again", async () => {
        const unauthorized = Object.assign(new Error("401"), {status: 401})
        let loggedIn = false
        const get = vi.fn().mockImplementationOnce(async () => {
            loggedIn = true
            throw unauthorized
        }).mockResolvedValueOnce({data: "ok"})
        fakeAxiosClient.get = get
        const onUnauthorized = vi.fn()

        setupKestraHttp({}, {isLoggedIn: () => loggedIn, onUnauthorized})

        await expect(fakeAxiosClient.get("/executions")).resolves.toEqual({data: "ok"})
        expect(onUnauthorized).not.toHaveBeenCalled()
        expect(get).toHaveBeenCalledTimes(2)
    })

    it("leaves a 401 from another origin alone instead of treating it as a lost session", async () => {
        const unauthorized = Object.assign(new Error("401"), {status: 401})
        const get = vi.fn().mockRejectedValue(unauthorized)
        fakeAxiosClient.get = get
        const onUnauthorized = vi.fn().mockResolvedValue(true)

        setupKestraHttp({}, {isLoggedIn: () => false, onUnauthorized})
        const onError = fakeClient.interceptors.error.use.mock.calls.at(-1)![0]
        const catalog = "https://api.kestra.io/v1/blueprints"
        onError(unauthorized, {status: 401, statusText: "Unauthorized", url: catalog, headers: {forEach: () => {}}}, new Request(catalog), {})

        await expect(fakeAxiosClient.get(catalog)).rejects.toBe(unauthorized)
        expect(onUnauthorized).not.toHaveBeenCalled()
        expect(get).toHaveBeenCalledTimes(1)
    })

    it("does not replay a 401 for a session that was already signed in when the request left", async () => {
        const unauthorized = Object.assign(new Error("401"), {status: 401})
        const get = vi.fn().mockRejectedValue(unauthorized)
        fakeAxiosClient.get = get

        setupKestraHttp({}, {isLoggedIn: () => true})

        await expect(fakeAxiosClient.get("/executions")).rejects.toBe(unauthorized)
        expect(get).toHaveBeenCalledTimes(1)
    })
})

describe("setupKestraHttp session recovery", () => {
    afterEach(() => {
        resolveReauth(false)
    })

    it("closes the dialog when an API call succeeds and the session is confirmed, as after a sign-in in another tab", async () => {
        setupKestraHttp({}, {})
        const onResponse = fakeClient.interceptors.response.use.mock.calls.at(-1)![0]
        const outcome = requestReauth({loginUrl: "/ui/login", confirm: vi.fn().mockResolvedValue(undefined)})

        onResponse({status: 200}, new Request(`${window.location.origin}/api/v1/x`), {})

        await expect(outcome).resolves.toBe(true)
    })

    it("keeps the dialog open when a successful call does not prove the session is back", async () => {
        setupKestraHttp({}, {})
        const onResponse = fakeClient.interceptors.response.use.mock.calls.at(-1)![0]
        const confirm = vi.fn().mockRejectedValue(new Error("anonymous endpoint"))
        requestReauth({loginUrl: "/ui/login", confirm})

        onResponse({status: 200}, new Request(`${window.location.origin}/api/v1/configs`), {})
        await vi.waitFor(() => expect(confirm).toHaveBeenCalled())

        expect(isReauthOpen()).toBe(true)
    })
})
