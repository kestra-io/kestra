import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import KsCard from "./KsCard.vue"
import KsButton from "../Basic/KsButton/KsButton.vue"

const meta: Meta<typeof KsCard> = {
    title: "Components/Data/KsCard",
    component: KsCard,
    tags: ["autodocs"],
    argTypes: {
        shadow: {control: "select", options: ["always", "hover", "never"]},
    },
    parameters: {
        docs: {description: {component: "KsCard is the Kestra design-system abstraction over `ElCard` from Element Plus. Only the props, events and slots actually used across the Kestra UI are exposed."}},
    },
}
export default meta
type Story = StoryObj<typeof KsCard>

export const Default: Story = {
    render: (args) => ({
        components: {KsCard},
        setup() { return {args} },
        template: `
            <div style="padding:24px;max-width:400px">
                <ks-card v-bind="args">
                    <template #header><strong>Flow Details</strong></template>
                    <p>Namespace: company.team.payments</p>
                    <p>Last run: 2 hours ago</p>
                </ks-card>
            </div>
        `,
    }),
    args: {shadow: "always"},
}

export const NoShadow: Story = {
    render: () => ({
        components: {KsCard},
        template: `
            <div style="padding:24px;max-width:400px">
                <ks-card shadow="never">
                    <p>Card with no shadow</p>
                </ks-card>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Shadow variants – always, hover, never */
export const Shadow: Story = {
    render: () => ({
        components: {KsCard},
        template: `
            <div style="padding:24px;display:flex;gap:16px;flex-wrap:wrap">
                <ks-card shadow="always" style="width:180px">
                    <template #header>Always</template>
                    <p style="font-size:13px">Shadow always visible</p>
                </ks-card>
                <ks-card shadow="hover" style="width:180px">
                    <template #header>Hover</template>
                    <p style="font-size:13px">Shadow on hover only</p>
                </ks-card>
                <ks-card shadow="never" style="width:180px">
                    <template #header>Never</template>
                    <p style="font-size:13px">No shadow</p>
                </ks-card>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Simple card – no header */
export const Simple: Story = {
    render: () => ({
        components: {KsCard},
        template: `
            <div style="padding:24px;max-width:400px">
                <ks-card shadow="never">
                    <p style="margin:0">A simple card with just body content and no header section.</p>
                </ks-card>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const WithFooter: Story = {
    render: () => ({
        components: {KsCard, KsButton},
        template: `
            <div style="padding:24px;max-width:400px">
                <ks-card shadow="never">
                    <template #header>Card with Footer</template>
                    <p>Card body content</p>
                    <template #footer>
                        <div style="display:flex;justify-content:flex-end;gap:8px">
                            <ks-button>Cancel</ks-button>
                            <ks-button type="primary">Save</ks-button>
                        </div>
                    </template>
                </ks-card>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Collapsible: the header row folds the body, the actions on its right keep working. */
export const Collapsible: Story = {
    render: () => ({
        components: {KsCard, KsButton},
        template: `
            <div style="padding:24px;max-width:400px">
                <ks-card collapsible shadow="never">
                    <template #header><strong>Linked executions · 3</strong></template>
                    <template #headerActions><ks-button link>Attach</ks-button></template>
                    <p>payout · company.finance</p>
                    <p>refund · company.finance</p>
                </ks-card>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(canvas.getByText("payout · company.finance")).toBeVisible()
        await userEvent.click(canvas.getByRole("button", {name: /collapse/i}))
        await expect(canvas.getByText("payout · company.finance")).not.toBeVisible()
        await userEvent.click(canvas.getByText("Linked executions · 3"))
        await expect(canvas.getByText("payout · company.finance")).toBeVisible()
    },
}

/** Sticky footer: the actions stay in view while a tall card scrolls, then settle at its end. */
export const StickyFooter: Story = {
    render: () => ({
        components: {KsCard, KsButton},
        template: `
            <div data-test="page" style="height:300px;overflow:auto;max-width:400px">
                <ks-card stickyFooter shadow="never">
                    <template #header>Plan</template>
                    <div style="position:relative;z-index:1000">
                        <button v-for="n in 40" :key="n" style="display:block">Change {{ n }}</button>
                    </div>
                    <template #footer><ks-button type="primary">Approve</ks-button></template>
                </ks-card>
                <p style="height:300px">Activity</p>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        const page = canvasElement.querySelector<HTMLElement>("[data-test=page]")!
        const button = canvas.getByRole("button", {name: "Approve"})
        const footer = button.closest(".kel-card__footer")!
        const gap = () => page.getBoundingClientRect().bottom - footer.getBoundingClientRect().bottom
        const {left, top} = button.getBoundingClientRect()

        await expect(Math.abs(gap())).toBeLessThan(2)
        await expect(button).toContainElement(document.elementFromPoint(left + 8, top + 8) as HTMLElement)
        page.scrollTop = 200
        await expect(Math.abs(gap())).toBeLessThan(2)

        const footerTop = footer.getBoundingClientRect().top
        const behindFooter = canvas.getAllByRole("button", {name: /^Change/}).find(change => change.getBoundingClientRect().top >= footerTop)!
        await waitFor(() => {
            behindFooter.blur()
            behindFooter.focus()
            expect(behindFooter.getBoundingClientRect().bottom).toBeLessThanOrEqual(footerTop + 1)
        })

        page.scrollTop = page.scrollHeight
        await expect(gap()).toBeGreaterThan(200)
    },
}
