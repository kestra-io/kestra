import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, within} from "storybook/test"
import ApprovalDecisionCard from "./ApprovalDecisionCard.vue"

const meta: Meta<typeof ApprovalDecisionCard> = {
    title: "executions/ApprovalDecisionCard",
    component: ApprovalDecisionCard,
    args: {
        title: "Decision",
        by: "alice",
        byText: "Decided by alice",
        at: "2026-07-13T10:00:00Z",
    },
    render: (args) => ({
        components: {ApprovalDecisionCard},
        setup: () => ({args}),
        template: "<div style=\"width:20rem\"><ApprovalDecisionCard v-bind=\"args\" data-test=\"decision-card\" /></div>",
    }),
}
export default meta
type Story = StoryObj<typeof ApprovalDecisionCard>

const tokenColor = (token: string) => {
    const probe = document.createElement("span")
    probe.style.color = `var(${token})`
    document.body.appendChild(probe)
    const color = getComputedStyle(probe).color
    probe.remove()
    return color
}

const expectOutcome = async (canvasElement: HTMLElement, token: string, icon: string) => {
    const card = await within(canvasElement).findByText("Decision").then(title => title.closest<HTMLElement>("[data-test='decision-card']")!)
    await expect(getComputedStyle(card).borderLeftColor).toBe(tokenColor(token))
    await expect(card.querySelector(`.${icon}`)).not.toBeNull()
    return card
}

export const Approved: Story = {
    args: {outcome: "APPROVED", reason: "Approved", note: "Plan checked, go", inputs: {rollout: "full"}},
    async play({canvasElement}) {
        await expectOutcome(canvasElement, "--ks-border-success", "check-circle-outline-icon")
        const canvas = within(canvasElement)
        await expect(await canvas.findByText("\"rollout\"")).toBeVisible()
        await expect(canvas.getByText("Plan checked, go")).toBeVisible()
        await expect(canvas.getByText("Decided by alice")).toBeVisible()
    },
}

export const Denied: Story = {
    args: {outcome: "DENIED", reason: "Denied", note: "Over budget for this sprint, retry tonight"},
    async play({canvasElement}) {
        await expectOutcome(canvasElement, "--ks-border-error", "close-circle-outline-icon")
    },
}

/** Nobody decided: the date is shown on its own, without an avatar. */
export const Expired: Story = {
    args: {outcome: "EXPIRED", reason: "Expired", by: undefined, byText: undefined},
    async play({canvasElement}) {
        const card = await expectOutcome(canvasElement, "--ks-border-warning", "timer-sand-complete-icon")
        await expect(card.querySelector("[data-test='decision-at']")).toBeVisible()
        await expect(card.querySelector("[data-test='decision-by']")).toBeNull()
        await expect(within(canvasElement).queryByText("AL")).toBeNull()
    },
}

export const Cancelled: Story = {
    args: {outcome: "CANCELLED", reason: "Cancelled", byText: "Cancelled by alice"},
    async play({canvasElement}) {
        await expectOutcome(canvasElement, "--ks-border-strong", "cancel-icon")
    },
}

export const Killed: Story = {
    args: {outcome: "KILLED", reason: "Killed", by: undefined, byText: undefined, at: undefined},
    async play({canvasElement}) {
        await expectOutcome(canvasElement, "--ks-border-strong", "stop-circle-outline-icon")
    },
}

/** The card sits in the 22rem review panel, so unbroken text has to wrap instead of being cut. */
export const LongContent: Story = {
    args: {
        outcome: "DENIED",
        reason: "Denied",
        note: "https://example.com/plans/" + "a1b2c3d4".repeat(16),
        by: "firstname.lastname",
        byText: "Decided by firstname.lastname.with.a.long.address@subsidiary.example.com",
    },
    async play({canvasElement}) {
        const card = await expectOutcome(canvasElement, "--ks-border-error", "close-circle-outline-icon")
        for (const text of card.querySelectorAll("[data-test='decision-note'], [data-test='decision-by']")) {
            await expect(text.scrollWidth).toBeLessThanOrEqual(text.clientWidth)
        }
    },
}

/** In a container that draws the frame: the tint runs edge to edge, with what comes next at the bottom. */
export const Flush: Story = {
    args: {outcome: "DENIED", reason: "Denied", note: "Over budget for this sprint, retry tonight", flush: true},
    render: (args) => ({
        components: {ApprovalDecisionCard},
        setup: () => ({args}),
        template: "<div style=\"width:20rem\"><ApprovalDecisionCard v-bind=\"args\" data-test=\"decision-card\"><button>Open the request</button></ApprovalDecisionCard></div>",
    }),
    async play({canvasElement}) {
        const card = canvasElement.querySelector<HTMLElement>("[data-test='decision-card']")!
        const styles = getComputedStyle(card)
        await expect(styles.borderLeftWidth).toBe("0px")
        await expect(styles.borderTopLeftRadius).toBe("0px")
        await expect(styles.backgroundColor).not.toBe(getComputedStyle(document.body).backgroundColor)
        await expect(within(card).getByRole("button", {name: "Open the request"})).toBeVisible()
    },
}
