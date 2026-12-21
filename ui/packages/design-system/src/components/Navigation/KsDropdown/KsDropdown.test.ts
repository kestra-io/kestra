import {describe, test, expect} from "vitest"
import {mount} from "@vue/test-utils"
import {defineComponent, nextTick} from "vue"
import {ElDropdown} from "element-plus"
import KestraDesignSystem from "../../../index"
import KsDropdown from "./KsDropdown.vue"
import KsDropdownItem from "./KsDropdownItem.vue"
import KsDropdownMenu from "./KsDropdownMenu.vue"

const globalConfig = {plugins: [KestraDesignSystem]}

const findModifier = (popperOptions: Record<string, unknown> | undefined, name: string) =>
    (popperOptions?.modifiers as Array<Record<string, unknown>>)?.find((m) => m.name === name)

const wrapInDropdown = (slotContent: string) =>
    defineComponent({
        components: {KsDropdown, KsDropdownMenu, KsDropdownItem},
        template: `<ks-dropdown>
            <button>Trigger</button>
            <template #dropdown><ks-dropdown-menu>${slotContent}</ks-dropdown-menu></template>
        </ks-dropdown>`,
    })

describe("KsDropdown", () => {
    test("renders trigger slot", () => {
        const wrapper = mount(KsDropdown, {
            slots: {
                default: "<button>Actions</button>",
                dropdown: defineComponent({
                    components: {KsDropdownMenu, KsDropdownItem},
                    template: "<ks-dropdown-menu><ks-dropdown-item command=\"edit\">Edit</ks-dropdown-item></ks-dropdown-menu>",
                }),
            },
            global: globalConfig,
        })
        expect(wrapper).toBeTruthy()
    })

    test("keeps the menu away from the viewport edge by default", () => {
        const wrapper = mount(KsDropdown, {
            slots: {default: "<button>Actions</button>"},
            global: globalConfig,
        })

        const popperOptions = wrapper.getComponent(ElDropdown).props("popperOptions") as Record<string, unknown>

        expect(findModifier(popperOptions, "preventOverflow")?.options).toEqual({rootBoundary: "viewport", padding: 8})
        expect(findModifier(popperOptions, "flip")?.options).toEqual({rootBoundary: "viewport", padding: 8})
    })

    test("lets a caller override the default popper-options", () => {
        const custom = {strategy: "fixed", modifiers: [{name: "offset", options: {offset: [0, 12]}}]}
        const wrapper = mount(KsDropdown, {
            slots: {default: "<button>Actions</button>"},
            attrs: {popperOptions: custom},
            global: globalConfig,
        })

        expect(wrapper.getComponent(ElDropdown).props("popperOptions")).toEqual(custom)
    })
})

describe("KsDropdownItem", () => {
    test("renders with command prop", () => {
        const wrapper = mount(wrapInDropdown("<ks-dropdown-item command=\"edit\">Edit</ks-dropdown-item>"), {
            global: globalConfig,
        })
        expect(wrapper).toBeTruthy()
    })

    test("disabled prop is accepted", () => {
        const wrapper = mount(wrapInDropdown("<ks-dropdown-item command=\"delete\" :disabled=\"true\">Delete</ks-dropdown-item>"), {
            global: globalConfig,
        })
        expect(wrapper).toBeTruthy()
    })

    test("danger prop marks the rendered item", async () => {
        mount(wrapInDropdown("<ks-dropdown-item danger>Delete</ks-dropdown-item>"), {
            attrs: {persistent: true},
            global: globalConfig,
        })
        await nextTick()
        expect(document.body.querySelector("li.is-danger")).not.toBeNull()
    })
})

describe("KsDropdownMenu", () => {
    test("renders default slot", () => {
        const wrapper = mount(wrapInDropdown("<li>Item</li>"), {
            global: globalConfig,
        })
        expect(wrapper).toBeTruthy()
    })

    test("names each half of a split button apart", async () => {
        const wrapper = mount(KsDropdown, {
            props: {mainButtonDataTest: "flow-save-actions-main", caretButtonDataTest: "flow-save-actions-menu"},
            attrs: {splitButton: true, buttonProps: {"data-test": "shared"}},
            slots: {default: "Save"},
            global: globalConfig,
        })
        await nextTick()

        const main = wrapper.find("[data-test='flow-save-actions-main']")
        const caret = wrapper.find("[data-test='flow-save-actions-menu']")
        expect(main.element.tagName).toBe("BUTTON")
        expect(main.text()).toBe("Save")
        expect(caret.element.tagName).toBe("BUTTON")
        expect(caret.classes()).toContain("kel-dropdown__caret-button")
    })
})
