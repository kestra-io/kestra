import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect} from "storybook/test"
import {ref} from "vue"
import KsButton from "../../Basic/KsButton/KsButton.vue"
import KsDropdown from "./KsDropdown.vue"
import KsDropdownItem from "./KsDropdownItem.vue"
import KsDropdownMenu from "./KsDropdownMenu.vue"

// KsDropdown declares no props of its own and forwards these to ElDropdown through $attrs.
type DropdownArgs = {
    trigger?: "hover" | "click" | "contextmenu";
    placement?: "top" | "top-start" | "top-end" | "bottom" | "bottom-start" | "bottom-end";
    disabled?: boolean;
    hideOnClick?: boolean;
}

const meta: Meta<DropdownArgs> = {
    title: "Components/Navigation/KsDropdown",
    component: KsDropdown,
    tags: ["autodocs"],
    argTypes: {
        trigger: {control: "select", options: ["hover", "click", "contextmenu"]},
        placement: {control: "select", options: ["top", "top-start", "top-end", "bottom", "bottom-start", "bottom-end"]},
        disabled: {control: "boolean"},
        hideOnClick: {control: "boolean"},
    },
    parameters: {
        docs: {
            description: {
                component: "KsDropdown is the Kestra design-system abstraction over `ElDropdown` from Element Plus.",
            },
        },
    },
}
export default meta
type Story = StoryObj<DropdownArgs>

/** Basic usage – hover to unfold */
export const Default: Story = {
    render: (args) => ({
        components: {KsButton, KsDropdown, KsDropdownItem, KsDropdownMenu},
        setup() { return {args} },
        template: `
            <div style="padding:48px">
                <ks-dropdown v-bind="args">
                    <ks-button type="primary">Actions <span style="font-size:0.7em">▼</span></ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item command="edit">Edit</ks-dropdown-item>
                            <ks-dropdown-item command="duplicate">Duplicate</ks-dropdown-item>
                            <ks-dropdown-item divided command="delete" disabled>Delete</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
    args: {
        trigger: "hover",
        placement: "bottom",
        disabled: false,
        hideOnClick: true,
    },
}

/** How to trigger – hover, click, contextmenu */
export const Triggers: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsButton, KsDropdown, KsDropdownItem, KsDropdownMenu},
        template: `
            <div style="padding:48px;display:flex;gap:16px;flex-wrap:wrap">
                <ks-dropdown trigger="hover">
                    <ks-button>Hover</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Option 1</ks-dropdown-item>
                            <ks-dropdown-item>Option 2</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown trigger="click">
                    <ks-button>Click</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Option 1</ks-dropdown-item>
                            <ks-dropdown-item>Option 2</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown trigger="contextmenu">
                    <ks-button>Right-click</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Option 1</ks-dropdown-item>
                            <ks-dropdown-item>Option 2</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
}

/** Command event – items with command values */
export const CommandEvent: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsButton, KsDropdown, KsDropdownItem, KsDropdownMenu},
        setup() {
            const lastCmd = ref<string | null>(null)
            return {lastCmd}
        },
        template: `
            <div style="padding:48px">
                <ks-dropdown @command="lastCmd = $event">
                    <ks-button type="primary">Actions ▼</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item command="run">Run now</ks-dropdown-item>
                            <ks-dropdown-item command="edit">Edit flow</ks-dropdown-item>
                            <ks-dropdown-item command="export">Export YAML</ks-dropdown-item>
                            <ks-dropdown-item divided command="delete">Delete</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <p style="margin-top:12px;font-size:13px;opacity:0.6">
                    Last command: {{ lastCmd || 'none' }}
                </p>
            </div>
        `,
    }),
}

/** Disabled items */
export const WithDisabledItems: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsButton, KsDropdown, KsDropdownItem, KsDropdownMenu},
        template: `
            <div style="padding:48px">
                <ks-dropdown>
                    <ks-button>Options ▼</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Enabled option</ks-dropdown-item>
                            <ks-dropdown-item disabled>Disabled option</ks-dropdown-item>
                            <ks-dropdown-item divided>Another option</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
}

/** Destructive or exit actions – `danger` swaps the hover for the error palette */
export const DangerItem: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsButton, KsDropdown, KsDropdownItem, KsDropdownMenu},
        template: `
            <div style="padding:48px">
                <ks-dropdown trigger="click">
                    <ks-button>Options ▼</ks-button>
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Edit</ks-dropdown-item>
                            <ks-dropdown-item>Duplicate</ks-dropdown-item>
                            <ks-dropdown-item divided danger>Delete</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
}

/**
 * Split button – the label runs the default action, the caret opens the menu.
 * The halves are plain `ElButton`s, so pass `buttonProps: {plain: true}` to get the
 * secondary look that `KsButton` applies by default.
 */
export const SplitButton: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsDropdown, KsDropdownItem, KsDropdownMenu},
        template: `
            <div style="padding:48px;display:flex;gap:16px;flex-wrap:wrap;align-items:center">
                <ks-dropdown split-button type="primary">
                    Save
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Save as draft</ks-dropdown-item>
                            <ks-dropdown-item>Save and execute</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown split-button type="default" :button-props="{plain: true}">
                    Download
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>September 2026</ks-dropdown-item>
                            <ks-dropdown-item>August 2026</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown split-button type="primary" disabled>
                    Disabled
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Option</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const carets = Array.from(canvasElement.querySelectorAll<HTMLElement>(".kel-dropdown__caret-button"))
        await expect(carets).toHaveLength(3)
        // every variant separates its halves with a divider that stands out from the button fill
        for (const caret of carets) {
            const divider = getComputedStyle(caret, "::before")
            await expect(divider.width).toBe("1px")
            await expect(divider.opacity).toBe("1")
            await expect(divider.backgroundColor).not.toBe(getComputedStyle(caret).backgroundColor)
        }
    },
}

/**
 * Dark-mode split button without explicit `plain` – both halves keep secondary dark-theme
 * states (normal, hover, disabled) instead of falling back to Element Plus's light hover fill.
 */
export const SplitButtonDark: Story = {
    parameters: {controls: {disable: true}},
    globals: {theme: "dark"},
    render: () => ({
        components: {KsDropdown, KsDropdownItem, KsDropdownMenu},
        template: `
            <div style="padding:48px;display:flex;gap:16px;flex-wrap:wrap;align-items:center">
                <ks-dropdown split-button data-test="default-split">
                    Save draft
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Publish</ks-dropdown-item>
                            <ks-dropdown-item>Save &amp; Execute</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown split-button disabled data-test="disabled-split">
                    Save draft
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Publish</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
                <ks-dropdown split-button type="primary" data-test="primary-split">
                    Publish
                    <template #dropdown>
                        <ks-dropdown-menu>
                            <ks-dropdown-item>Save draft</ks-dropdown-item>
                        </ks-dropdown-menu>
                    </template>
                </ks-dropdown>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const resolveProp = (el: Element, prop: "backgroundColor" | "borderTopColor" | "color", value: string) => {
            const probe = document.createElement("span")
            probe.style[prop] = value
            el.append(probe)
            const computed = getComputedStyle(probe)[prop]
            probe.remove()
            return computed
        }

        const [main, caret] = Array.from(
            canvasElement.querySelectorAll<HTMLElement>("[data-test='default-split'] .kel-button"),
        )
        const [disabledMain, disabledCaret] = Array.from(
            canvasElement.querySelectorAll<HTMLElement>("[data-test='disabled-split'] .kel-button"),
        )
        const primaryCaret = canvasElement.querySelector<HTMLElement>("[data-test='primary-split'] .kel-dropdown__caret-button")!

        const secondaryNormalBg = resolveProp(canvasElement, "backgroundColor", "var(--ks-btn-secondary-bg-default)")
        const secondaryHoverBg = resolveProp(canvasElement, "backgroundColor", "var(--ks-btn-secondary-bg-hover)")
        const secondaryHoverBorder = resolveProp(canvasElement, "borderTopColor", "var(--ks-btn-secondary-border-hover)")
        const secondaryActiveBg = resolveProp(canvasElement, "backgroundColor", "var(--ks-btn-secondary-bg-active)")
        const secondaryActiveBorder = resolveProp(canvasElement, "borderTopColor", "var(--ks-btn-secondary-border-active)")
        const secondaryDisabledBg = resolveProp(canvasElement, "backgroundColor", "var(--ks-btn-secondary-bg-inactive)")
        const secondaryDisabledColor = resolveProp(canvasElement, "color", "var(--ks-text-inactive)")
        const primaryBg = resolveProp(canvasElement, "backgroundColor", "var(--ks-btn-primary-bg-default)")
        const textPrimary = resolveProp(canvasElement, "color", "var(--ks-text-primary)")

        for (const button of [main, caret]) {
            await expect(getComputedStyle(button).backgroundColor).toBe(secondaryNormalBg)
            await expect(getComputedStyle(button).color).toBe(textPrimary)
            await expect(resolveProp(button, "backgroundColor", "var(--kel-button-hover-bg-color)")).toBe(secondaryHoverBg)
            await expect(resolveProp(button, "borderTopColor", "var(--kel-button-hover-border-color)")).toBe(secondaryHoverBorder)
            await expect(resolveProp(button, "color", "var(--kel-button-hover-text-color)")).toBe(textPrimary)
            await expect(resolveProp(button, "backgroundColor", "var(--kel-button-active-bg-color)")).toBe(secondaryActiveBg)
            await expect(resolveProp(button, "borderTopColor", "var(--kel-button-active-border-color)")).toBe(secondaryActiveBorder)
            await expect(resolveProp(button, "color", "var(--kel-button-active-text-color)")).toBe(textPrimary)
        }

        for (const button of [disabledMain, disabledCaret]) {
            await expect(getComputedStyle(button).backgroundColor).toBe(secondaryDisabledBg)
            await expect(getComputedStyle(button).color).toBe(secondaryDisabledColor)
        }

        await expect(getComputedStyle(primaryCaret).backgroundColor).toBe(primaryBg)
    },
}
