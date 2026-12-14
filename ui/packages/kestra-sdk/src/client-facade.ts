import {applyKestraHeaders, toKestraError, type KestraRequestOptions} from "@kestra-io/sdk-codegen/runtime"

// App-only half of a Kestra SDK: the axios-like facade behind useClient() and setMockClient().
// It runs the interceptors of the client it is given, so an ad-hoc useClient().get() behaves like a generated call.
// The EE SDK imports this module by relative path and binds it to its own client.

export interface AxiosLikeConfig {
    params?: Record<string, unknown>
    headers?: Record<string, string>
    responseType?: "json" | "text" | "blob"
    timeout?: number
    validateStatus?: (status: number) => boolean
    data?: unknown
    showMessageOnError?: boolean
    ignoreNotFound?: boolean
    __kestraSkipProgress?: boolean
    [key: string]: unknown
}

export interface AxiosLikeResponse<T = unknown> {
    data: T
    status: number
    headers: Record<string, string>
    // Optional so existing setMockClient()/test mocks aren't forced to fabricate one.
    request?: { responseURL: string }
}

export interface StreamConfig {
    headers?: Record<string, string>
    signal?: AbortSignal
}

/** The part of the SDK client this facade reads. */
interface InterceptedClient {
    interceptors: {
        request: { fns: Array<(request: Request, options: KestraRequestOptions) => Request | Promise<Request>> }
        response: { fns: Array<(response: Response, request: Request, options: KestraRequestOptions) => Response | Promise<Response>> }
        // `response` is undefined for a network-level failure (offline, CORS block, abort).
        error: { fns: Array<(error: unknown, response: Response | undefined, request: Request, options: KestraRequestOptions) => unknown> }
    }
}

function withQuery(url: string, params?: Record<string, unknown>): string {
    if (!params) return url
    const search = new URLSearchParams()
    for (const [key, value] of Object.entries(params)) {
        if (value === undefined || value === null) continue
        if (Array.isArray(value)) {
            value.forEach(v => search.append(key, String(v)))
        } else {
            search.append(key, typeof value === "object" ? JSON.stringify(value) : String(value))
        }
    }
    const query = search.toString()
    if (!query) return url
    return url.includes("?") ? `${url}&${query}` : `${url}?${query}`
}

export interface ClientFacade {
    useClient: () => AxiosLikeClient
    setMockClient: (mockClient?: Partial<AxiosLikeClient>) => void
}

export interface AxiosLikeClient {
    defaults: { headers: { common: Record<string, string> } }
    get: <T = unknown>(url: string, config?: AxiosLikeConfig) => Promise<AxiosLikeResponse<T>>
    post: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => Promise<AxiosLikeResponse<T>>
    put: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => Promise<AxiosLikeResponse<T>>
    delete: <T = unknown>(url: string, config?: AxiosLikeConfig) => Promise<AxiosLikeResponse<T>>
    patch: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => Promise<AxiosLikeResponse<T>>
    /**
     * POSTs `data` and resolves with the RAW `Response`, body unconsumed, so callers can read it
     * incrementally — e.g. POST-based SSE streams, which `EventSource` cannot issue. Runs the same
     * shared request/response interceptors as the axios-like methods (CSRF header, progress, any
     * EE additions), so streaming endpoints never need to reimplement that cross-cutting logic.
     * Unlike the axios-like methods, a non-2xx response is RETURNED, not thrown, and HTTP-error
     * interceptors are NOT run: streaming callers own that UX (no global toasts/redirects). A
     * fetch-level failure (abort, offline, CORS) still runs error interceptors — the same catch
     * axios-like methods already have.
     */
    stream: (url: string, data?: unknown, config?: StreamConfig) => Promise<Response>
}

export function createClientFacade(client: InterceptedClient): ClientFacade {
    const commonHeaders: Record<string, string> = {}

    /** Shares client.interceptors.* with configureClient() so ad-hoc useClient() calls get the same behavior as generated endpoint calls. */
    async function axiosLikeRequest<T>(
        method: string,
        url: string,
        data?: unknown,
        config: AxiosLikeConfig = {},
    ): Promise<AxiosLikeResponse<T>> {
        const fullUrl = withQuery(url, config.params)
        const headers = new Headers({...commonHeaders, ...(config.headers ?? {})})
        const isFormData = data instanceof FormData

        let body: BodyInit | undefined
        if (isFormData || data instanceof Blob) {
            body = data
        } else if (data !== undefined) {
            if (typeof data === "string") {
                body = data
            } else {
                body = JSON.stringify(data)
                if (!headers.has("content-type")) {
                    headers.set("content-type", "application/json")
                }
            }
        }

        applyKestraHeaders(headers, {method, body, parseAs: config.responseType})
        const requestInit: RequestInit = {method, headers, body, credentials: "include", redirect: "follow"}
        if (config.timeout) requestInit.signal = AbortSignal.timeout(config.timeout)

        const interceptorOptions = {...config, url: fullUrl, parseAs: config.responseType} as KestraRequestOptions

        let request = new Request(fullUrl, requestInit)
        for (const fn of client.interceptors.request.fns) {
            request = await fn(request, interceptorOptions)
        }

        let response: Response
        try {
            response = await fetch(request)
        } catch (networkError) {
            // A network failure never produces a Response, and the error interceptors still have to run:
            // the app settles its loading indicator there.
            let finalError: unknown = networkError
            for (const fn of client.interceptors.error.fns) {
                finalError = await fn(finalError, undefined, request, interceptorOptions)
            }
            throw finalError
        }
        for (const fn of client.interceptors.response.fns) {
            response = await fn(response, request, interceptorOptions)
        }

        const {validateStatus} = config
        const isSuccess = validateStatus ? validateStatus(response.status) : response.status < 400

        const headersObj: Record<string, string> = {}
        response.headers.forEach((value, key) => { headersObj[key] = value })

        if (!isSuccess) {
            const textError = await response.text()
            let parsedError: unknown
            try {
                parsedError = JSON.parse(textError)
            } catch {
                parsedError = textError
            }

            let finalError: unknown = toKestraError(parsedError, response, request)
            for (const fn of client.interceptors.error.fns) {
                finalError = await fn(finalError, response, request, interceptorOptions)
            }
            if (finalError && typeof finalError === "object") {
                const errorRecord = finalError as Record<string, unknown>
                errorRecord.response = {
                    ...(errorRecord.response as Record<string, unknown> | undefined),
                    data: parsedError, status: response.status, headers: headersObj, request: {responseURL: response.url},
                }
            }
            throw finalError
        }

        let responseData: T
        if (config.responseType === "blob") {
            responseData = await response.blob() as T
        } else if (response.status === 204 || response.headers.get("content-length") === "0") {
            responseData = null as T
        } else if (config.responseType !== "text" && (response.headers.get("content-type") ?? "").includes("application/json")) {
            responseData = await response.json() as T
        } else {
            responseData = await response.text() as unknown as T
        }

        return {data: responseData, status: response.status, headers: headersObj, request: {responseURL: response.url}}
    }

    /** See {@link AxiosLikeClient.stream} — raw-Response variant of axiosLikeRequest for streaming endpoints. */
    async function streamRequest(url: string, data?: unknown, config: StreamConfig = {}): Promise<Response> {
        const headers = new Headers({...commonHeaders, ...(config.headers ?? {})})
        let body: BodyInit | undefined
        if (data !== undefined) {
            if (typeof data === "string") {
                body = data
            } else {
                body = JSON.stringify(data)
                if (!headers.has("content-type")) {
                    headers.set("content-type", "application/json")
                }
            }
        }

        applyKestraHeaders(headers, {method: "POST", body})
        const interceptorOptions = {...config, url} as KestraRequestOptions
        let request = new Request(url, {method: "POST", headers, body, credentials: "include", redirect: "follow", signal: config.signal})
        for (const fn of client.interceptors.request.fns) {
            request = await fn(request, interceptorOptions)
        }

        let response: Response
        try {
            response = await fetch(request)
        } catch (networkError) {
            // Same catch as axiosLikeRequest: error interceptors run for a network failure.
            let finalError: unknown = networkError
            for (const fn of client.interceptors.error.fns) {
                finalError = await fn(finalError, undefined, request, interceptorOptions)
            }
            throw finalError
        }
        for (const fn of client.interceptors.response.fns) {
            response = await fn(response, request, interceptorOptions)
        }
        return response
    }

    const axiosLikeClient: AxiosLikeClient = {
        defaults: {headers: {common: commonHeaders}},
        get: <T = unknown>(url: string, config?: AxiosLikeConfig) => axiosLikeRequest<T>("GET", url, undefined, config),
        post: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => axiosLikeRequest<T>("POST", url, data, config),
        put: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => axiosLikeRequest<T>("PUT", url, data, config),
        delete: <T = unknown>(url: string, config?: AxiosLikeConfig) => axiosLikeRequest<T>("DELETE", url, config?.data, config),
        patch: <T = unknown>(url: string, data?: unknown, config?: AxiosLikeConfig) => axiosLikeRequest<T>("PATCH", url, data, config),
        stream: streamRequest,
    }

    function assignMethod<K extends keyof AxiosLikeClient>(
        target: AxiosLikeClient,
        key: K,
        value: AxiosLikeClient[K] | undefined,
    ) {
        if (value !== undefined) target[key] = value
    }

    /** Set a mock client instance controlled in tests. */
    function setMockClient(mockClient: Partial<AxiosLikeClient> = {}) {
        for (const method of ["get", "post", "put", "delete", "patch", "stream"] as const) {
            assignMethod(axiosLikeClient, method, mockClient[method])
        }
    }

    /** Get the current fetch client instance (the axios-like facade). */
    function useClient(): AxiosLikeClient {
        return axiosLikeClient
    }

    return {useClient, setMockClient}
}
