import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {computed, defineComponent, h, ref} from "vue"
import {createMemoryHistory, createRouter, type Router} from "vue-router"

import {i18nMount} from "../../../../tests/unit/i18nMount"

const blocked = ref(false)
vi.mock("./useProductTourEntry", () => ({
    useProductTourNudge: () => ({
        visible: computed(() => true),
        blocked,
        tourRoute: computed(() => ({name: "welcome"})),
        translationKey: (suffix: string) => `onboarding.tour.${suffix}`,
        dismiss: vi.fn(),
    }),
}))

import ProductTourNudge from "./ProductTourNudge.vue"

const Page = defineComponent({setup: () => () => h("div")})

describe("ProductTourNudge", () => {
    let router: Router

    beforeEach(async () => {
        blocked.value = false
        router = createRouter({
            history: createMemoryHistory(),
            routes: [
                {path: "/blueprints", name: "blueprints", component: Page},
                {path: "/welcome", name: "welcome", component: Page},
            ],
        })
        await router.push("/blueprints")
        await router.isReady()
    })

    const mountNudge = () => i18nMount(ProductTourNudge, {global: {plugins: [router], stubs: {RouterLink: false}}})

    it("shows the action disabled, with the variant's reason as tooltip, while the tour is blocked", async () => {
        blocked.value = true
        const wrapper = mountNudge()
        await flushPromises()

        const action = wrapper.find("[data-test=product-tour-nudge-action]")
        expect(action.attributes("aria-disabled")).toBe("true")
        expect(action.attributes("href")).toBeUndefined()
        const tooltip = wrapper.findAllComponents({name: "KsTooltip"}).find((candidate) => candidate.props("content") === "onboarding.tour.entry_blocked")
        expect(tooltip?.props("disabled")).toBe(false)

        await action.trigger("click")
        await flushPromises()
        expect(router.currentRoute.value.name).toBe("blueprints")
    })

    it("links to the tour while it is not blocked", async () => {
        const wrapper = mountNudge()
        await flushPromises()

        const action = wrapper.find("[data-test=product-tour-nudge-action]")
        expect(action.attributes("aria-disabled")).toBeUndefined()

        await action.trigger("click")
        await flushPromises()
        expect(router.currentRoute.value.name).toBe("welcome")
    })
})
