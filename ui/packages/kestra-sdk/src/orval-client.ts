import {KestraProblemError, isProblemDetail, type ProblemDetail} from "@kestra-io/hey-api-plugin/runtime"
import {resolveTenant} from "./openapi/sdk/shared.gen"

const EVENT_STREAM = "text/event-stream"
const BODY_METHODS = new Set(["POST", "PUT", "PATCH"])

/** The entries of `source` under `keys`, which is how a flat parameter object is split by location. */
export function pick<T extends object, K extends keyof T>(source: T | undefined, keys: readonly K[]): Pick<T, K> {
    const picked = {} as Pick<T, K>
    for (const key of keys) if (source?.[key] !== undefined) picked[key] = source[key]
    return picked
}

export {resolveTenant}

/** Per-call options of the SDK contract: `fetch` options plus the two the hey-api client understood and the app passes. */
export type KestraCallOptions = RequestInit & {
    /** Aborts the request after this many milliseconds. */
    timeout?: number
    /** Reads the response this way whatever its content type. */
    parseAs?: "json" | "text" | "blob"
}

export interface OrvalRequestContext {
    /** True for a `text/event-stream` request, which stays open and should not drive a page loader. */
    eventStream: boolean
}

export type OrvalRequestHook = (request: Request, context: OrvalRequestContext) => Request | Promise<Request>
export type OrvalResponseHook = (response: Response, request: Request, context: OrvalRequestContext) => Response | Promise<Response>
export type OrvalErrorHook = (error: unknown, response: Response | undefined, request: Request, context: OrvalRequestContext) => unknown

export interface OrvalClientConfig {
    baseUrl?: string
    fetch?: typeof globalThis.fetch
    /** Wraps every non-streaming call, so the app can replay one after signing in again. */
    retry?: <T>(send: () => Promise<T>) => Promise<T>
}

const config: OrvalClientConfig = {}

export const orvalInterceptors = {
    request: [] as OrvalRequestHook[],
    response: [] as OrvalResponseHook[],
    error: [] as OrvalErrorHook[],
}

/** Sets the base URL and drops every interceptor, like `configureClient` does for the hey-api client. */
export function configureOrvalClient(clientConfig: OrvalClientConfig = {}): typeof orvalInterceptors {
    config.baseUrl = clientConfig.baseUrl
    config.fetch = clientConfig.fetch
    config.retry = clientConfig.retry
    orvalInterceptors.request.length = 0
    orvalInterceptors.response.length = 0
    orvalInterceptors.error.length = 0
    return orvalInterceptors
}

/** Multipart encoder: the API reads execution inputs as parts keyed by input id, which the spec declares as an array of files. */
export function kestraFormData<Body>(body: Body): FormData {
    if (body instanceof FormData) return body
    const formData = new FormData()
    for (const [key, value] of Object.entries(body ?? {})) {
        if (value === undefined || value === null) continue
        formData.append(key, value instanceof Blob ? value : typeof value === "object" ? JSON.stringify(value) : String(value))
    }
    return formData
}

function isEventStreamRequest(headers: Headers): boolean {
    return headers.get("accept")?.split(";", 1)[0]?.trim().toLowerCase() === EVENT_STREAM
}

function resolveUrl(url: string): string {
    return `${config.baseUrl ?? ""}${url}`
}

async function readBody(response: Response, parseAs?: KestraCallOptions["parseAs"]): Promise<unknown> {
    if (response.status === 204 || response.status === 205) return undefined
    if (parseAs === "text") return response.text()
    if (parseAs === "blob") return response.blob()
    const contentType = response.headers.get("content-type") ?? ""
    if (contentType.includes("json")) {
        const text = await response.text()
        return text === "" ? undefined : JSON.parse(text)
    }
    if (contentType.startsWith("text/") || contentType.includes("yaml")) return response.text()
    if (contentType === "") return (await response.text()) || undefined
    return response.blob()
}

function toError(body: unknown, response: Response): Error {
    const status = response.status
    if (response.headers.get("content-type")?.includes("application/problem+json") || isProblemDetail(body)) {
        return new KestraProblemError(body as ProblemDetail & Record<string, unknown>, status)
    }
    const fields = body !== null && typeof body === "object" ? body as Record<string, unknown> : undefined
    const raw = (typeof body === "string" && body) || (typeof fields?.message === "string" && fields.message) || response.statusText || "Request failed"
    return Object.assign(new Error(raw.startsWith(String(status)) ? raw : `${status} ${raw}`), fields, {status})
}

async function reject(error: unknown, response: Response | undefined, request: Request, context: OrvalRequestContext): Promise<never> {
    let current = error
    for (const hook of orvalInterceptors.error) current = await hook(current, response, request, context)
    throw current
}

/**
 * Orval mutator: the Kestra base URL, tenant, headers and error shape on top of `fetch`.
 * A `text/event-stream` request resolves to the unread `Response`, which the generated stream parses itself.
 */
export function kestraFetch<T>(url: string, options: KestraCallOptions = {}): Promise<T> {
    const headers = new Headers(options.headers)
    const context: OrvalRequestContext = {eventStream: isEventStreamRequest(headers)}
    const send = () => sendRequest<T>(url, options, headers, context)
    return config.retry && !context.eventStream ? config.retry(send) : send()
}

async function sendRequest<T>(url: string, {timeout, parseAs, ...init}: KestraCallOptions, headers: Headers, context: OrvalRequestContext): Promise<T> {
    const options: RequestInit = timeout === undefined ? init : {...init, signal: init.signal ? AbortSignal.any([init.signal, AbortSignal.timeout(timeout)]) : AbortSignal.timeout(timeout)}
    const method = (options.method ?? "GET").toUpperCase()
    const isFormData = typeof FormData !== "undefined" && options.body instanceof FormData
    // Kestra requires a JSON content type on every POST/PUT/PATCH, even without a body.
    if (BODY_METHODS.has(method) && !headers.has("content-type") && !isFormData) headers.set("content-type", "application/json")

    let request = new Request(resolveUrl(url), {...options, headers})
    for (const hook of orvalInterceptors.request) request = await hook(request, context)

    let response: Response
    try {
        response = await (config.fetch ?? globalThis.fetch)(request)
    } catch (error) {
        return reject(error, undefined, request, context)
    }
    for (const hook of orvalInterceptors.response) response = await hook(response, request, context)

    // Returned unread whatever its status: the generated stream owns its body, its errors and its reconnects.
    if (context.eventStream) return response as T
    if (!response.ok) return reject(toError(await readBody(response).catch(() => undefined), response), response, request, context)
    return await readBody(response, parseAs) as T
}
