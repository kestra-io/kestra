import {createConfigureClient, client} from "@kestra-io/sdk-codegen/runtime"
import {OPENAPI_SPEC_HASH} from "./generated/shared"
import type {NamespaceLight} from "./generated/kestra.schemas"
import {createClientFacade} from "./client-facade"

// Types only: the operations live on their per-tag subpaths, or all together on `./all`.
export type * from "./generated/kestra.schemas"
export type * from "./operation-types"
export type {AxiosLikeConfig, AxiosLikeResponse, AxiosLikeClient, StreamConfig} from "./client-facade"

// RFC 9457 problem details, the API's single error shape, so app code imports error handling from the SDK.
export {
    PROBLEM_TYPE_BASE,
    KestraProblemError,
    isProblemDetail,
    parseProblem,
    asProblem,
    problemSlug,
    isProblemType,
    ProblemTypes,
} from "@kestra-io/sdk-codegen/runtime"
export type {ProblemDetail, ProblemFieldError, ProblemType, KestraCallOptions, KestraClient, KestraSseEvent} from "@kestra-io/sdk-codegen/runtime"

// The OSS spec models a namespace as `NamespaceLight` ({ id }), and the UI reads an optional `description`
// that EE populates. The EE SDK ships its own generated `Namespace`.
export type Namespace = NamespaceLight & { description?: string }

declare global {
    interface Window {
        KESTRA_BASE_PATH: string
    }
}

const configure = createConfigureClient()

export const configureClient: typeof configure = (clientConfig) => {
    const result = configure(clientConfig)
    // Dev only: warns once when the committed SDK is older than the backend's live spec. Skipped under
    // Vitest, which has no backend. `import.meta.env` is a Vite construct, hence the cast.
    const env = (import.meta as unknown as {env?: {DEV?: boolean, MODE?: string}}).env
    if (env?.DEV && env.MODE !== "test") {
        void import("./dev-freshness").then((m) => m.warnIfSdkStale(OPENAPI_SPEC_HASH)).catch(() => {})
    }
    return result
}

// The EE SDK reuses createClientFacade from this exact module by relative import.
export const {useClient, setMockClient} = createClientFacade(client)
