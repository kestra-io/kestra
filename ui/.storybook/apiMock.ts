// Storybook/Vitest API double.
//
// WHY THIS EXISTS
// ---------------
// There is no backend behind Storybook, yet almost every component tree issues HTTP calls. Before
// this module the only stub was an axios adapter, which covered just the few files in src/ that
// imported axios. Everything is fetch-based now:
//
//   * the generated SDK (packages/kestra-sdk/src/openapi/*) resolves
//     `options.fetch ?? _config.fetch ?? globalThis.fetch` per request (openapi/client/client.gen.ts),
//   * the axios-like facade (packages/kestra-sdk/src/client-facade.ts) calls bare global `fetch`.
//
// `setMockClient()` only swaps the FACADE's methods, so every generated-SDK call used to escape to
// the Vitest browser dev server. That is where the storybook warnings came from: a GET came back 200
// with a non-JSON body, hey-api's `parseAs: "auto"` handed the store the body as TEXT (hence
// `[Vue warn] Invalid prop "plugins". Expected Array, got String`), and a POST 404'd into a thrown
// error that surfaced as `[FederatedModule] Failed to load plugin UI manifest` plus anonymous
// `PromiseRejectionEvent`s, often after the story had already finished ("unknown test").
//
// So the interception has to happen at the fetch layer, which is what this module does. It is
// imported FIRST by both `preview.ts` (dev Storybook + tests) and `vitest.setup.ts` (tests only) and
// deliberately imports nothing from `src/` or the SDK: pulling either in would evaluate
// `override/utils/route.ts` and the SDK client before the patch is installed.
//
// Writing a story stays cheap: an API route with no handler still answers, with an empty array, so
// nothing throws. But it is never silent — the route, the story that hit it and the URL are logged
// once per story, so a blank-looking story is traceable to the missing mock in one line instead of
// surfacing as an HTML-string-shaped prop three components deep.

import type {AxiosLikeResponse} from "@kestra-io/kestra-sdk"

declare global {
    interface Window {
        __kestraRejectionReporter?: boolean
    }
}

export type ApiRouteContext = {body?: unknown; query: URLSearchParams}

/** A payload, or a function of the request context returning one. */
type ApiRouteHandler = ((context: ApiRouteContext) => unknown) | unknown

type ApiRouteHandlers = Record<string, ApiRouteHandler>

type RoutePattern = {key: string; segments: string[]}

type MockedFetch = typeof fetch & {__kestraApiMock?: boolean}

const API_MARKER = "/api/v1"
const PUBLIC_API_ORIGIN = "https://api.kestra.io"

/**
 * Payloads for the API routes stories actually reach, keyed by `METHOD <path from /api/v1 onward>`.
 *
 * Paths are matched prefix-agnostically (see `apiPath`), so the tenant-scoped `/api/v1/main/flows`
 * (route.ts `basePath()`) and the tenant-less `/api/v1/plugins` (`basePathWithoutTenant()`) are keyed
 * the same way, and it makes no difference whether the caller built an absolute or a relative URL.
 *
 * A `:name` segment matches any single segment and a trailing `*` matches the rest of the path, so
 * path parameters are covered. Exact keys win over patterned ones. A value may be a plain payload or
 * a `(context) => payload` function.
 *
 * Empty-but-correctly-SHAPED payloads matter: an object where a store expects an array is what turns
 * a missing mock into a `TypeError: data.map is not a function` deep inside a component. Each shape
 * below is the endpoint's `200` type from packages/kestra-sdk/src/openapi/types.gen.ts.
 */
const HANDLERS: ApiRouteHandlers = {
    // --- plugins ------------------------------------------------------------------------------
    "GET /plugins": {results: [], total: 0},
    "GET /plugins/groups/subgroups": [],
    "GET /plugins/icons": {},
    "GET /plugins/icons/groups": {},
    "GET /plugins/icons/:cls": {icon: null},
    "GET /plugins/inputs": [],
    "GET /plugins/triggers": {results: [], total: 0},
    "GET /plugins/schemas/:type": {},
    "GET /plugins/:cls": {},
    "GET /plugins/ticketing-systems": {results: [], total: 0},
    "POST /plugins/pluginUiManifest": {manifest: {}},

    // --- flows --------------------------------------------------------------------------------
    "GET /flows/:namespace": [],
    "GET /flows/:namespace/:id/revisions": [],
    "GET /flows/:namespace/:id/dependencies": {nodes: [], edges: []},
    "POST /flows/validate/task": {index: 0},

    // --- namespaces ---------------------------------------------------------------------------
    "POST /namespaces/autocomplete": [],
    "GET /namespaces/search": {results: [], total: 0},
    "GET /namespaces/:namespace/files/directory": [],
    "GET /namespaces/:namespace/files/search": [],
    "GET /namespaces/:namespace/kv/inheritance": [],
    "GET /namespaces/:namespace/inherited-secrets": {},
    "GET /kv": {results: [], total: 0},

    // --- executions ---------------------------------------------------------------------------
    "GET /executions/search": {results: [], total: 0},
    "GET /executions/namespaces/:namespace/flows/:flowId/average-duration": {avgDurationMs: null, count: 0},
    "GET /outputs/tasks/:executionId": [],
    "GET /outputs/executions/:executionId": {},

    // --- dashboards & misc --------------------------------------------------------------------
    "POST /dashboards/charts/preview": {results: [], total: 0},
    "GET /concurrency-limit/search": {results: [], total: 0},
}

/**
 * Patterned route keys (those containing a `:param` or trailing `*`), pre-split into segments.
 * Sorted with the most segments first so the most specific pattern wins.
 */
function buildPatterns(handlers: ApiRouteHandlers): RoutePattern[] {
    return Object.keys(handlers)
        .filter((key) => key.includes("/:") || key.endsWith("*"))
        .map((key) => ({key, segments: key.split("/")}))
        .sort((a, b) => b.segments.length - a.segments.length)
}

const PATTERNS = buildPatterns(HANDLERS)

// Handlers registered by the CURRENT story; cleared by beginStoryScope so nothing leaks across stories.
let storyHandlers: ApiRouteHandlers = {}
let storyPatterns: RoutePattern[] = []

/**
 * Register handlers for the current story only, taking precedence over the global map — same
 * key/payload contract as {@link HANDLERS}. Call it from a story file's `beforeEach` (which runs
 * after the preview-level `beforeEach` has reset the previous story's registration). This is the
 * story-side mock the warning below refers to: story files share one iframe (`isolate: false`), so a
 * `vi.mock()` in one of them would leak into the files after it, and per-story data comes in here.
 */
export function mockStoryApiRoutes(handlers: ApiRouteHandlers): void {
    Object.assign(storyHandlers, handlers)
    storyPatterns = buildPatterns(storyHandlers)
}

function matchesPattern(segments: string[], requestSegments: string[]): boolean {
    for (let i = 0; i < segments.length; i++) {
        const segment = segments[i]
        if (segment === "*") return true
        if (i >= requestSegments.length) return false
        if (segment.startsWith(":")) continue
        if (segment !== requestSegments[i]) return false
    }
    return segments.length === requestSegments.length
}

/**
 * The `/api/v1`-onward portion of a URL, or `undefined` when the URL is not an API call.
 * Matching on `URL.pathname` (never the raw string) keeps dev-server routes — `/@vite/`, `/@fs/`,
 * `/@id/`, `/__vitest_*`, `/monaco/*` — out of scope: none of them contain `/api/v1`.
 */
function apiPath(rawUrl: string): string | undefined {
    let pathname
    try {
        // blob:/data: URLs (monaco workers) throw or have no meaningful pathname — pass those through.
        pathname = new URL(rawUrl, window.location.href).pathname
    } catch {
        return undefined
    }

    const index = pathname.indexOf(API_MARKER)
    if (index === -1) return undefined

    const path = pathname.slice(index + API_MARKER.length)
    // Drop the tenant segment so `/main/flows/x` and `/flows/x` resolve to the same handler key.
    return path.replace(/^\/main(?=\/|$)/, "")
}

const reported = new Set<string>()
let currentStory = ""

/**
 * Report an API route no handler covers.
 *
 * The request is still answered (a non-2xx would restart the `while (true)` retry loop in the SDK's
 * server-sent-events client and re-create the very rejection cascade this module removes), so this
 * log line is the ONLY signal that a story is rendering against empty data — a story stays cheap to
 * write, but nobody has to guess why it renders blank. De-duplicated per route because a polling
 * store multiplied by 55 story files would flood CI.
 */
function reportUnmocked(key: string, rawUrl: string): void {
    if (reported.has(key)) return
    reported.add(key)
    // console.warn rather than console.error: some CI gates fail a build on console.error.
    // The key is what a handler must be registered under; the raw URL is what was actually called.
    console.warn(
        `[storybook] unmocked API request: ${key} — returning empty data, so this story renders without it.`
        + " Add a handler in .storybook/apiMock.ts (or mock it in the story)."
        + `\n  story: ${currentStory || "unknown"}\n  url:   ${rawUrl}`,
    )
}

/**
 * Scope the reporting to one story: names it in the warnings and clears the de-duplication record,
 * so an unmocked route is attributed to every story it affects rather than only the first.
 */
export function beginStoryScope(label?: string): void {
    currentStory = label ?? ""
    reported.clear()
    storyHandlers = {}
    storyPatterns = []
}

/**
 * Resolve an API call to `{status, data}`. This is the single source of truth shared by the fetch
 * wrapper below and by `mockClientFallback()`, which story-local `setMockClient()` catch-alls use.
 */
export function resolveApiRequest(method: string, rawUrl: string, context: {body?: unknown} = {}): {status: number; data: unknown} {
    const path = apiPath(rawUrl) ?? rawUrl
    const upperMethod = method.toUpperCase()
    const key = `${upperMethod} ${path}`
    const requestSegments = key.split("/")

    // Story-scoped handlers win over the global map; within a scope an exact key wins over a pattern.
    const scopes = [
        {handlers: storyHandlers, patterns: storyPatterns},
        {handlers: HANDLERS, patterns: PATTERNS},
    ]
    for (const {handlers, patterns} of scopes) {
        const matched = key in handlers
            ? key
            : patterns.find(({segments}) => matchesPattern(segments, requestSegments))?.key
        if (matched !== undefined) {
            const handler = handlers[matched]
            const query = new URL(rawUrl, window.location.href).searchParams
            return {status: 200, data: typeof handler === "function" ? handler({...context, query}) : handler}
        }
    }

    reportUnmocked(key, rawUrl)
    // An empty ARRAY, not an empty object: it has `length`, `map`, `filter` and is iterable, so a
    // component that expected a list degrades to "no rows" instead of throwing
    // `TypeError: data.map is not a function` somewhere far from the missing mock. Paged consumers
    // reading `.results` get undefined, which they already guard for. Either way the warning above
    // is the signal — this default only keeps the story renderable.
    return {status: 200, data: []}
}

/** A response for a `setMockClient()` double. The caller picks `T`, as it does against the real client. */
export function mockResponse<T>(data: unknown, status = 200): AxiosLikeResponse<T> {
    return {data: data as T, status, headers: {"content-type": "application/json"}}
}

/**
 * Axios-like adapter over {@link resolveApiRequest}, for stories that install their own
 * `setMockClient()` and need a default for the URIs they don't handle themselves.
 */
export function mockClientFallback<T>(method: string, uri: string, data?: unknown): AxiosLikeResponse<T> & {statusText: string} {
    const {status, data: payload} = resolveApiRequest(method, uri, {body: data})
    return {...mockResponse<T>(payload, status), statusText: "OK"}
}

function jsonResponse({status, data}: {status: number; data: unknown}): Response {
    // Always a real JSON content-type with a non-empty body: with no content-type hey-api's
    // `getParseAs(null)` returns "stream" and hands a ReadableStream to the store, and a 204 or an
    // empty body is special-cased by both parsers into null/{}/response.body.
    return new Response(JSON.stringify(data ?? {}), {
        status,
        statusText: status < 400 ? "OK" : "Error",
        headers: {"content-type": "application/json"},
    })
}

/**
 * The installed wrapper, exported so `preview.ts` can also hand it to `configureClient({fetch})`.
 * The generated SDK resolves `options.fetch ?? _config.fetch ?? globalThis.fetch`, so pinning it
 * there makes the generated-SDK path explicit instead of relying on the global patch alone.
 */
export let apiFetch: typeof fetch

function installFetchMock(): void {
    if ((window.fetch as MockedFetch).__kestraApiMock) {
        apiFetch = window.fetch
        return
    }

    const native = window.fetch.bind(window)

    // A plain function that never touches `this`: the SDK calls its fetch reference UNBOUND
    // (`const _fetch = opts.fetch!; await _fetch(request)`), so a method-style wrapper would break.
    const wrapper: MockedFetch = (input, init) => {
        const isRequest = typeof Request !== "undefined" && input instanceof Request
        const rawUrl = isRequest ? (input as Request).url : String(input)
        const path = apiPath(rawUrl)

        // Anything that is not an API call — Vite's module graph, monaco assets, the storybook and
        // vitest channels — goes to the untouched native fetch.
        if (path === undefined) {
            // kestra.io's public API (feeds, docs, plugin catalog): no story depends on it, so it answers empty.
            if (rawUrl.startsWith(PUBLIC_API_ORIGIN)) return Promise.resolve(jsonResponse({status: 200, data: []}))
            return native(input, init)
        }

        const signal = init?.signal ?? (isRequest ? (input as Request).signal : undefined)
        if (signal?.aborted) {
            return Promise.reject(new DOMException("Aborted", "AbortError"))
        }

        const method = init?.method ?? (isRequest ? (input as Request).method : "GET")
        // `.clone()` so the original body stays intact for anything downstream.
        const bodyPromise = isRequest && (input as Request).body ? (input as Request).clone().text() : Promise.resolve(init?.body)

        return bodyPromise
            .catch(() => undefined)
            .then((body) => resolveApiRequest(method, rawUrl, {body}))
            // Awaited so a handler can return a promise and hold its response until the story releases it.
            .then(async ({status, data}) => jsonResponse({status, data: await data}))
    }

    wrapper.__kestraApiMock = true
    window.fetch = wrapper
    apiFetch = wrapper
}

/**
 * Monaco rejects the pending work of its own `Delayer`s when an editor is disposed ("Canceled:
 * Canceled"), so tearing a story down races monaco's cleanup. It happens entirely inside
 * monaco-editor, is not actionable, and is the only rejection class deliberately dropped here.
 *
 * Both spellings are needed: `/monaco/(esm|min)/vs` is the copy served from public/ at runtime, while
 * `monaco-editor/esm/vs` is what the Vite dev server serves out of node_modules during tests. The
 * previous filter in preview.ts only listed the former, which is why these still reached the log.
 */
const MONACO_STACK = /monaco-editor[/\\]esm[/\\]vs|[/\\]monaco[/\\](esm|min)[/\\]vs/

/**
 * Print what a rejection actually was. Vitest reports an unhandled rejection by logging the event
 * object, which for a `PromiseRejectionEvent` prints as `{isTrusted: true}` — no message, no stack,
 * no way to tell which call failed. This adds the reason (and, for DOM-Event reasons, the element
 * that failed to load), and deliberately does NOT call preventDefault() except for the monaco
 * teardown race above, so vitest still reports everything that could point at a real problem.
 */
function installRejectionReporter(): void {
    if (window.__kestraRejectionReporter) return
    window.__kestraRejectionReporter = true

    window.addEventListener("unhandledrejection", (event) => {
        const reason = event?.reason
        if (typeof reason?.stack === "string" && MONACO_STACK.test(reason.stack)) {
            event.preventDefault()
            return
        }

        if (typeof Event !== "undefined" && reason instanceof Event) {
            const target = reason.target as (EventTarget & {src?: string; currentSrc?: string}) | null
            console.error(`[storybook] unhandled rejection with a DOM ${reason.type} event`, target?.src ?? target?.currentSrc ?? target)
            return
        }

        console.error("[storybook] unhandled rejection:", reason?.stack ?? reason?.message ?? reason)
    })
}

installFetchMock()
installRejectionReporter()
