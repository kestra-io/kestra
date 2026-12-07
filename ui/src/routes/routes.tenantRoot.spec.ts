import {describe, it, expect} from "vitest"
import {createRouter, createMemoryHistory, type RouteLocationNormalized} from "vue-router"

import routes from "./routes"
import {tenantGuard} from "../composables/useTenant"

async function landing(url: string): Promise<RouteLocationNormalized> {
    const router = createRouter({history: createMemoryHistory(), routes})
    let reached: RouteLocationNormalized | undefined
    router.beforeEach((to, from) => tenantGuard(router, to, from))
    router.beforeEach((to) => {
        reached = to
        return false
    })
    await router.push(url)
    if (!reached) {
        throw new Error(`Navigation to ${url} never reached the guards.`)
    }
    return reached
}

describe("tenant root URL", () => {
    it.each([
        ["/main", "/main/dashboards"],
        ["/main/", "/main/dashboards"],
        ["/", "/main/dashboards"],
    ])("opens %s on the home page of its tenant", async (url, fullPath) => {
        const to = await landing(url)

        expect(to.name).toBe("home")
        expect(to.fullPath).toBe(fullPath)
        expect(to.redirectedFrom?.name).toBe("root")
    })

    it.each([
        ["/flows", "flows/list", "/main/flows"],
        ["/main/flows", "flows/list", "/main/flows"],
        ["/main/docs/a/b", "docs/view", "/main/docs/a/b"],
        ["/main/unknown", "errors/404-wildcard", "/main/unknown"],
        ["/main/unknown/deeper", "errors/404-wildcard", "/main/unknown/deeper"],
    ])("still reads %s as a page", async (url, name, fullPath) => {
        const to = await landing(url)

        expect(to.name).toBe(name)
        expect(to.fullPath).toBe(fullPath)
    })

    it.each([
        ["/admin", "/main/admin"],
        ["/blueprints/", "/main/blueprints/"],
        ["/flowz?x=1#h", "/main/flowz?x=1#h"],
    ])("shows the 404 page for %s, since OSS has no tenant but main", async (url, fullPath) => {
        const to = await landing(url)

        expect(to.name).toBe("errors/404-wildcard")
        expect(to.fullPath).toBe(fullPath)
    })
})
