import {describe, expect, test} from "vitest"
import {i18nMount} from "../../../../tests/units/i18nMount"
import KsSettingsPage from "./KsSettingsPage.vue"

describe("KsSettingsPage", () => {
    test("renders its content on the element that receives the caller's class", () => {
        const wrapper = i18nMount(KsSettingsPage, {
            attrs: {class: "blocks"},
            slots: {default: "<p>Section</p>"},
        })

        expect(wrapper.classes()).toEqual(["ks-settings-page", "blocks"])
        expect(wrapper.get("p").text()).toBe("Section")
    })
})
