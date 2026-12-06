import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {computed, defineComponent, h, ref} from "vue"
import {createMemoryHistory, createRouter, type Router} from "vue-router"

import {i18nMount} from "../../../../tests/unit/i18nMount"

const blocked = ref(false)
vi.mock("./useProductTourEntry", () => ({
    useProductTourMenuEntry: () => ({
        visible: computed(() => true),
        blocked,
        menuKey: computed(() => "menu"),
        tourRoute: computed(() => ({name: "welcome"})),
        translationKey: (suffix: string) => `onboarding.tour.${suffix}`,
        dismiss: vi.fn(),
    }),
}))

import ProductTourItem from "./ProductTourItem.vue"

const Page = defineComponent({setup: () => () => h("div")})

describe("ProductTourItem", () => {
    let router: Router

    beforeEach(async () => {
        blocked.value = false
        router = createRouter({
            history: createMemoryHistory(),
            routes: [{path: "/", name: "home", component: Page}, {path: "/welcome", name: "welcome", component: Page}],
        })
        await router.push("/")
        await router.isReady()
    })

    const mountItem = () => i18nMount(ProductTourItem, {global: {plugins: [router], stubs: {RouterLink: false}}})

    it("shows the entry disabled, with the variant's reason as tooltip, while it is blocked", async () => {
        blocked.value = true
        const wrapper = mountItem()
        await flushPromises()

        const item = wrapper.find("[data-test=product-tour-entry]")
        expect(item.attributes("aria-disabled")).toBe("true")
        const tooltip = wrapper.findComponent({name: "KsTooltip"})
        expect(tooltip.props("disabled")).toBe(false)
        expect(tooltip.props("content")).toBe("onboarding.tour.entry_blocked")

        await item.trigger("click")
        await flushPromises()
        expect(router.currentRoute.value.name).toBe("home")
    })

    it("opens the tour, with no tooltip, while it is not blocked", async () => {
        const wrapper = mountItem()
        await flushPromises()

        const item = wrapper.find("[data-test=product-tour-entry]")
        expect(item.attributes("aria-disabled")).toBeUndefined()
        expect(wrapper.findComponent({name: "KsTooltip"}).props("disabled")).toBe(true)

        await item.trigger("click")
        await flushPromises()
        expect(router.currentRoute.value.name).toBe("welcome")
    })
})
