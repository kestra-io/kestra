import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {within, userEvent, expect, waitFor} from "storybook/test"
import {markRaw, ref} from "vue"
import KsButton, {KS_BUTTON_TONES} from "./KsButton.vue"

// Inline SVG icons as components to avoid external dependencies
const DownloadIcon = markRaw({
    template: "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1em\" height=\"1em\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4\"/><polyline points=\"7 10 12 15 17 10\"/><line x1=\"12\" y1=\"15\" x2=\"12\" y2=\"3\"/></svg>",
})
const PlusIcon = markRaw({
    template: "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1em\" height=\"1em\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><line x1=\"12\" y1=\"5\" x2=\"12\" y2=\"19\"/><line x1=\"5\" y1=\"12\" x2=\"19\" y2=\"12\"/></svg>",
})

const meta: Meta<typeof KsButton> = {
    title: "Components/Basic/KsButton",
    component: KsButton,
    tags: ["autodocs"],
    argTypes: {
        type: {control: "select", options: ["default", "primary", "success", "warning", "info", "danger"]},
        size: {control: "select", options: ["small", "default", "large"]},
        tooltip: {control: "text"},
        disabled: {control: "boolean"},
        loading: {control: "boolean"},
        round: {control: "boolean"},
        circle: {control: "boolean"},
        square: {control: "boolean"},
        block: {control: "boolean"},
        text: {control: "boolean"},
        link: {control: "boolean"},
        bg: {control: "boolean"},
    },
    parameters: {
        docs: {
            description: {
                component:
                    "KsButton is the Kestra design-system abstraction over `ElButton` from Element Plus. " +
                    "Only the props, events and slots actually used across the Kestra UI are exposed.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof KsButton>

/** Default button */
export const Default: Story = {
    render: (args) => ({
        components: {KsButton},
        setup() {
            return {args}
        },
        template: "<div style=\"padding:24px\"><ks-button v-bind=\"args\">Button</ks-button></div>",
    }),
    args: {
        type: "default",
        size: "default",
        disabled: false,
        nativeType: "button",
        loading: false,
        text: false,
        link: false,
        bg: false,
        autofocus: false,
        round: false,
        circle: false,
        square: false,
        block: false,
        color: "",
        tag: "button",
        tooltip: "",
        tooltipPlacement: "top",
    },
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const btn = canvas.getByRole("button")
        await expect(btn).toBeTruthy()
        await userEvent.click(btn)
    },
}

/** All types side by side */
export const Types: Story = {
    render: () => ({
        components: {KsButton},
        setup() {
            return {DownloadIcon}
        },
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:12px;align-items:center">
                <ks-button :icon="DownloadIcon">Default</ks-button>
                <ks-button :icon="DownloadIcon" type="primary">Primary</ks-button>
                <ks-button :icon="DownloadIcon" type="success">Success</ks-button>
                <ks-button :icon="DownloadIcon" type="warning">Warning</ks-button>
                <ks-button :icon="DownloadIcon" type="danger">Danger</ks-button>
                <ks-button :icon="DownloadIcon" type="info">Info</ks-button>
                <ks-button :icon="DownloadIcon" text>Text</ks-button>
                <ks-button :icon="DownloadIcon" type="success" tooltip="Download" />
            </div>

            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:12px;align-items:center">
                <ks-button disabled :icon="DownloadIcon">Default</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="primary">Primary</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="success">Success</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="warning">Warning</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="danger">Danger</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="info">Info</ks-button>
                <ks-button disabled :icon="DownloadIcon" text>Text</ks-button>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const resolved = (value: string) => {
            const probe = document.createElement("span")
            probe.style.color = value
            canvasElement.append(probe)
            const color = getComputedStyle(probe).color
            probe.remove()
            return color
        }

        for (const [label, type] of [["Primary", "primary"], ["Success", "success"], ["Warning", "warning"], ["Danger", "danger"], ["Info", "info"]] as const) {
            const button = canvas.getAllByRole("button", {name: label}).find(element => !element.hasAttribute("disabled"))
            await expect(getComputedStyle(button as Element).color).toBe(resolved(KS_BUTTON_TONES[type]!.text))
        }
        await expect(getComputedStyle(canvas.getByRole("button", {name: "Download"})).color)
            .toBe(resolved(KS_BUTTON_TONES.success!.text))
    },
    parameters: {controls: {disable: true}},
}

/** All sizes */
export const Sizes: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button type="primary" size="large">Large</ks-button>
                <ks-button type="primary">Default</ks-button>
                <ks-button type="primary" size="small">Small</ks-button>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Plain variant */
export const Plain: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:12px;align-items:center">
                <ks-button plain>Default</ks-button>
                <ks-button type="primary" plain>Primary</ks-button>
                <ks-button type="success" plain>Success</ks-button>
                <ks-button type="warning" plain>Warning</ks-button>
                <ks-button type="danger" plain>Danger</ks-button>
                <ks-button type="info" plain>Info</ks-button>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Round and circle variants */
export const RoundAndCircle: Story = {
    render: () => ({
        components: {KsButton},
        setup() {
            return {PlusIcon}
        },
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button type="primary" round>Round</ks-button>
                <ks-button type="primary" :icon="PlusIcon" circle />
                <ks-button type="success" :icon="PlusIcon" circle />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const Square: Story = {
    render: () => ({
        components: {KsButton},
        setup() {
            return {DownloadIcon}
        },
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button square :icon="DownloadIcon" size="small" aria-label="Download" />
                <ks-button square :icon="DownloadIcon" aria-label="Download" />
                <ks-button square :icon="DownloadIcon" size="large" aria-label="Download" />
                <ks-button square :icon="DownloadIcon" type="primary" aria-label="Download" />
            </div>
        `,
    }),
    parameters: {
        controls: {disable: true},
        docs: {
            description: {
                story: "`square` is an icon-only modifier (the counterpart of `circle`): the width tracks the button height for a true square, independent of the glyph. Don't pair it with a text label.",
            },
        },
    },
    async play({canvasElement}) {
        await expect(canvasElement.querySelector(".kel-button.is-square")).toBeTruthy()
    },
}

/** Disabled state */
export const Disabled: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button disabled :icon="DownloadIcon">Default</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="primary">Primary</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="success">Success</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="warning">Warning</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="danger">Danger</ks-button>
                <ks-button disabled :icon="DownloadIcon" type="info">Info</ks-button>
                <ks-button disabled :icon="DownloadIcon" text>Text</ks-button>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const buttons = canvas.getAllByRole("button")
        for (const btn of buttons) {
            await expect(btn).toBeDisabled()
        }
        const primary = canvas.getByRole("button", {name: "Primary"})
        const page = document.createElement("div")
        page.style.backgroundColor = "var(--ks-bg-base)"
        canvasElement.appendChild(page)
        const pageBackground = getComputedStyle(page).backgroundColor
        page.remove()
        const background = getComputedStyle(primary).backgroundColor
        await expect(background).not.toBe("rgba(0, 0, 0, 0)")
        await expect(background).not.toBe(pageBackground)
    },
    parameters: {controls: {disable: true}},
}

/** Soft-disabled: looks disabled, keeps its tooltip, and still reports a click; the highlighted button is the step it waits on. */
export const SoftDisabledWithHighlight: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button type="primary" highlight>Publish</ks-button>
                <ks-button soft-disabled tooltip="Publish your changes first">Execute</ks-button>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const execute = canvas.getByRole("button", {name: "Publish your changes first"})
        await expect(execute).not.toBeDisabled()
        await expect(execute).toHaveAttribute("aria-disabled", "true")
        await expect(canvas.getByRole("button", {name: "Publish"})).toHaveClass("is-highlight")
    },
    parameters: {controls: {disable: true}},
}

/** Loading state – spinner shown while an async action is in progress */
export const Loading: Story = {
    render: (args) => ({
        components: {KsButton},
        setup() {
            return {args}
        },
        template: "<div style=\"padding:24px\"><ks-button v-bind=\"args\">Saving…</ks-button></div>",
    }),
    args: {type: "primary", loading: true},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const btn = canvas.getByRole("button")
        await expect(btn).toBeDisabled()
        await expect(canvasElement.querySelector(".kel-button.is-loading")).toBeTruthy()
    },
}

/** With icon – icon rendered to the left of the label */
export const WithIcon: Story = {
    render: (args) => ({
        components: {KsButton},
        setup() {
            return {args, DownloadIcon}
        },
        template: "<div style=\"padding:24px\"><ks-button v-bind=\"args\" :icon=\"DownloadIcon\">Download</ks-button></div>",
    }),
    args: {type: "primary"},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const btn = canvas.getByRole("button")
        await expect(btn).toBeTruthy()
        await expect(canvasElement.querySelector(".kel-icon")).toBeTruthy()
    },
}

/** Icon ↔ label spacing – the gap between a leading icon and the label is token-based and consistent across sizes */
export const IconLabelSpacing: Story = {
    render: () => ({
        components: {KsButton},
        setup() {
            return {DownloadIcon}
        },
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button :icon="DownloadIcon" type="primary" size="large">Large</ks-button>
                <ks-button :icon="DownloadIcon" type="primary">Default</ks-button>
                <ks-button :icon="DownloadIcon" type="primary" size="small">Small</ks-button>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const labels = canvasElement.querySelectorAll(".kel-button .kel-icon + span")
        await expect(labels.length).toBe(3)
        for (const label of labels) {
            await expect(getComputedStyle(label).marginLeft).toBe("8px")
        }
    },
    parameters: {controls: {disable: true}},
}

/** Text and link variants */
export const TextAndLink: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button text>Text button</ks-button>
                <ks-button text type="primary">Text primary</ks-button>
                <ks-button link type="primary">Link button</ks-button>
                <ks-button text type="primary" bg>With background</ks-button>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Custom tag – render as anchor or div instead of button */
export const CustomTag: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button tag="a" href="#" type="primary">Anchor tag</ks-button>
                <ks-button tag="div" type="success">Div tag</ks-button>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Custom color – auto-calculates hover and active states */
export const CustomColor: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-button color="#626aef">Custom purple</ks-button>
                <ks-button color="#626aef" plain>Plain purple</ks-button>
                <ks-button color="#e07b54">Custom orange</ks-button>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Tooltip – icon-only buttons get a hover tooltip; aria-label is derived from it */
export const Tooltip: Story = {
    render: (args) => ({
        components: {KsButton},
        setup() {
            return {args, PlusIcon}
        },
        template: "<div style=\"padding:48px\"><ks-button v-bind=\"args\" :icon=\"PlusIcon\" /></div>",
    }),
    args: {type: "default", tooltip: "Add label"},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const btn = canvas.getByRole("button")
        await expect(btn).toHaveAttribute("aria-label", "Add label")
        await userEvent.hover(btn)
        await waitFor(() =>
            expect(document.body.querySelector("[role=\"tooltip\"]")?.textContent).toContain("Add label"),
        )
    },
}

/** Click event emission */
export const ClickEvent: Story = {
    render: () => ({
        components: {KsButton},
        setup() {
            const clicks = ref(0)
            function handleClick() {
                clicks.value++
            }
            return {clicks, handleClick}
        },
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-button type="primary" @click="handleClick">Click me</ks-button>
                <span style="font-size:13px;opacity:0.6">Clicks: {{ clicks }}</span>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const btn = canvas.getByRole("button")
        await userEvent.click(btn)
        await userEvent.click(btn)
        await expect(canvas.getByText(/Clicks: 2/)).toBeTruthy()
    },
    parameters: {controls: {disable: true}},
}

/** Block – `block` stretches the button to the width of its container, for bottom action bars on mobile */
export const Block: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="width: 320px; display: flex; flex-direction: column; gap: 8px; padding: 16px;">
                <ks-button block type="primary">Execute</ks-button>
                <ks-button block>Restart</ks-button>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        await expect(canvasElement.querySelector(".kel-button.is-block")).toBeTruthy()
    },
    parameters: {controls: {disable: true}},
}

/** Link primary – a link button of type primary takes the link colour */
export const LinkPrimary: Story = {
    render: () => ({
        components: {KsButton},
        template: `
            <div style="display: flex; gap: 16px; padding: 16px;">
                <ks-button link type="primary">Jump to first failure</ks-button>
                <ks-button link>Plain link</ks-button>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const primary = canvasElement.querySelector(".kel-button.is-link.kel-button--primary") as HTMLElement
        const linkColor = document.createElement("span")
        linkColor.style.color = "var(--ks-text-link)"
        canvasElement.appendChild(linkColor)
        await expect(getComputedStyle(primary).color).toBe(getComputedStyle(linkColor).color)
        linkColor.remove()
    },
    parameters: {controls: {disable: true}},
}
