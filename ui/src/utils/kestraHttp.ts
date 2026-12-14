import NProgress from "nprogress"
import type {Router} from "vue-router"
import {configureClient, useClient, asProblem, type ProblemDetail} from "@kestra-io/kestra-sdk"
import {configureOrvalClient} from "@kestra-io/kestra-sdk/orval/client"
import {markServerReachable, markServerUnreachable} from "../composables/useServerReachability"
import {isReauthOpen, recheckReauth} from "../composables/useReauthDialog"

let pendingRoute = false
let requestsTotal = 0
let requestsCompleted = 0

const SKIP_PROGRESS = "__kestraSkipProgress"

const GATEWAY_STATUSES = new Set([502, 503, 504])

function isKestraApiRequest(request?: Request): boolean {
    return Boolean(request?.url) && new URL(request!.url, window.location.href).pathname.includes("/api/v1/")
}

function isSameOrigin(request: Request): boolean {
    return new URL(request.url, window.location.href).origin === window.location.origin
}

function skipProgress(opts: unknown): boolean {
    return Boolean((opts as Record<string, unknown> | undefined)?.[SKIP_PROGRESS])
}

function progressComplete() {
    pendingRoute = false
    requestsTotal = 0
    requestsCompleted = 0
    NProgress.done()
}

function initProgress() {
    requestsTotal++
    if (requestsTotal === 1) {
        setTimeout(() => {
            NProgress.start()
            NProgress.set(requestsCompleted / requestsTotal)
        }, 0)
    } else {
        NProgress.set(requestsCompleted / requestsTotal)
    }
}

function increaseProgress() {
    setTimeout(() => {
        requestsCompleted++
        if (requestsCompleted >= requestsTotal) progressComplete()
        else NProgress.set(requestsCompleted / requestsTotal - 0.1)
    }, 50)
}

export interface KestraHttpError extends Error {
    status?: number
    /**
     * The RFC 9457 problem document, when the failure came from the Kestra API — which is every error the
     * app raises against it. Prefer this, or the `asProblem` helper, over digging into `response.data`.
     */
    problem?: ProblemDetail
    response?: {
        /**
         * The parsed body: the problem document for any API error, an arbitrary body otherwise.
         *
         * Deliberately `unknown` rather than `any` so it cannot be dereferenced without a narrowing step
         * — but note that a `catch (e: any)` call site defeats that, so the `noLegacyErrorFields` unit
         * test is what actually keeps reads of the removed `message`/`_embedded`/`invalids` fields out.
         * Use `problem`, or the `asProblem` helper, instead of narrowing this by hand.
         */
        data: unknown
        status: number
        statusText: string
        headers: Record<string, string>
        request: {responseURL: string}
        config: {method: string; url: string}
    }
    config?: {method: string; url: string}
    /** Set when the request left this page's origin: a 401 from elsewhere is not a lost session. */
    crossOrigin?: boolean
    __kestra_handled?: boolean
}

/**
 * Keeps a failure out of the global error toast. The toast is deferred past the caller's `catch`,
 * so calling this there, even after an async hop, is enough; the caller reports it instead.
 */
export function handled(error: unknown) {
    if (error && typeof error === "object") {
        (error as {__kestra_handled?: boolean}).__kestra_handled = true
    }
}

/** {@link handled} when the status is one the caller expects, telling whether it was. */
export function handledIf(error: unknown, expectedStatuses: number[]): boolean {
    const err = error as {status?: number; response?: {status?: number}} | undefined
    const status = err?.status ?? err?.response?.status
    if (status === undefined || !expectedStatuses.includes(status)) return false
    handled(error)
    return true
}

/**
 * Whether this failure raises the global error toast, so a caller that reports failures itself can
 * skip the ones already on screen. A 400 or a 401 is left to the caller, as is a failure with no
 * response body.
 */
export function isReportedCentrally(error: KestraHttpError): boolean {
    if (error.__kestra_handled) return false
    return error.status !== 401 && error.status !== 400 && Boolean(error.response?.data)
}

/**
 * Rebuilds an axios-like `data` object from an Error the SDK flattened a non-problem body onto. Only
 * reached for responses from outside the API surface.
 */
function legacyData(error: KestraHttpError): Record<string, unknown> {
    const data: Record<string, unknown> = {message: error.message}
    for (const key of Object.keys(error)) {
        if (key !== "status" && key !== "message" && key !== "problem") {
            data[key] = Reflect.get(error, key)
        }
    }
    return data
}

export interface KestraHttpOptions {
    router?: Router
    coreStore?: {message: unknown}
    beforeLogout?: () => void
    isLoggedIn?: () => boolean
    onError?: (error: unknown) => void
    onUnauthorized?: (navigateToLogin: () => void, error: KestraHttpError) => Promise<boolean> | boolean | void
}

type AsyncMethod = (...args: never[]) => Promise<unknown>
type StreamMethod = (url: string, data?: unknown, config?: Record<string, unknown>) => Promise<unknown>
type WithAuthRetryParams<Args extends unknown[], Return> = (...args: Args) => Promise<Return>;

export function setupKestraHttp(
    clientConfig: Record<string, unknown> = {},
    options: KestraHttpOptions = {},
): ReturnType<typeof configureClient> {
    const {
        router,
        coreStore,
        beforeLogout,
        isLoggedIn = () => false,
        onError = (error: unknown) => {
            if (!coreStore) return
            const kestraError = error as KestraHttpError
            coreStore.message = {
                variant: "error",
                problem: kestraError.problem,
                status: kestraError.response?.status,
                request: {
                    method: kestraError.response?.config.method ?? "GET",
                    url: kestraError.response?.config.url ?? "unknown url",
                },
            }
        },
        onUnauthorized = (navigate: () => void) => {
            beforeLogout?.()
            navigate()
            return false
        },
    } = options

    function navigateToLogin() {
        if (!router) return
        const currentPath = window.location.pathname
        router.push({
            name: "login",
            query: currentPath.includes("/login") ? {} : {from: currentPath},
        })
    }

    function handleErrorCentrally(error: KestraHttpError): KestraHttpError {
        setTimeout(() => {
            if (!isReportedCentrally(error)) return

            if (error.status === 404) {
                // A 404 is reported where it happened rather than by swapping the page for the
                // not-found screen: that hid which request failed and left no way back.
                console.error(`${(error.config?.method ?? "GET").toUpperCase()} ${error.config?.url ?? ""} failed with 404`, error)
            }
            onError(error)
        }, 0)

        return error
    }

    function withAuthRetry<Args extends unknown[], Return>(fn: WithAuthRetryParams<Args, Return>): WithAuthRetryParams<Args, Return> {
        return async (...args: Args) => {
            const wasLoggedIn = isLoggedIn()
            try {
                return await fn(...args)
            } catch (error) {
                const kestraError = error as KestraHttpError
                if (kestraError.status === 401 && !kestraError.crossOrigin) {
                    if (!isLoggedIn()) {
                        const shouldRetry = await onUnauthorized(navigateToLogin, kestraError)
                        if (shouldRetry) return fn(...args)
                    } else if (!wasLoggedIn) {
                        return fn(...args)
                    }
                }
                throw error
            }
        }
    }

    const client = configureClient(clientConfig)

    const sse: unknown = Reflect.get(client, "sse")
    if (typeof sse === "object" && sse !== null) {
        for (const method of Object.keys(sse)) {
            const streamFn: unknown = Reflect.get(sse, method)
            if (typeof streamFn !== "function") continue
            const bound = streamFn.bind(sse)
            Reflect.set(sse, method, (streamOptions: Record<string, unknown>) => bound({...streamOptions, [SKIP_PROGRESS]: true}))
        }
    }

    const interceptRequest = (request: Request, opts: unknown) => {
        if (typeof document !== "undefined" && !skipProgress(opts)) initProgress()
        if (!isSameOrigin(request)) return request
        const headers = new Headers(request.headers)
        headers.set("X-Requested-With", "XMLHttpRequest")
        return new Request(request, {headers})
    }

    const interceptResponse = (response: Response, request: Request | undefined, opts: unknown) => {
        if (isKestraApiRequest(request)) {
            markServerReachable()
            if (isReauthOpen()) void recheckReauth()
        }
        if (!skipProgress(opts)) increaseProgress()
        return response
    }

    const interceptError = (error: unknown, response: Response | undefined, request: Request | undefined, opts: unknown) => {
        const kestraError = error as KestraHttpError
        if (!response) {
            const aborted = request?.signal?.aborted || kestraError.name === "AbortError"
            if (!aborted && isKestraApiRequest(request)) markServerUnreachable()
            if (!skipProgress(opts)) increaseProgress()
            return kestraError
        }
        if (isKestraApiRequest(request)) {
            const fromGateway = GATEWAY_STATUSES.has(response.status) && !response.headers.get("content-type")?.includes("json")
            if (fromGateway) markServerUnreachable()
            else markServerReachable()
        }

        // An API error is a problem document, and `response.data` IS that document — the same value the
        // useClient facade attaches, so both call paths finally expose one identical shape. Anything else
        // came from outside the API surface (Micronaut's own responses, the Apps error layout, plain text);
        // keep reconstructing those from the flattened Error so they still reach their call sites.
        const problem = asProblem(kestraError)
        const data: unknown = problem ?? legacyData(kestraError)

        const responseHeaders: Record<string, string> = {}
        response.headers.forEach((value, key) => {responseHeaders[key] = value})

        kestraError.problem = problem
        kestraError.response = {
            data,
            status: response.status,
            statusText: response.statusText,
            headers: responseHeaders,
            request: {responseURL: response.url},
            config: {
                method: request?.method ?? "",
                url: request?.url ?? "",
            },
        }
        kestraError.config = kestraError.response.config
        if (request && !isSameOrigin(request)) kestraError.crossOrigin = true

        // A 400 rejects like any other error, so `instanceof Error`, `.status` and `.response` all hold on
        // the status the bulk endpoints use. handleErrorCentrally still keeps it out of the global toast.
        return handleErrorCentrally(kestraError)
    }

    client.interceptors.request.use(interceptRequest)
    client.interceptors.response.use(interceptResponse)
    client.interceptors.error.use(interceptError)

    // Orval spike: its client gets the same three handlers, so both generated clients behave alike while they coexist.
    const orval = configureOrvalClient({
        baseUrl: typeof clientConfig.baseUrl === "string" ? clientConfig.baseUrl : undefined,
        retry: (send) => withAuthRetry(send)(),
    })
    orval.request.push((request, context) => interceptRequest(request, {[SKIP_PROGRESS]: context.eventStream}))
    orval.response.push((response, request, context) => interceptResponse(response, request, {[SKIP_PROGRESS]: context.eventStream}))
    orval.error.push((error, response, request, context) => interceptError(error, response, request, {[SKIP_PROGRESS]: context.eventStream}))

    for (const target of [client, useClient()]) {
        for (const method of ["get", "post", "put", "patch", "delete", "request", "stream"]) {
            const original: unknown = Reflect.get(target, method)
            if (typeof original !== "function") continue
            let fn: AsyncMethod = original.bind(target)
            // stream() reads an open body (SSE and similar). Opt it out of the page loader, same as generated `sse` methods.
            if (method === "stream") {
                const inner: StreamMethod = original.bind(target)
                fn = (url: string, data?: unknown, config: Record<string, unknown> = {}) =>
                    inner(url, data, {...config, [SKIP_PROGRESS]: true})
            }
            Reflect.set(target, method, withAuthRetry(fn))
        }
    }

    router?.beforeEach(() => {
        if (pendingRoute) requestsTotal--
        pendingRoute = true
        initProgress()
    })
    router?.afterEach(() => {
        if (pendingRoute) {
            increaseProgress()
            pendingRoute = false
        }
    })
    // A thrown guard error or failed async-component import rejects the navigation
    // without ever calling afterEach, leaving requestsTotal permanently ahead and the
    // loading bar stuck - settle the counter here too, same as afterEach does.
    router?.onError(() => {
        if (pendingRoute) {
            increaseProgress()
            pendingRoute = false
        }
    })

    return client
}

/**
 * The generated SSE endpoints declare their stream as `Event<T>` envelopes (`{data: T, id, name, ...}`), but the
 * SDK client yields only the parsed `data` of each event. This is the one place that states the real shape, and
 * the constraint on `stream` keeps the call sites checked against the declared envelope.
 */
export function sseData<T>(stream: AsyncIterable<{data: T}>): AsyncIterable<T> {
    return stream as unknown as AsyncIterable<T>
}
