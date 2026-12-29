import {describe, test, expect} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import KestraDesignSystem from "../../../index"
import KsTabs from "./KsTabs.vue"
import KsTabPane from "./KsTabPane.vue"

const globalConfig = {plugins: [KestraDesignSystem]}

describe("KsTabs", () => {
    test("renders tabs element", () => {
        const wrapper = mount(KsTabs, {
            props: {modelValue: "tab1"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-tabs").exists()).toBe(true)
    })

    test("card type applies correct class", () => {
        const wrapper = mount(KsTabs, {
            props: {modelValue: "tab1", type: "card"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-tabs--card").exists()).toBe(true)
    })

    test("segmented type applies correct class", () => {
        const wrapper = mount(KsTabs, {
            props: {modelValue: "tab1", type: "segmented"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-tabs--segmented").exists()).toBe(true)
    })

    test("paneScroll applies the pane-scroll class", () => {
        const wrapper = mount(KsTabs, {
            props: {modelValue: "tab1", paneScroll: true},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-tabs--pane-scroll").exists()).toBe(true)
    })

    test("omits the pane-scroll class by default", () => {
        const wrapper = mount(KsTabs, {
            props: {modelValue: "tab1"},
            global: globalConfig,
        })
        expect(wrapper.find(".kel-tabs--pane-scroll").exists()).toBe(false)
    })

    test("renders tab panes", () => {
        const wrapper = mount({
            components: {KsTabs, KsTabPane},
            template: `
                <ks-tabs model-value="tab1">
                    <ks-tab-pane label="Tab 1" name="tab1">Content 1</ks-tab-pane>
                    <ks-tab-pane label="Tab 2" name="tab2">Content 2</ks-tab-pane>
                </ks-tabs>
            `,
        }, {global: globalConfig})
        expect(wrapper.find(".kel-tabs").exists()).toBe(true)
        expect(wrapper.findAll(".kel-tabs__item").length).toBeGreaterThan(0)
    })

    test("disabled tab pane has is-disabled class", () => {
        const wrapper = mount({
            components: {KsTabs, KsTabPane},
            template: `
                <ks-tabs model-value="tab1">
                    <ks-tab-pane label="Tab 1" name="tab1">Content 1</ks-tab-pane>
                    <ks-tab-pane label="Disabled" name="tab2" disabled>Disabled</ks-tab-pane>
                </ks-tabs>
            `,
        }, {global: globalConfig})
        expect(wrapper.find(".is-disabled").exists()).toBe(true)
    })

    test("data-test names the clickable tab, not its panel", async () => {
        const wrapper = mount({
            components: {KsTabs, KsTabPane},
            data: () => ({extra: false}),
            template: `
                <ks-tabs model-value="tab1">
                    <ks-tab-pane data-test="first-tab" label="Tab 1" name="tab1">
                        <ks-tabs model-value="tab2">
                            <ks-tab-pane data-test="nested-tab" label="Nested" name="tab2">Nested content</ks-tab-pane>
                        </ks-tabs>
                    </ks-tab-pane>
                    <ks-tab-pane data-test="lazy-tab" label="Tab 2" name="tab2" lazy>Content 2</ks-tab-pane>
                    <ks-tab-pane v-if="extra" data-test="extra-tab" label="Tab 3" name="tab3">Content 3</ks-tab-pane>
                </ks-tabs>
            `,
        }, {global: globalConfig})
        await flushPromises()
        await wrapper.setData({extra: true})
        await flushPromises()

        const named = wrapper.findAll("[data-test]").map(element => [
            element.attributes("data-test"), element.attributes("data-value"), element.attributes("role"), element.text(),
        ])
        expect(named).toHaveLength(4)
        expect(named).toEqual(expect.arrayContaining([
            ["first-tab", "tab1", "tab", "Tab 1"],
            ["nested-tab", "tab2", "tab", "Nested"],
            ["lazy-tab", "tab2", "tab", "Tab 2"],
            ["extra-tab", "tab3", "tab", "Tab 3"],
        ]))
    })
})
