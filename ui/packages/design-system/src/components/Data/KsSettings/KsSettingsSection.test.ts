import {describe, expect, test} from "vitest"
import {i18nMount} from "../../../../tests/units/i18nMount"
import KsCard from "../KsCard.vue"
import KsSettingsSection from "./KsSettingsSection.vue"

const mountSection = (heading: string, slot = "<p>Settings content</p>") => i18nMount(KsSettingsSection, {
    props: {heading},
    slots: {default: slot},
})

describe("KsSettingsSection", () => {
    test("renders the heading as an h2", () => {
        const wrapper = mountSection("General settings")

        expect(wrapper.get("h2").text()).toBe("General settings")
    })

    test("renders the default slot inside the card", () => {
        const wrapper = mountSection("General settings")

        expect(wrapper.findComponent(KsCard).get("p").text()).toBe("Settings content")
    })

    test("renders an empty heading element", () => {
        const wrapper = mountSection("")

        expect(wrapper.find("h2").exists()).toBe(true)
        expect(wrapper.get("h2").text()).toBe("")
    })
})
