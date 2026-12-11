import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {ref} from "vue"
import {within, userEvent, expect} from "storybook/test"
import KsCheckTag from "./KsCheckTag.vue"

const meta: Meta<typeof KsCheckTag> = {
    title: "Components/Data/KsCheckTag",
    component: KsCheckTag,
    tags: ["autodocs"],
    argTypes: {
        checked: {control: "boolean"},
        disabled: {control: "boolean"},
        pill: {control: "boolean"},
        truncate: {control: "boolean"},
        size: {
            control: {type: "select"},
            options: ["small", "default", "large"],
        },
    },
    parameters: {
        docs: {
            description: {
                component:
                    "KsCheckTag is the Kestra design-system abstraction over `ElCheckTag` from Element Plus. " +
                    "It is a checkable tag that toggles between checked and unchecked states.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof KsCheckTag>

/** Default check tag */
export const Default: Story = {
    render: (args) => ({
        components: {KsCheckTag},
        setup() {
            const checked = ref(args.checked ?? false)
            return {args, checked}
        },
        template: `
            <div style="padding:24px">
                <ks-check-tag v-bind="args" v-model:checked="checked">Option</ks-check-tag>
            </div>
        `,
    }),
    args: {checked: false, disabled: false, size: "small", pill: false},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const tag = canvas.getByText("Option")
        await expect(tag).toBeTruthy()
        await userEvent.click(tag)
    },
}

/** Pre-checked state */
export const Checked: Story = {
    render: () => ({
        components: {KsCheckTag},
        template: `
            <div style="padding:24px;display:flex;gap:8px">
                <ks-check-tag :checked="false">Unchecked</ks-check-tag>
                <ks-check-tag :checked="true">Checked</ks-check-tag>
            </div>
        `,
    }),
    async play({canvasElement}) {
        await expect(canvasElement.querySelector(".kel-check-tag.is-checked")).toBeTruthy()
    },
    parameters: {controls: {disable: true}},
}

/** Disabled state */
export const Disabled: Story = {
    render: () => ({
        components: {KsCheckTag},
        template: `
            <div style="padding:24px;display:flex;gap:8px">
                <ks-check-tag :checked="false" disabled>Disabled unchecked</ks-check-tag>
                <ks-check-tag :checked="true" disabled>Disabled checked</ks-check-tag>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const disabled = canvasElement.querySelectorAll(".kel-check-tag.is-disabled")
        await expect(disabled.length).toBe(2)
    },
    parameters: {controls: {disable: true}},
}

/** A label longer than its container is clipped with an ellipsis, in a plain tag and in a pill */
export const Truncate: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsCheckTag},
        template: `
            <div style="display:grid;gap:8px;width:12rem">
                <ks-check-tag truncate>deployment:a-very-long-deployment-name-for-the-checkout-service</ks-check-tag>
                <ks-check-tag truncate pill>deployment:a-very-long-deployment-name-for-the-checkout-service</ks-check-tag>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const container = canvasElement.querySelector("div")!.getBoundingClientRect()
        for (const tag of canvasElement.querySelectorAll<HTMLElement>(".kel-check-tag--truncate")) {
            const label = tag.querySelector<HTMLElement>(".kel-check-tag__label")!
            await expect(label.scrollWidth).toBeGreaterThan(label.clientWidth)
            await expect(getComputedStyle(label).textOverflow).toBe("ellipsis")
            await expect(tag.getBoundingClientRect().right).toBeLessThanOrEqual(container.right + 1)
        }
    },
}

export const Pill: Story = {
    render: () => ({
        components: {KsCheckTag},
        setup() {
            const selected = ref<string>("core")
            return {selected}
        },
        template: `
            <div style="padding:24px;display:flex;gap:8px;flex-wrap:wrap">
                <ks-check-tag pill :checked="selected === 'all'" @change="selected = 'all'">
                    <template #icon>
                        <svg viewBox="0 0 24 24" width="16" height="16"><path fill="currentColor" d="M4 11h6V4H4v7m0 9h6v-7H4v7m9 0h6v-7h-6v7m0-16v7h6V4h-6Z"/></svg>
                    </template>
                    All Categories
                </ks-check-tag>
                <ks-check-tag pill :checked="selected === 'core'" @change="selected = 'core'">
                    <template #icon>
                        <svg viewBox="0 0 24 24" width="16" height="16"><path fill="currentColor" d="M12 15.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7Z"/></svg>
                    </template>
                    Core
                </ks-check-tag>
                <ks-check-tag pill :checked="selected === 'cloud'" @change="selected = 'cloud'">
                    <template #icon>
                        <svg viewBox="0 0 24 24" width="16" height="16"><path fill="currentColor" d="M19 18H6a4 4 0 1 1 .7-7.9A6 6 0 0 1 18 11a3.5 3.5 0 0 1 1 7Z"/></svg>
                    </template>
                    Cloud
                </ks-check-tag>
                <ks-check-tag pill :checked="selected === 'data'">No icon</ks-check-tag>
            </div>
        `,
    }),
    async play({canvasElement}) {
        await expect(canvasElement.querySelector(".kel-check-tag--pill")).toBeTruthy()
    },
    parameters: {controls: {disable: true}},
}

/** Icon, default variant */
export const DefaultWithIcon: Story = {
    render: () => ({
        components: {KsCheckTag},
        setup() {
            const selected = ref<string>("variables")
            return {selected}
        },
        template: `
            <div style="padding:24px;display:flex;gap:8px;flex-wrap:wrap">
                <ks-check-tag :checked="selected === 'inputs'" @change="selected = 'inputs'">
                    <template #icon>
                        <svg viewBox="0 0 24 24" width="16" height="16"><path fill="currentColor" d="M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm0 2v14h14V5H5Z"/></svg>
                    </template>
                    Inputs
                </ks-check-tag>
                <ks-check-tag :checked="selected === 'variables'" @change="selected = 'variables'">
                    <template #icon>
                        <svg viewBox="0 0 24 24" width="16" height="16"><path fill="currentColor" d="M12 15.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7Z"/></svg>
                    </template>
                    Variables
                </ks-check-tag>
                <ks-check-tag :checked="false">No icon</ks-check-tag>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const icon = canvasElement.querySelector(".kel-check-tag:not(.kel-check-tag--pill) .kel-check-tag__icon")
        await expect(icon).toBeTruthy()
    },
    parameters: {controls: {disable: true}},
}

/** Multi-select group */
export const MultiSelectGroup: Story = {
    render: () => ({
        components: {KsCheckTag},
        setup() {
            const selected = ref<string[]>(["flows"])
            const tags = ["flows", "executions", "namespaces", "triggers", "logs"]
            function toggle(tag: string) {
                const idx = selected.value.indexOf(tag)
                if (idx >= 0) selected.value.splice(idx, 1)
                else selected.value.push(tag)
            }
            return {tags, selected, toggle}
        },
        template: `
            <div style="padding:24px">
                <div style="display:flex;gap:8px;flex-wrap:wrap">
                    <ks-check-tag
                        v-for="tag in tags"
                        :key="tag"
                        :checked="selected.includes(tag)"
                        @change="toggle(tag)"
                    >{{ tag }}</ks-check-tag>
                </div>
                <p style="margin-top:12px;font-size:13px;opacity:0.6">
                    Selected: {{ selected.join(', ') || '(none)' }}
                </p>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}
