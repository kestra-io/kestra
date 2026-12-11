import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import type {NavigationGuardReturn, RouteLocationNormalized, RouteRecordRaw, Router} from "vue-router"

const initialized = vi.hoisted(() => ({router: undefined as Router | undefined}))

vi.mock("./App.vue", () => ({default: {render: () => null}}))
vi.mock("./routes/routes", () => {
    const page = {render: () => null}
    return {
        default: [
            {name: "flows/list", path: "/flows", component: page},
            {name: "executions/list", path: "/executions", component: page},
            {name: "login", path: "/login", component: page, meta: {anonymous: true}},
            {name: "setup", path: "/setup", component: page, meta: {anonymous: true}},
        ],
    }
})
vi.mock("./utils/monacoEnvironment", () => ({}))
vi.mock("./components/plugins/TaskIcon.vue", () => ({default: {render: () => null}}))
vi.mock("./utils/serviceWorker", () => ({registerServiceWorker: vi.fn()}))
vi.mock("./utils/pwaInstallState", () => ({initPwaInstallCapture: vi.fn()}))
vi.mock("./utils/preloadErrorReload", () => ({setupPreloadErrorReloadHandler: vi.fn()}))
vi.mock("nprogress", () => ({default: {start: vi.fn(), set: vi.fn(), done: vi.fn()}}))
vi.mock("./utils/init", () => ({
    default: vi.fn(async (
        _app: unknown,
        routes: RouteRecordRaw[],
        _store: unknown,
        _messages: unknown,
        _options: unknown,
        guards: {beforeResolve: (router: Router, to: RouteLocationNormalized, from: RouteLocationNormalized) => Promise<NavigationGuardReturn>},
    ) => {
        const piniaStore = createPinia()
        setActivePinia(piniaStore)
        const router = createRouter({history: createMemoryHistory(), routes})
        router.beforeResolve(guards.beforeResolve.bind(null, router))
        initialized.router = router
        return {router, piniaStore}
    }),
}))

beforeEach(() => {
    // Node's Request needs an absolute URL, while browsers resolve relative URLs against the page.
    const NativeRequest = globalThis.Request
    vi.stubGlobal("Request", class extends NativeRequest {
        constructor(input: RequestInfo | URL, init?: RequestInit) {
            super(typeof input === "string" ? new URL(input, window.location.href) : input, init)
        }
    })
})

afterEach(() => {
    vi.unstubAllGlobals()
    vi.doUnmock("override/utils/route")
})

describe("application API base URL", () => {
    it.each([
        ["/kestra2", "/kestra2/api/v1/main/flows/search"],
        ["http://localhost", "/api/v1/main/flows/search"],
    ])("requests flows under the configured base URL %s", async (baseUrl, expectedPath) => {
        vi.resetModules()
        vi.doMock("override/utils/route", () => ({baseUrl}))
        const fetch = vi.fn().mockResolvedValue(Response.json({results: [], total: 0}))
        vi.stubGlobal("fetch", fetch)

        await import("./main")
        const {client} = await import("@kestra-io/kestra-sdk/client")
        // The client is configured once the mocked app init resolves, so wait for that
        // rather than for a single tick, which a slow runner can miss.
        await vi.waitFor(() => expect(client.getConfig().baseUrl).toBe(baseUrl.replace(/\/$/, "")))
        const {searchFlows} = await import("@kestra-io/kestra-sdk/flows")
        const result = await searchFlows().catch((error: unknown) => error)

        expect(
            fetch,
            `searchFlows() returned ${JSON.stringify(result)} without calling the stubbed fetch`,
        ).toHaveBeenCalledOnce()
        const request = fetch.mock.calls[0][0] as Request
        expect(new URL(request.url).pathname).toBe(expectedPath)
    })
})

describe("navigation auth guard", () => {
    const AUTH_FLAG_COOKIE = "kestraBasicAuthenticated"
    const logIn = () => { document.cookie = `${AUTH_FLAG_COOKIE}=true` }
    const logOut = () => { document.cookie = `${AUTH_FLAG_COOKIE}=; expires=Thu, 01 Jan 1970 00:00:00 GMT` }

    const fetch = vi.fn(async (request: Request) => Response.json(
        new URL(request.url).pathname.endsWith("/configs/login")
            ? {isBasicAuthInitialized: true}
            : {isBasicAuthInitialized: true, uuid: "instance"},
    ))
    const configRequests = () => fetch.mock.calls
        .map(([request]) => new URL(request.url).pathname)
        .filter((path) => path.includes("/api/v1/configs"))

    async function bootRouter(): Promise<Router> {
        vi.resetModules()
        await import("./main")
        return initialized.router!
    }

    beforeEach(() => {
        fetch.mockClear()
        vi.stubGlobal("fetch", fetch)
        const mountTarget = document.createElement("div")
        mountTarget.id = "app"
        document.body.append(mountTarget)
    })

    afterEach(() => {
        logOut()
        document.getElementById("app")?.remove()
    })

    it("loads the instance configuration on the first navigation and not on the next ones", async () => {
        logIn()
        const router = await bootRouter()

        await router.push("/flows")
        expect(configRequests()).toEqual(["/ui/api/v1/configs/login", "/ui/api/v1/configs"])

        await router.push("/executions")
        expect(router.currentRoute.value.name).toBe("executions/list")
        expect(configRequests()).toEqual(["/ui/api/v1/configs/login", "/ui/api/v1/configs"])
    })

    it("still sends a logged-out user to the login page once the configuration is loaded", async () => {
        logIn()
        const router = await bootRouter()
        await router.push("/flows")

        logOut()
        await router.push("/executions")

        expect(router.currentRoute.value.name).toBe("login")
        expect(router.currentRoute.value.query).toEqual({from: "/executions"})
    })
})
