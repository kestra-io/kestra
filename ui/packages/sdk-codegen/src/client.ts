import {EnterpriseFeatureError, SdkVersionMismatchError, type EnterpriseFeatureConfig} from "./errors"
import {KestraProblemError, isProblemDetail, type ProblemDetail} from "./problem"
import {serializeKestraQuery} from "./query"
import {withEventEnvelope} from "./sse"

/** Response header set by a Kestra server on every 404, naming its edition ("OSS" or "EE"). */
const EDITION_HEADER = "X-Kestra-Edition"
/** Response header set on every 404: "true" when the request matched a route, so the 404 is a real lookup miss. */
const ROUTE_MATCHED_HEADER = "X-Kestra-Route-Matched"
const EVENT_STREAM = "text/event-stream"
const BODY_METHODS = new Set(["POST", "PUT", "PATCH"])

/** Per-call options of every SDK operation: `fetch` options plus a timeout and a forced response reader. */
/** Headers of one call. A header set to null or undefined is not sent. */
export type KestraHeaders = HeadersInit | Record<string, string | null | undefined>

export type KestraCallOptions = Omit<RequestInit, "headers"> & {
    headers?: KestraHeaders
    /** Aborts the request after this many milliseconds. */
    timeout?: number
    /** Reads the response this way whatever its content type. */
    parseAs?: "json" | "text" | "blob"
    fetch?: typeof globalThis.fetch
}

/** What `client.request` takes and every interceptor receives: the call options and the request URL. */
export type KestraRequestOptions = KestraCallOptions & {
    url: string
    /** The templated OpenAPI path of a generated operation, e.g. "/api/v1/{tenant}/flows/search". */
    route?: string
    /** The content type of a generated operation's body when the call cannot show it: a multipart route called without parts. */
    bodyType?: string
    [key: string]: unknown
}

export interface KestraClientConfig {
    baseUrl?: string
    fetch?: typeof globalThis.fetch
    querySerializer?: (query: Record<string, unknown>) => string
    headers?: HeadersInit
    credentials?: RequestCredentials
    [key: string]: unknown
}

export type RequestInterceptor = (request: Request, options: KestraRequestOptions) => Request | Promise<Request>
export type ResponseInterceptor = (response: Response, request: Request, options: KestraRequestOptions) => Response | Promise<Response>
export type ErrorInterceptor = (error: unknown, response: Response | undefined, request: Request, options: KestraRequestOptions) => unknown

export interface Interceptors<Interceptor> {
    fns: Interceptor[]
    use(fn: Interceptor): number
    clear(): void
}

export interface KestraClient {
    getConfig(): KestraClientConfig
    setConfig(config: KestraClientConfig): KestraClientConfig
    buildUrl(options: {baseUrl?: string; url: string; query?: Record<string, unknown>}): string
    /** Sends one call and resolves to its parsed body, or throws the normalized error. */
    request<T = unknown>(options: KestraRequestOptions): Promise<T>
    sse: {
        /** Sends a `text/event-stream` call and resolves to the open `Response`, each event wrapped in its envelope. */
        request(options: KestraRequestOptions): Promise<Response>
    }
    interceptors: {
        request: Interceptors<RequestInterceptor>
        response: Interceptors<ResponseInterceptor>
        error: Interceptors<ErrorInterceptor>
    }
}

function interceptors<Interceptor>(): Interceptors<Interceptor> {
    const fns: Interceptor[] = []
    return {
        fns,
        use: (fn) => fns.push(fn) - 1,
        clear: () => { fns.length = 0 },
    }
}

let enterpriseFeature: EnterpriseFeatureConfig | undefined
let config: KestraClientConfig = {}

async function readBody(response: Response, parseAs?: KestraCallOptions["parseAs"]): Promise<unknown> {
    if (response.status === 204 || response.status === 205 || response.headers.get("content-length") === "0") return undefined
    if (parseAs === "text") return response.text()
    if (parseAs === "blob") return response.blob()
    const contentType = response.headers.get("content-type") ?? ""
    // `application/json` and `application/problem+json`, not `application/x-ndjson`.
    if (parseAs === "json" || /[/+]json\b/.test(contentType)) {
        const text = await response.text()
        return text === "" ? undefined : JSON.parse(text)
    }
    if (contentType.startsWith("text/") || contentType.includes("yaml")) return response.text()
    if (contentType === "") return (await response.text()) || undefined
    return response.blob()
}

async function readErrorBody(response: Response): Promise<unknown> {
    const text = await response.text().catch(() => "")
    try {
        return JSON.parse(text)
    } catch {
        return text
    }
}

/** The error a failed response is thrown as: a problem document, an Enterprise-only route, or the body flattened onto an Error. */
export function toKestraError(body: unknown, response: Response, request: Request, options: {route?: string} = {}): Error {
    const status = response.status
    // The route-matched and edition headers tell an EE-only route apart from a real not-found.
    if (status === 404 && enterpriseFeature && options.route && response.headers.get(ROUTE_MATCHED_HEADER) !== "true") {
        const match = enterpriseFeature.matchRoute(request.method, options.route)
        if (match && response.headers.get(EDITION_HEADER) === "EE") return new SdkVersionMismatchError({feature: match.feature, status})
        if (match) {
            return new EnterpriseFeatureError({
                feature: match.feature,
                docsUrl: enterpriseFeature.docsUrl(match.feature),
                contactSalesUrl: enterpriseFeature.contactSalesUrl(match.feature),
                status,
            })
        }
    }
    if (response.headers.get("content-type")?.includes("application/problem+json") || isProblemDetail(body)) {
        return new KestraProblemError(body as ProblemDetail & Record<string, unknown>, status)
    }
    // A body from outside the API surface (a proxy, plain text) is flattened onto an Error.
    const fields = body !== null && typeof body === "object" ? body as Record<string, unknown> : undefined
    const raw =
        (typeof body === "string" && body) ||
        (typeof fields?.message === "string" && fields.message) ||
        (typeof fields?.detail === "string" && fields.detail) ||
        (typeof fields?.title === "string" && fields.title) ||
        response.statusText ||
        "Request failed"
    const hasStatusPrefix = raw === String(status) || raw.startsWith(`${status} `) || raw.startsWith(`${status}:`)
    const error = new Error()
    if (fields) Object.assign(error, fields)
    error.message = hasStatusPrefix ? raw : `${status} ${raw}`
    return Object.assign(error, {status})
}

/** Sets the headers Kestra expects and the caller left out: a JSON content type on writes, an Accept matching the reader. */
export function applyKestraHeaders(headers: Headers, {method, body, parseAs, bodyType}: {method: string; body?: unknown; parseAs?: string; bodyType?: string}): Headers {
    // A multipart route rejects a JSON content type, with or without parts.
    const isFormData = bodyType === "multipart/form-data" || (typeof FormData !== "undefined" && body instanceof FormData)
    // Kestra requires a JSON content type on every POST/PUT/PATCH, even without a body.
    if (BODY_METHODS.has(method.toUpperCase()) && !headers.has("content-type") && !isFormData) headers.set("content-type", "application/json")
    if (headers.has("accept")) return headers
    // Errors are served as problem+json, and Kestra answers 403 when Accept excludes the produced type.
    if (parseAs === "blob") headers.set("accept", "application/octet-stream, application/problem+json")
    if (parseAs === "text") headers.set("accept", "text/csv, text/plain, text/json, application/json, application/octet-stream, application/problem+json")
    return headers
}

async function send(options: KestraRequestOptions, eventStream: boolean): Promise<unknown> {
    const {url, route, timeout, parseAs, bodyType, fetch: callFetch, ...init} = options
    const headers = new Headers(config.headers)
    for (const [key, value] of Object.entries(sentHeaders(init.headers) ?? {})) headers.set(key, value)
    const method = (init.method ?? "GET").toUpperCase()
    applyKestraHeaders(headers, {method, body: init.body, parseAs, bodyType})

    const signal = timeout === undefined ? init.signal : init.signal ? AbortSignal.any([init.signal, AbortSignal.timeout(timeout)]) : AbortSignal.timeout(timeout)
    const hookOptions: KestraRequestOptions = {...options, url: route ?? url}
    let request = new Request(`${config.baseUrl ?? ""}${url}`, {
        ...(config.credentials ? {credentials: config.credentials} : {}),
        ...init as RequestInit,
        method,
        headers,
        signal,
    })
    for (const hook of client.interceptors.request.fns) request = await hook(request, hookOptions)

    const reject = async (error: unknown, response: Response | undefined): Promise<never> => {
        let current = error
        for (const hook of client.interceptors.error.fns) current = await hook(current, response, request, hookOptions)
        throw current
    }

    let response: Response
    try {
        response = await (callFetch ?? config.fetch ?? globalThis.fetch)(request)
    } catch (error) {
        return reject(error, undefined)
    }
    for (const hook of client.interceptors.response.fns) response = await hook(response, request, hookOptions)

    if (!response.ok) {
        const error = toKestraError(await readErrorBody(response), response, request, {route})
        // Orval's reader retries a reconnection the mutator rejects unless the error carries this marker.
        if (eventStream && isFinalStatus(response.status)) Object.assign(error, {orvalSseFatal: true})
        return reject(error, response)
    }
    return eventStream ? withEventEnvelope(response) : readBody(response, parseAs)
}

function isFinalStatus(status: number): boolean {
    return status >= 400 && status < 500 && status !== 408 && status !== 429
}

/** The one client of an SDK build: its configuration, its interceptors and the request every operation goes through. */
export const client: KestraClient = {
    getConfig: () => config,
    setConfig(next) {
        config = {...config, ...next}
        return config
    },
    buildUrl({baseUrl = config.baseUrl ?? "", url, query}) {
        const search = query ? (config.querySerializer ?? serializeKestraQuery)(query) : ""
        return `${baseUrl}${url}${search ? `?${search}` : ""}`
    },
    request: <T>(options: KestraRequestOptions) => send(options, false) as Promise<T>,
    sse: {
        request: (options) => send(options, true) as Promise<Response>,
    },
    interceptors: {
        request: interceptors<RequestInterceptor>(),
        response: interceptors<ResponseInterceptor>(),
        error: interceptors<ErrorInterceptor>(),
    },
}

/**
 * Builds `configureClient` for an SDK: it drops every interceptor, applies the configuration and returns the client.
 * `enterprise` makes a 404 on an Enterprise-only route throw an {@link EnterpriseFeatureError}.
 */
export function createConfigureClient(enterprise?: EnterpriseFeatureConfig) {
    return function configureClient(clientConfig: KestraClientConfig = {}): KestraClient {
        enterpriseFeature = enterprise
        client.interceptors.request.clear()
        client.interceptors.response.clear()
        client.interceptors.error.clear()
        config = {...clientConfig}
        return client
    }
}

function isEventStream(headers: KestraHeaders | undefined): boolean {
    return new Headers(sentHeaders(headers)).get("accept")?.split(";", 1)[0]?.trim().toLowerCase() === EVENT_STREAM
}

/** Orval mutator: every generated operation calls it, and it hands the call to the configured client. */
export function kestraFetch<T>(url: string, options: KestraCallOptions = {}): Promise<T> {
    const request: KestraRequestOptions = {...options, url}
    // Looked up on each call, so a wrapper installed on `client.request` (an auth replay) applies.
    return (isEventStream(options.headers) ? client.sse.request(request) : client.request(request)) as Promise<T>
}

/** Orval query serializer: the client's `querySerializer` when one is configured, the Kestra one otherwise. */
export function kestraQuerySerializer(query: Record<string, unknown> | undefined): string {
    return (config.querySerializer ?? serializeKestraQuery)(query ?? {})
}

/** Multipart encoder: one part per key, which is how the API reads execution inputs and uploaded files. */
export function kestraFormData<Body>(body: Body): FormData {
    if (body instanceof FormData) return body
    const formData = new FormData()
    for (const [key, value] of Object.entries(body ?? {})) {
        if (value === undefined || value === null) continue
        formData.append(key, value instanceof Blob ? value : typeof value === "object" ? JSON.stringify(value) : String(value))
    }
    return formData
}

/** The entries of `source` under `keys`, which is how a flat parameter object is split by location. */
export function pick<T extends object, K extends keyof T>(source: T | undefined, keys: readonly K[]): Pick<T, K> {
    const picked = {} as Pick<T, K>
    for (const key of keys) if (source?.[key] !== undefined) picked[key] = source[key]
    return picked
}

const QUERY_PASSTHROUGH = "$query_"

/** The query of a flat parameter object: its declared keys, plus any `$query_<name>` key, sent as `<name>` untouched. */
export function pickQuery<T extends object, K extends keyof T>(source: T | undefined, keys: readonly K[]): Pick<T, K> {
    const picked: Record<string, unknown> = pick(source, keys)
    for (const [key, value] of Object.entries(source ?? {})) {
        if (key.startsWith(QUERY_PASSTHROUGH) && value !== undefined) picked[key.slice(QUERY_PASSTHROUGH.length)] = value
    }
    return picked as Pick<T, K>
}

/** The call options of a generated operation, with its route template and the reader its response needs. */
function sentHeaders(headers: KestraHeaders | undefined): Record<string, string> | undefined {
    if (!headers) return undefined
    const entries = headers instanceof Headers || Array.isArray(headers) ? [...new Headers(headers)] : Object.entries(headers)
    return Object.fromEntries(entries.filter((entry): entry is [string, string] => entry[1] != null))
}

export interface OperationHint {
    parseAs?: KestraCallOptions["parseAs"]
    accept?: string
    bodyType?: string
}

export function operationOptions<Options extends KestraCallOptions>(
    options: Options | undefined,
    route: string,
    {parseAs, accept, bodyType}: OperationHint = {},
): Omit<Options, "headers"> & {headers?: HeadersInit} {
    const sent = sentHeaders(options?.headers)
    const headers = accept ? {Accept: accept, ...sent} : sent
    return {...options, route, headers, ...(bodyType ? {bodyType} : {}), ...(parseAs && !options?.parseAs ? {parseAs} : {})} as unknown as Omit<Options, "headers"> & {headers?: HeadersInit}
}

let selectedTenant = "main"

export function setSelectedTenant(tenant: string): void {
    selectedTenant = tenant
}

export function resolveTenant(tenant?: string): string {
    return tenant ?? selectedTenant
}

export function addTenantToParameters<Parameters>(parameters: Parameters): Parameters & {tenant: string} {
    return {tenant: selectedTenant, ...parameters}
}
