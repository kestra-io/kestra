import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect} from "storybook/test"
import KsAlert from "./KsAlert.vue"
import KsButton from "../Basic/KsButton/KsButton.vue"
import CloseCircleOutline from "vue-material-design-icons/CloseCircleOutline.vue"

const meta: Meta<typeof KsAlert> = {
    title: "Components/Feedback/KsAlert",
    component: KsAlert,
    tags: ["autodocs"],
    argTypes: {
        type: {control: "select", options: ["success", "warning", "info", "error"]},
        showIcon: {control: "boolean"},
        closable: {control: "boolean"},
        center: {control: "boolean"},
        banner: {control: "boolean"},
    },
    parameters: {
        docs: {description: {component: "KsAlert is the Kestra design-system abstraction over `ElAlert` from Element Plus."}},
    },
}
export default meta
type Story = StoryObj<typeof KsAlert>

export const Default: Story = {
    render: (args) => ({
        components: {KsAlert},
        setup() { return {args} },
        template: "<div style=\"padding:24px\"><ks-alert v-bind=\"args\" /></div>",
    }),
    args: {
        type: "info",
        title: "This is an info alert",
        description: "",
        closable: true,
        showIcon: true,
        center: false,
        banner: false,
    },
}

export const Types: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert type="success" title="Success message" show-icon />
                <ks-alert type="info" title="Info message" show-icon />
                <ks-alert type="warning" title="Warning message" show-icon />
                <ks-alert type="error" title="Error message" show-icon />
            </div>
        `,
    }),
    async play({canvasElement}) {
        const resolved = (token: string) => {
            const probe = document.createElement("span")
            probe.style.color = `var(${token})`
            canvasElement.append(probe)
            const color = getComputedStyle(probe).color
            probe.remove()
            return color
        }

        const alerts = [...canvasElement.querySelectorAll(".kel-alert")]
        await expect(alerts).toHaveLength(4)

        for (const [index, type] of ["success", "info", "warning", "error"].entries()) {
            const styles = getComputedStyle(alerts[index])
            await expect(styles.backgroundColor).toBe(resolved(`--ks-bg-${type}`))
            await expect(styles.borderTopColor).toBe(resolved(`--ks-border-${type}`))
            await expect(styles.color).toBe(resolved(`--ks-text-${type}`))
            await expect(getComputedStyle(alerts[index].querySelector(".kel-alert__icon") as Element).color)
                .toBe(resolved(`--ks-icon-${type}`))
        }
    },
}

export const WithDescription: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert
                    type="warning"
                    title="Deprecation Warning"
                    description="This feature will be removed in the next major version."
                    show-icon
                    :closable="false"
                />
            </div>
        `,
    }),
}

/** With icon and description – all types */
export const WithNoIconAndDescription: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert type="success" title="Execution completed" description="All 12 tasks finished successfully in 1m 23s." :show-icon="false" :closable="false" />
                <ks-alert type="info" title="Scheduled run" description="Next execution is scheduled for today at 03:00 UTC." :show-icon="false" :closable="false" />
                <ks-alert type="warning" title="Resource limit approaching" description="CPU usage is at 85% of the allocated quota." :show-icon="false" :closable="false" />
                <ks-alert type="error" title="Task failed" description="Task 'fetch-data' failed with exit code 1. Check the logs for details." :show-icon="false" :closable="false" />
            </div>
        `,
    }),
}

/** A one-line alert centres in its box, and a wrapped one keeps the icon on its first line */
export const IconAlignment: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px;width:360px">
                <ks-alert data-test="one-line" type="info" :closable="false">Choose an id and a display name.</ks-alert>
                <ks-alert data-test="wrapped" type="error" :closable="false">Task fetch-data failed with exit code 1 after three retries. Check the logs of the last attempt for the stack trace.</ks-alert>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const centre = (rect: DOMRect) => (rect.top + rect.bottom) / 2
        const measure = (name: string) => {
            const alert = canvasElement.querySelector(`[data-test="${name}"]`)!
            const text = document.createRange()
            text.selectNodeContents(alert.querySelector(".kel-alert__description")!)
            return {
                alert: centre(alert.getBoundingClientRect()),
                icon: centre(alert.querySelector(".kel-alert__icon svg")!.getBoundingClientRect()),
                firstLine: centre(text.getClientRects()[0]),
            }
        }

        const oneLine = measure("one-line")
        await expect(Math.abs(oneLine.firstLine - oneLine.alert)).toBeLessThan(1)
        await expect(Math.abs(oneLine.icon - oneLine.alert)).toBeLessThan(1)

        const wrapped = measure("wrapped")
        await expect(Math.abs(wrapped.icon - wrapped.firstLine)).toBeLessThan(1)
    },
}

/** Centered text */
export const Centered: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert type="info" title="Centered alert" center show-icon />
                <ks-alert type="success" title="Centered with description" description="Text is horizontally centered." center show-icon :closable="false" />
            </div>
        `,
    }),
}


/** Full-width system banner: square, bottom rule only, body text in the primary text colour */
export const Banner: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="display:flex;flex-direction:column;gap:12px">
                <ks-alert type="warning" title="Your license expires in 12 days." banner center :closable="false" />
                <ks-alert type="error" title="Your license has expired." description="Contact your account manager to renew it." banner :closable="false" />
                <ks-alert type="info" title="You are impersonating jane@example.com." banner :closable="false" />
            </div>
        `,
    }),
    async play({canvasElement}) {
        const primary = document.createElement("span")
        primary.style.color = "var(--ks-text-primary)"
        canvasElement.append(primary)
        const primaryColor = getComputedStyle(primary).color
        primary.remove()

        const banners = [...canvasElement.querySelectorAll(".kel-alert.is-banner")]
        await expect(banners).toHaveLength(3)

        for (const banner of banners) {
            const styles = getComputedStyle(banner)
            await expect([styles.borderTopWidth, styles.borderRightWidth, styles.borderBottomWidth, styles.borderLeftWidth])
                .toEqual(["0px", "0px", "1px", "0px"])
            await expect(styles.borderTopLeftRadius).toBe("0px")
            await expect(styles.color).toBe(primaryColor)
        }

        const description = canvasElement.querySelector(".is-banner .kel-alert__description")
        await expect(getComputedStyle(description as Element).color).toBe(primaryColor)
    },
}

/** Closable */
export const Closable: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert type="info" title="Dismiss this" :closable="true" />
                <ks-alert type="warning" title="Dismiss this too" :closable="true" />
                <div style="width:360px">
                    <ks-alert data-test="long-title" type="warning" title="Three deployment leases expire within seven days, and three more have already expired." :closable="true" />
                </div>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const alert = canvasElement.querySelector("[data-test='long-title']")!
        const close = alert.querySelector(".kel-alert__close-btn")!.getBoundingClientRect()
        const title = alert.querySelector(".kel-alert__title")!.getBoundingClientRect()
        await expect(title.right).toBeLessThan(close.left)
    },
}

/** An action on the right of the title, such as the button that acts on what the alert reports. */
export const WithAction: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert, KsButton},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert type="info" title="This execution is waiting for a review. Approve or deny it to continue." :closable="false">
                    <template #action><ks-button size="small">Review</ks-button></template>
                </ks-alert>
                <ks-alert type="warning" title="Two flows use this secret." :closable="true">
                    <template #action><ks-button size="small">Show them</ks-button></template>
                </ks-alert>
            </div>
        `,
    }),
    async play({canvasElement}) {
        for (const alert of canvasElement.querySelectorAll(".kel-alert")) {
            const title = alert.querySelector(".ks-alert-title-text")!.getBoundingClientRect()
            const action = alert.querySelector(".ks-alert-action")!.getBoundingClientRect()
            const contentElement = alert.querySelector(".kel-alert__content")!
            const contentEnd = contentElement.getBoundingClientRect().right - parseFloat(getComputedStyle(contentElement).paddingRight)
            await expect(action.left).toBeGreaterThan(title.right)
            await expect(Math.round(contentEnd - action.right)).toBeLessThanOrEqual(1)
            const close = alert.querySelector(".kel-alert__close-btn")?.getBoundingClientRect()
            if (close) await expect(action.right).toBeLessThan(close.left)
        }
    },
}

export const CustomIcon: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert, CloseCircleOutline},
        template: `
            <div style="padding:24px;display:flex;flex-direction:column;gap:12px">
                <ks-alert data-test="custom" type="error" title="A saved filter already has this name." :closable="false">
                    <template #icon><CloseCircleOutline data-test="custom-icon" /></template>
                </ks-alert>
                <ks-alert data-test="default" type="error" title="Without the slot, the icon of the type is drawn." :closable="false" />
            </div>
        `,
    }),
    async play({canvasElement}) {
        const icon = (testId: string) => canvasElement.querySelector(`[data-test="${testId}"] .kel-alert__icon`)!
        await expect(icon("custom").querySelector("[data-test='custom-icon']")).not.toBeNull()
        await expect(icon("default").querySelector(".material-design-icon")).not.toBeNull()
        await expect(icon("default").querySelector("[data-test='custom-icon']")).toBeNull()
    },
}

export const Fill: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsAlert},
        template: `
            <div style="padding:24px;max-width:480px">
                <ks-alert type="error" fill>
                    <template #title>
                        <span style="display:flex;justify-content:space-between"><span>Execution failed</span><span>3 errors</span></span>
                    </template>
                    <div>last error was: a_very_long_unbroken_identifier_that_would_otherwise_widen_the_alert_past_its_container</div>
                </ks-alert>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const alert = canvasElement.querySelector(".kel-alert")!.getBoundingClientRect()
        const content = canvasElement.querySelector(".kel-alert__content")!.getBoundingClientRect()
        await expect(content.right).toBeLessThanOrEqual(alert.right)
    },
}
