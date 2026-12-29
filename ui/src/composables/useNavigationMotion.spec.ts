import {afterEach, describe, expect, it, vi} from "vitest"
import {effectScope, nextTick, ref, shallowRef} from "vue"
import {useRouter} from "vue-router"
import {useNavigationMotion} from "./useNavigationMotion"

vi.mock("vue-router", () => ({useRouter: vi.fn()}))

function setup(reduced = false) {
    const currentRoute = shallowRef({name: "flows/list", params: {}, query: ""})
    vi.mocked(useRouter).mockReturnValue({currentRoute} as unknown as ReturnType<typeof useRouter>)
    vi.stubGlobal("matchMedia", () => ({matches: reduced}))
    const content = document.createElement("main")
    const cancel = vi.fn()
    const animate = vi.fn(() => ({cancel} as unknown as Animation))
    content.animate = animate
    const scope = effectScope()
    scope.run(() => useNavigationMotion(ref(content)))
    const navigate = async (name: string, query = "") => {
        currentRoute.value = {name, params: {}, query}
        await nextTick()
    }
    return {navigate, animate, cancel, scope}
}

afterEach(() => vi.unstubAllGlobals())

describe("navigation motion", () => {
    it("keeps the transition running when the dashboard restores filters", async () => {
        const {navigate, animate, cancel, scope} = setup()
        await navigate("home")
        await navigate("home", "last24h")
        expect(animate).toHaveBeenCalledExactlyOnceWith(expect.anything(), expect.objectContaining({duration: 150}))
        expect(cancel).not.toHaveBeenCalled()
        scope.stop()
    })

    it("interrupts a transition on the next navigation", async () => {
        const {navigate, animate, cancel, scope} = setup()
        await navigate("home")
        await navigate("flows/list")
        expect(cancel).toHaveBeenCalledOnce()
        expect(animate).toHaveBeenCalledTimes(2)
        scope.stop()
        expect(cancel).toHaveBeenCalledTimes(2)
    })

    it("skips animation when reduced motion is requested", async () => {
        const {navigate, animate, scope} = setup(true)
        await navigate("home")
        expect(animate).not.toHaveBeenCalled()
        scope.stop()
    })
})
