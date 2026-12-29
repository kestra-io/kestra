import {describe, test, expect} from "vitest"
import {mount} from "@vue/test-utils"
import KestraDesignSystem from "../../index"
import KsCard from "./KsCard.vue"
import {i18nMount} from "../../../tests/units/i18nMount"

const globalConfig = {plugins: [KestraDesignSystem]}

describe("KsCard", () => {
    test("renders card element", () => {
        const wrapper = mount(KsCard, {
            slots: {default: "Card content"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-card").exists()).toBe(true)
    })

    test("renders header slot", () => {
        const wrapper = mount(KsCard, {
            slots: {header: "My Header", default: "Content"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-card__header").exists()).toBe(true)
    })

    test("shadow prop is accepted", () => {
        const wrapper = mount(KsCard, {
            props: {shadow: "never"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-card").exists()).toBe(true)
    })

    test("folds its body from the header row or the chevron, and leaves it alone when an action is clicked", async () => {
        const wrapper = i18nMount(KsCard, {
            props: {collapsible: true},
            slots: {header: "Linked executions", headerActions: "<button data-test=\"attach\">Attach</button>", default: "Rows"},
        })
        const toggle = () => wrapper.find("[data-test=card-collapse-toggle]")
        expect(toggle().attributes("aria-label")).toBe("collapse")
        expect(toggle().attributes("aria-expanded")).toBe("true")
        const [, title] = toggle().attributes("aria-labelledby")!.split(" ")
        expect(wrapper.find(`[id="${title}"]`).text()).toBe("Linked executions")

        await wrapper.find("[data-test=attach]").trigger("click")
        expect(wrapper.classes()).not.toContain("is-collapsed")

        await wrapper.find(".ks-card-header-row").trigger("click")
        expect(wrapper.classes()).toContain("is-collapsed")
        expect(toggle().attributes("aria-label")).toBe("expand")
        expect(toggle().attributes("aria-expanded")).toBe("false")

        await toggle().trigger("click")
        expect(wrapper.classes()).not.toContain("is-collapsed")
    })

    test("follows the collapsed state its parent holds", async () => {
        const wrapper = i18nMount(KsCard, {
            props: {collapsible: true, collapsed: true},
            slots: {header: "Activity", default: "Rows"},
        })
        expect(wrapper.classes()).toContain("is-collapsed")

        await wrapper.find(".ks-card-header-row").trigger("click")
        expect(wrapper.emitted("update:collapsed")).toEqual([[false]])
    })

    test("keeps a plain header without a chevron when it is not collapsible", async () => {
        const wrapper = mount(KsCard, {
            slots: {header: "Details", default: "Rows"},
            global: globalConfig,
        })
        expect(wrapper.find("[data-test=card-collapse-toggle]").exists()).toBe(false)
        expect(wrapper.find(".ks-card-header-row").exists()).toBe(false)
    })
})
