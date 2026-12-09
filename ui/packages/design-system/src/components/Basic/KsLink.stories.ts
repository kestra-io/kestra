import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect} from "storybook/test"
import KsLink from "./KsLink.vue"
import KsText from "./KsText.vue"

const meta: Meta<typeof KsLink> = {
    title: "Components/Basic/KsLink",
    component: KsLink,
    tags: ["autodocs"],
    argTypes: {
        type: {control: "select", options: ["", "default", "primary", "success", "warning", "danger", "info"]},
        underline: {control: "select", options: ["", "always", "hover", "never"]},
        disabled: {control: "boolean"},
    },
    parameters: {
        docs: {description: {component: "KsLink is the Kestra design-system abstraction over `ElLink` from Element Plus."}},
    },
}
export default meta
type Story = StoryObj<typeof KsLink>

export const Default: Story = {
    render: (args) => ({
        components: {KsLink},
        setup() { return {args} },
        template: "<div style=\"padding:24px\"><ks-link v-bind=\"args\">Click me</ks-link></div>",
    }),
    args: {type: "primary", underline: "hover", disabled: false, href: "#", target: ""},
}

export const Types: Story = {
    render: () => ({
        components: {KsLink},
        template: `
            <div style="padding:24px;display:flex;gap:16px;flex-wrap:wrap">
                <ks-link>Default</ks-link>
                <ks-link type="primary">Primary</ks-link>
                <ks-link type="success">Success</ks-link>
                <ks-link type="info">Info</ks-link>
                <ks-link type="warning">Warning</ks-link>
                <ks-link type="danger">Danger</ks-link>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Underline control */
export const Underline: Story = {
    render: () => ({
        components: {KsLink},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:8px">
                <ks-link type="primary" underline="always">With underline</ks-link>
                <ks-link type="primary" underline="hover">Hover underline</ks-link>
                <ks-link type="primary" underline="never">Without underline</ks-link>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** With icon slot */
export const WithIcon: Story = {
    render: () => ({
        components: {KsLink},
        template: `
            <div style="padding:24px;display:flex;gap:16px;align-items:center;flex-wrap:wrap">
                <ks-link type="primary" href="#">
                    <template #icon>
                        <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/><polyline points="15 3 21 3 21 9"/><line x1="10" y1="14" x2="21" y2="3"/></svg>
                    </template>
                    Open in new tab
                </ks-link>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const Disabled: Story = {
    render: () => ({
        components: {KsLink},
        template: `
            <div style="padding:24px;display:flex;gap:16px">
                <ks-link type="primary" disabled>Disabled Link</ks-link>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

const probeCssValue = (container: HTMLElement, property: "color" | "fontSize", token: string) => {
    const probe = document.createElement("span")
    probe.style[property] = `var(${token})`
    container.appendChild(probe)
    const value = getComputedStyle(probe)[property]
    probe.remove()
    return value
}

export const PrimaryStates: Story = {
    render: () => ({
        components: {KsLink},
        template: `
            <div style="padding:24px;display:flex;gap:16px">
                <ks-link type="primary" href="#">Primary</ks-link>
                <ks-link type="primary" disabled>Disabled Primary</ks-link>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const active = canvasElement.querySelector(".kel-link.kel-link--primary:not(.is-disabled)") as HTMLElement
        const disabled = canvasElement.querySelector(".kel-link.kel-link--primary.is-disabled") as HTMLElement
        const linkColor = probeCssValue(canvasElement, "color", "--ks-text-link")
        const inactiveColor = probeCssValue(canvasElement, "color", "--ks-text-inactive")

        await expect(getComputedStyle(active).color).toBe(linkColor)
        await expect(getComputedStyle(disabled).color).toBe(inactiveColor)
        await expect(getComputedStyle(disabled).color).not.toBe(getComputedStyle(active).color)
    },
    parameters: {controls: {disable: true}},
}

export const PrimaryStatesDark: Story = {
    ...PrimaryStates,
    globals: {theme: "dark"},
}

export const PrimaryStatesDark2: Story = {
    ...PrimaryStates,
    globals: {theme: "dark-2"},
}

export const InheritedFontSize: Story = {
    render: () => ({
        components: {KsLink, KsText},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:8px;align-items:flex-start">
                <ks-text size="small">
                    Small sentence with <ks-link type="primary" href="#">primary link</ks-link>
                </ks-text>
                <ks-link type="primary" href="#" data-test="standalone-link">Standalone link</ks-link>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const smallText = canvasElement.querySelector(".kel-text--small") as HTMLElement
        const inlineLink = smallText.querySelector(".kel-link") as HTMLElement
        const standaloneLink = canvasElement.querySelector("[data-test='standalone-link']") as HTMLElement
        const baseSize = probeCssValue(canvasElement, "fontSize", "--ks-font-size-base")

        await expect(getComputedStyle(inlineLink).fontSize).toBe(getComputedStyle(smallText).fontSize)
        await expect(getComputedStyle(inlineLink).fontSize).not.toBe(baseSize)
        await expect(getComputedStyle(standaloneLink).fontSize).toBe(baseSize)
    },
    parameters: {controls: {disable: true}},
}
