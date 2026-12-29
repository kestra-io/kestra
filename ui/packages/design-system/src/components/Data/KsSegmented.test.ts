import {describe, test, expect} from "vitest"
import {mount} from "@vue/test-utils"
import KestraDesignSystem from "../../index"
import Account from "vue-material-design-icons/Account.vue"
import KsSegmented from "./KsSegmented.vue"

const globalConfig = {plugins: [KestraDesignSystem]}

describe("KsSegmented", () => {
    test("renders segmented element", () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "a", options: ["a", "b", "c"]},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-segmented").exists()).toBe(true)
    })

    test("disabled applies is-disabled class", () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "a", options: ["a", "b"], disabled: true},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-segmented.is-disabled").exists()).toBe(true)
    })

    test("neutral variant adds its class", () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "a", options: ["a", "b"], variant: "neutral"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-segmented.ks-segmented-neutral").exists()).toBe(true)
    })

    test("small size applies correct class", () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "a", options: ["a", "b"], size: "small"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-segmented--small").exists()).toBe(true)
    })

    test("renders an option icon before its label", () => {
        const wrapper = mount(KsSegmented, {
            props: {
                modelValue: "user",
                options: [
                    {label: "User", value: "user", icon: Account},
                    {label: "Group", value: "group"},
                ],
            },
            global: globalConfig,
        })
        expect(wrapper.findComponent(Account).exists()).toBe(true)
        expect(wrapper.text()).toContain("User")
        expect(wrapper.text()).toContain("Group")
    })

    test("scales the option icon with the control size", () => {
        const options = [{label: "User", value: "user", icon: Account}]
        const iconSize = (size?: "large" | "default" | "small") => mount(KsSegmented, {
            props: {modelValue: "user", options, ...(size ? {size} : {})},
            global: globalConfig,
        }).findComponent(Account).element.closest("i")?.getAttribute("style")

        expect(iconSize("large")).toContain("--ks-icon-size-base")
        expect(iconSize()).toContain("--ks-icon-size-sm")
        expect(iconSize("small")).toContain("--ks-icon-size-xs")
    })

    test("each item carries the value of its option, also when the options change", async () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "chart", options: [{label: "Chart", value: "chart"}, {label: "Timeline", value: "timeline"}]},
            global: globalConfig,
        })
        const values = () => wrapper.findAll(".kel-segmented__item").map((item) => item.attributes("data-value"))
        expect(values()).toEqual(["chart", "timeline"])

        await wrapper.setProps({options: ["b", 1]})
        expect(values()).toEqual(["b", "1"])
    })

    test("selected item gets is-selected class", () => {
        const wrapper = mount(KsSegmented, {
            props: {modelValue: "b", options: ["a", "b", "c"]},
            global: globalConfig,
        })
        const items = wrapper.findAll(".kel-segmented__item")
        const selectedItem = items.find(item => item.classes("is-selected"))
        expect(selectedItem).toBeTruthy()
    })
})
