import {afterEach, describe, expect, it, vi} from "vitest"
import {createApp} from "vue"
import initApp from "./init"
import {PRELOAD_ERROR_RELOAD_KEY} from "./preloadErrorReload"

const {reload, stopListening} = vi.hoisted(() => ({
    reload: vi.fn(),
    stopListening: [] as Array<() => void>,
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

afterEach(() => {
    stopListening.splice(0).forEach((stop) => stop())
    sessionStorage.removeItem(PRELOAD_ERROR_RELOAD_KEY)
    reload.mockClear()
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
})
