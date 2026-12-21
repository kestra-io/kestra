import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createApp} from "vue"
import {PRELOAD_ERROR_RELOAD_KEY} from "./preloadErrorReload"

const configs = {isUiAnonymousUsageEnabled: true}

const {forwarded, reload, stopListening} = vi.hoisted(() => ({
    forwarded: vi.fn(),
    reload: vi.fn(),
    stopListening: [] as Array<() => void>,
}))

vi.mock("vue-gtag", () => ({configure: vi.fn()}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs})}))
vi.mock("./posthog", () => ({
    createPosthogVueErrorHandler: (getConfigs: () => unknown) => (error: unknown, _instance: unknown, info: string) =>
        forwarded(getConfigs(), error, info),
}))
vi.mock("./preloadErrorReload", async (importOriginal) => {
    const actual = await importOriginal<typeof import("./preloadErrorReload")>()
    return {
        ...actual,
        setupPreloadErrorReloadHandler: () => {
            const stop = actual.setupPreloadErrorReloadHandler({reload})
            stopListening.push(stop)
            return stop
        },
    }
})

import initApp from "./init"

beforeEach(() => vi.clearAllMocks())

afterEach(() => {
    stopListening.splice(0).forEach((stop) => stop())
    sessionStorage.removeItem(PRELOAD_ERROR_RELOAD_KEY)
    vi.restoreAllMocks()
})

describe("initApp", () => {
    it("reloads once when a lazy chunk is missing after a deploy", async () => {
        const consoleError = vi.spyOn(console, "error").mockImplementation(() => {})
        await initApp(createApp({render: () => null}), [], null, {})

        window.dispatchEvent(new Event("vite:preloadError", {cancelable: true}))
        window.dispatchEvent(new Event("vite:preloadError", {cancelable: true}))

        expect(reload).toHaveBeenCalledOnce()
        expect(consoleError).toHaveBeenCalledOnce()
    })

    it("forwards Vue errors to product analytics for every edition", async () => {
        const app = createApp({})

        await initApp(app, [], null, {})

        const error = new Error("component crashed")
        app.config.errorHandler?.(error, null, "render function")

        expect(forwarded).toHaveBeenCalledWith(configs, error, "render function")
    })

    it("keeps an error handler installed before it, such as Storybook's", async () => {
        const app = createApp({})
        const storybookHandler = vi.fn()
        app.config.errorHandler = storybookHandler

        await initApp(app, [], null, {})

        const error = new Error("story crashed")
        app.config.errorHandler?.(error, null, "render function")

        expect(storybookHandler).toHaveBeenCalledWith(error, null, "render function")
        expect(forwarded).not.toHaveBeenCalled()
    })
})
