import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, within} from "storybook/test"
import KsExecutionStatus from "./KsExecutionStatus.vue"

const statuses = [
    "CREATED", "SUBMITTED", "RESTARTED", "FAILED", "KILLED", "SUCCESS", "RETRIED", "RUNNING", "BREAKPOINT",
    "WARNING", "PAUSED", "RETRYING", "KILLING", "CANCELLED", "SKIPPED", "QUEUED",
] as const

const meta: Meta<typeof KsExecutionStatus> = {
    title: "Components/Data/KsExecutionStatus",
    component: KsExecutionStatus,
    tags: ["autodocs"],
    argTypes: {
        status: {control: "select", options: [...statuses]},
        size: {control: "select", options: ["large", "default", "small"]},
        icon: {control: "boolean"},
        glow: {control: "boolean"},
        title: {control: "text"},
        clickable: {control: "boolean"},
        disabled: {control: "boolean"},
        dot: {control: "boolean"},
        iconOnly: {control: "boolean"},
    },
    parameters: {
        docs: {description: {component: "KsExecutionStatus displays an execution status badge with optional icon, color-coded by status."}},
    },
}
export default meta
type Story = StoryObj<typeof KsExecutionStatus>

export const Default: Story = {
    render: (args) => ({
        components: {KsExecutionStatus},
        setup() { return {args} },
        template: "<div style=\"padding:24px\"><ks-execution-status v-bind=\"args\" /></div>",
    }),
    args: {
        status: "SUCCESS",
        icon: true,
        size: "default",
        glow: false,
        clickable: false,
        disabled: false,
        dot: false,
    },
}

export const AllStatuses: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:8px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" />
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const resolved = (property: "color" | "backgroundColor", value: string) => {
            const probe = document.createElement("span")
            probe.style[property] = value
            canvasElement.append(probe)
            const result = getComputedStyle(probe)[property]
            probe.remove()
            return result
        }

        const badges = within(canvasElement).getAllByRole("button")
        statuses.forEach((status, index) => {
            const style = getComputedStyle(badges[index])
            const name = status.toLowerCase()
            expect(style.color).toBe(resolved("color", `var(--ks-status-${name})`))
            expect(style.backgroundColor).toBe(resolved("backgroundColor", `var(--ks-status-background-${name})`))
            expect(style.backgroundColor).not.toBe("rgba(0, 0, 0, 0)")
        })
    },
    parameters: {controls: {disable: true}},
}

export const WithIcons: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:8px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" icon />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const Sizes: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        template: `
            <div style="padding:24px;display:flex;gap:12px;align-items:center">
                <ks-execution-status status="SUCCESS" icon size="small" />
                <ks-execution-status status="SUCCESS" icon size="default" />
                <ks-execution-status status="SUCCESS" icon size="large" />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const Glow: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:48px;display:flex;flex-wrap:wrap;gap:32px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" glow />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const CustomTitle: Story = {
    render: (args) => ({
        components: {KsExecutionStatus},
        setup() { return {args} },
        template: "<div style=\"padding:24px\"><ks-execution-status v-bind=\"args\" /></div>",
    }),
    args: {
        status: "RUNNING",
        title: "In Progress",
        icon: true,
        size: "default",
        glow: false,
        clickable: false,
        disabled: false,
        dot: false,
    },
}

/**
 * Hover both badges: only the opted-in one shows a pointer. The CSS reset (_reboot.css) puts
 * `cursor: pointer` on `[type="button"]:not(:disabled)`, which ties with the component's own
 * scoped rule and wins on source order, so the non-clickable badge used to advertise a click it
 * never handled. It now inherits instead, so a badge inside a clickable row still shows the
 * row's pointer rather than a dead patch.
 */
export const CursorAffordance: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        template: `
            <div style="padding:24px;display:flex;align-items:center;gap:24px">
                <span style="display:flex;flex-direction:column;gap:8px;align-items:flex-start">
                    <small>default — cursor: default</small>
                    <ks-execution-status status="SUCCESS" icon />
                </span>
                <span style="display:flex;flex-direction:column;gap:8px;align-items:flex-start">
                    <small>clickable — cursor: pointer</small>
                    <ks-execution-status status="SUCCESS" icon clickable />
                </span>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const Clickable: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:8px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" icon clickable />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const GlowClickable: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:48px;display:flex;flex-wrap:wrap;gap:32px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" icon glow clickable />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
    play: async ({canvasElement}) => {
        const badges = Array.from(canvasElement.querySelectorAll<HTMLElement>(".ks-execution-status"))
        await expect(badges.length).toBeGreaterThan(0)
        for (const badge of badges) {
            await expect(getComputedStyle(badge).transitionProperty.split(", ")).toEqual(
                expect.arrayContaining(["background-color", "color", "box-shadow"]),
            )
        }
    },
}

export const Disabled: Story = {
    render: () => ({
        components: {KsExecutionStatus},
        setup() { return {statuses} },
        template: `
            <div style="padding:24px;display:flex;flex-wrap:wrap;gap:8px">
                <ks-execution-status v-for="s in statuses" :key="s" :status="s" icon glow clickable disabled />
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Dot – collapses the badge to a coloured dot for dense layouts such as mobile cards; the label stays available to screen readers */
export const Dot: Story = {
    parameters: {
        controls: {disable: true},
        viewport: {
            options: {
                mobile: {name: "Mobile", styles: {width: "390px", height: "844px"}},
            },
        },
    },
    globals: {
        viewport: {value: "mobile", isRotated: false},
    },
    render: () => ({
        components: {KsExecutionStatus},
        setup: () => ({statuses}),
        template: `
            <div style="display: flex; gap: 12px; padding: 16px; align-items: center; flex-wrap: wrap;">
                <KsExecutionStatus v-for="status in statuses" :key="status" :status="status" dot />
            </div>
        `,
    }),
}

/** Icon only: the badge keeps its icon and colour, and its label moves to `aria-label` (callers add a tooltip for hover) */
export const IconOnly: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsExecutionStatus},
        setup: () => ({statuses}),
        template: `
            <div style="display: flex; gap: 12px; padding: 16px; align-items: center; flex-wrap: wrap;">
                <KsExecutionStatus v-for="status in statuses" :key="status" :status="status" iconOnly />
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const canvas = within(canvasElement)
        const badge = canvas.getByRole("button", {name: "Failed"})
        expect(badge.innerText.trim()).toBe("")
        expect(badge.getBoundingClientRect().width).toBeLessThan(badge.getBoundingClientRect().height * 1.5)
    },
}
