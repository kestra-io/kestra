import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {createMemoryHistory, createRouter} from "vue-router"

import {
    DEFAULT_EXECUTION_TAB,
    EXECUTION_BY_ID_ROUTE,
    EXECUTION_PARENT_ROUTE,
    EXECUTION_ROUTE,
    EXECUTION_TAB_ROUTES,
} from "./executionTabs"
import {storageKeys} from "../../utils/constants"

const loadExecution = vi.hoisted(() => vi.fn())

vi.mock("../../stores/executions", () => ({useExecutionsStore: () => ({loadExecution})}))

// The redirect is a pure function of `to` plus localStorage, so it can be called directly.
const redirectTo = (params: Record<string, string> = {}, query: Record<string, string> = {}) => {
    const redirect = EXECUTION_ROUTE.redirect as (to: unknown) => {name: string; params: unknown; query: unknown}
    return redirect({params, query})
}

describe("EXECUTION_ROUTE redirect", () => {
    beforeEach(() => localStorage.clear())
    afterEach(() => localStorage.clear())

    it("should send an execution to the stored default tab", () => {
        localStorage.setItem(storageKeys.EXECUTION_DEFAULT_TAB, "logs")

        expect(redirectTo().name).toBe(`${EXECUTION_PARENT_ROUTE}/logs`)
    })

    // The three sites answering "no preference set" have to agree.
    it("should fall back to the shared default with nothing stored", () => {
        expect(redirectTo().name).toBe(`${EXECUTION_PARENT_ROUTE}/${DEFAULT_EXECUTION_TAB}`)
    })

    it("should fall back to the shared default for a tab that no longer exists", () => {
        localStorage.setItem(storageKeys.EXECUTION_DEFAULT_TAB, "topology-that-was-renamed")

        expect(redirectTo().name).toBe(`${EXECUTION_PARENT_ROUTE}/${DEFAULT_EXECUTION_TAB}`)
    })

    // A legacy deep link names its tab in the params, which has to win over the stored preference.
    it("should honour an explicitly requested tab over the stored one", () => {
        localStorage.setItem(storageKeys.EXECUTION_DEFAULT_TAB, "logs")

        expect(redirectTo({tab: "overview"}).name).toBe(`${EXECUTION_PARENT_ROUTE}/overview`)
    })

    // The fallback is returned verbatim, so a typo would build a route name nothing matches.
    it("should default to a tab that is actually a route", () => {
        expect(EXECUTION_TAB_ROUTES.some((route) => route.meta?.tab === DEFAULT_EXECUTION_TAB)).toBe(true)
    })

    it("should carry params and query through to the resolved tab", () => {
        const resolved = redirectTo({namespace: "company.team", flowId: "etl", id: "abc"}, {page: "2"})

        expect(resolved.params).toEqual({namespace: "company.team", flowId: "etl", id: "abc"})
        expect(resolved.query).toEqual({page: "2"})
    })
})

describe("EXECUTION_BY_ID_ROUTE", () => {
    const enter = (params: Record<string, string>) =>
        (EXECUTION_BY_ID_ROUTE.beforeEnter as (to: unknown) => Promise<unknown>)({params, query: {page: "2"}, hash: ""})

    it("should only take a URL with no namespace or flow id", () => {
        const router = createRouter({history: createMemoryHistory(), routes: [EXECUTION_ROUTE, EXECUTION_BY_ID_ROUTE]})

        expect(router.resolve("/main/executions/abc").name).toBe(EXECUTION_BY_ID_ROUTE.name)
        expect(router.resolve("/main/executions/company.team/etl/abc").matched[0].name).toBe(EXECUTION_PARENT_ROUTE)
    })

    it("should send an execution known only by its id to its own page", async () => {
        loadExecution.mockResolvedValue({id: "abc", namespace: "company.team", flowId: "etl"})

        expect(await enter({tenant: "main", id: "abc"})).toEqual({
            name: EXECUTION_PARENT_ROUTE,
            params: {tenant: "main", id: "abc", namespace: "company.team", flowId: "etl"},
            query: {page: "2"},
            hash: "",
        })
    })

    it("should stay on the URL of an execution it cannot load", async () => {
        loadExecution.mockRejectedValue({status: 404})

        expect(await enter({tenant: "main", id: "gone"})).toBe(true)
    })
})

describe("EXECUTION_TAB_ROUTES banner", () => {
    it("should only enable the summary banner on the gantt and logs tabs", () => {
        const tabsWithBanner = EXECUTION_TAB_ROUTES
            .filter((route) => (route.props as {showBanner?: boolean} | undefined)?.showBanner === true)
            .map((route) => route.meta?.tab)

        expect(tabsWithBanner).toEqual(["gantt", "logs"])
    })

    it("should flag every tab whose banner offers Review, overview included, for the top bar", () => {
        const flagged = EXECUTION_TAB_ROUTES.filter((route) => route.meta?.reviewInBanner === true).map((route) => route.meta?.tab)

        expect(flagged).toEqual(["overview", "gantt", "logs"])
    })
})
