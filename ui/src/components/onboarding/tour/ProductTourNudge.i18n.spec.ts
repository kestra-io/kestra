import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {defineComponent, h} from "vue"
import {createMemoryHistory, createRouter} from "vue-router"
import {createPinia} from "pinia"
import KestraDesignSystem from "@kestra-io/design-system"

import en from "../../../translations/en.json"
import {setupI18n} from "../../../translations/i18n"

vi.mock("../../../utils/welcomeGuard", () => ({shouldShowWelcome: () => Promise.resolve(true)}))

import ProductTourNudge from "./ProductTourNudge.vue"

const Page = defineComponent({setup: () => () => h("div")})

describe("ProductTourNudge with the app's translations", () => {
    beforeEach(() => localStorage.clear())

    it("renders the default tour's nudge without asking for a key the default variant lacks", async () => {
        const i18n = setupI18n()
        i18n.global.setLocaleMessage("en", en.en)
        const router = createRouter({
            history: createMemoryHistory(),
            routes: [
                {path: "/:tenant?/blueprints", name: "blueprints", component: Page},
                {path: "/:tenant?/ai", name: "ai", component: Page},
            ],
        })
        await router.push("/blueprints")
        await router.isReady()

        const wrapper = mount(ProductTourNudge, {global: {plugins: [i18n, KestraDesignSystem, router, createPinia()]}})
        await flushPromises()

        expect(wrapper.text()).toContain(en.en.onboarding.tour.nudge.action)
    })
})
