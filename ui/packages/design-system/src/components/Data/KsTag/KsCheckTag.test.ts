import {describe, test, expect} from "vitest"
import {mount} from "@vue/test-utils"
import KestraDesignSystem from "../../../index"
import KsCheckTag from "./KsCheckTag.vue"

const globalConfig = {plugins: [KestraDesignSystem]}

describe("KsCheckTag", () => {
    test("renders check-tag element", () => {
        const wrapper = mount(KsCheckTag, {
            slots: {default: "Option A"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag").exists()).toBe(true)
        expect(wrapper.text()).toBe("Option A")
    })

    test("checked prop applies is-checked class", () => {
        const wrapper = mount(KsCheckTag, {
            props: {checked: true},
            slots: {default: "Active"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag.is-checked").exists()).toBe(true)
    })

    test("unchecked does not apply is-checked class", () => {
        const wrapper = mount(KsCheckTag, {
            props: {checked: false},
            slots: {default: "Inactive"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag.is-checked").exists()).toBe(false)
    })

    test("disabled applies is-disabled class", () => {
        const wrapper = mount(KsCheckTag, {
            props: {disabled: true},
            slots: {default: "Disabled"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag.is-disabled").exists()).toBe(true)
    })

    test("emits change event when clicked", async () => {
        const wrapper = mount(KsCheckTag, {
            props: {checked: false},
            slots: {default: "Click me"},
            global: globalConfig,
        })
        await wrapper.find(".kel-check-tag").trigger("click")
        expect(wrapper.emitted("change")).toBeTruthy()
    })

    test("pill prop applies kel-check-tag--pill class", () => {
        const wrapper = mount(KsCheckTag, {
            props: {pill: true},
            slots: {default: "Pill"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag--pill").exists()).toBe(true)
    })

    test("renders icon slot content", () => {
        const wrapper = mount(KsCheckTag, {
            slots: {
                default: "With icon",
                icon: "<svg data-test=\"icon\"></svg>",
            },
            global: globalConfig,
        })
        const iconWrapper = wrapper.find(".kel-check-tag__icon")
        expect(iconWrapper.exists()).toBe(true)
        expect(iconWrapper.find("[data-test=\"icon\"]").exists()).toBe(true)
    })

    test("does not render icon wrapper when no icon slot is provided", () => {
        const wrapper = mount(KsCheckTag, {
            slots: {default: "No icon"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-check-tag__icon").exists()).toBe(false)
    })

    test("truncate marks the tag as clipped to its container, and stays off by default", () => {
        const clipped = mount(KsCheckTag, {props: {truncate: true}, slots: {default: "A long label"}, global: globalConfig})
        const plain = mount(KsCheckTag, {slots: {default: "A long label"}, global: globalConfig})

        expect(clipped.find(".kel-check-tag--truncate .kel-check-tag__label").text()).toBe("A long label")
        expect(clipped.attributes("truncate")).toBeUndefined()
        expect(plain.find(".kel-check-tag--truncate").exists()).toBe(false)
        expect(plain.find(".kel-check-tag__label").exists()).toBe(false)
    })
})
