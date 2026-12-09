import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {ref} from "vue"
import KsSteps from "./KsSteps.vue"
import KsStep from "./KsStep.vue"
import AccountOutline from "vue-material-design-icons/AccountOutline.vue"
import MessageOutline from "vue-material-design-icons/MessageOutline.vue"
import LightningBolt from "vue-material-design-icons/LightningBolt.vue"

const meta: Meta<typeof KsSteps> = {
    title: "Components/Navigation/KsSteps",
    component: KsSteps,
    tags: ["autodocs"],
    argTypes: {
        direction: {control: "select", options: ["horizontal", "vertical"]},
        size: {control: "select", options: ["default", "small"]},
    },
    parameters: {
        docs: {description: {component: "KsSteps is the Kestra design-system abstraction over `ElSteps` from Element Plus."}},
    },
}
export default meta
type Story = StoryObj<typeof KsSteps>

export const Default: Story = {
    render: (args) => ({
        components: {KsSteps, KsStep},
        setup() {
            const active = ref(args.active ?? 1)
            return {args, active}
        },
        template: `
            <div style="padding:24px">
                <ks-steps v-bind="args" :active="active">
                    <ks-step title="Step 1" description="First step" />
                    <ks-step title="Step 2" description="Second step" />
                    <ks-step title="Step 3" description="Third step" />
                </ks-steps>
                <div style="margin-top:16px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Previous</button>
                    <button @click="active = Math.min(3, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
    args: {
        active: 1,
        direction: "horizontal",
        space: "",
        finishStatus: "finish",
        processStatus: "process",
        simple: false,
        alignCenter: false,
        size: "default",
        variant: "steps",
    },
}

/** With finish status – shows completion state */
export const WithStatus: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        template: `
            <div style="padding:24px">
                <ks-steps :active="2" finish-status="success">
                    <ks-step title="Step 1" />
                    <ks-step title="Step 2" />
                    <ks-step title="Step 3" />
                    <ks-step title="Step 4" />
                </ks-steps>
            </div>
        `,
    }),
}

/** Progress bar: passed, current and upcoming segments */
export const Bar: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        template: `
            <div style="padding:24px">
                <ks-steps variant="bar">
                    <ks-step title="Sent" status="success" />
                    <ks-step title="Waiting for approval" status="process" />
                    <ks-step title="Being provisioned" status="wait" />
                    <ks-step title="Ready" status="wait" />
                </ks-steps>
            </div>
        `,
    }),
}

/** Progress bar stopped on a step: the segment a process ended on without going further */
export const BarStopped: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        template: `
            <div style="padding:24px">
                <ks-steps variant="bar">
                    <ks-step title="Sent" status="success" />
                    <ks-step title="Denied" status="error" />
                    <ks-step title="Being provisioned" status="wait" />
                    <ks-step title="Ready" status="wait" />
                </ks-steps>
            </div>
        `,
    }),
}

/** Center aligned titles */
export const AlignCenter: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        template: `
            <div style="padding:24px">
                <ks-steps :active="1" align-center>
                    <ks-step title="Step 1" description="First step" />
                    <ks-step title="Step 2" description="Second step" />
                    <ks-step title="Step 3" description="Third step" />
                </ks-steps>
            </div>
        `,
    }),
}

/** Simple step bar */
export const Simple: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        setup() { return {active: ref(1)} },
        template: `
            <div style="padding:24px">
                <ks-steps :active="active" simple>
                    <ks-step title="Step 1" />
                    <ks-step title="Step 2" />
                    <ks-step title="Step 3" />
                </ks-steps>
                <div style="margin-top:12px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Prev</button>
                    <button @click="active = Math.min(3, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
}

/** Horizontal with align-center — connector line spans the gap between step heads */
export const HorizontalWithConnector: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        setup() { return {active: ref(1)} },
        template: `
            <div style="padding:24px">
                <ks-steps :active="active" align-center finish-status="success">
                    <ks-step title="Step 1" />
                    <ks-step title="Step 2" />
                    <ks-step title="Step 3" />
                    <ks-step title="Step 4" />
                </ks-steps>
                <div style="margin-top:12px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Prev</button>
                    <button @click="active = Math.min(4, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
}

export const Vertical: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        setup() { return {active: ref(1), space: ref(60)} },
        template: `
            <div style="padding:24px">
                <ks-steps :active direction="vertical" :space>
                    <ks-step title="Step 1" />
                    <ks-step title="Step 2" />
                    <ks-step title="Step 3" />
                </ks-steps>
                <div style="margin-top:12px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Prev</button>
                    <button @click="active = Math.min(4, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
}

export const VerticalWithIcon: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        setup() {
            return {active: ref(0), space: ref(60), AccountOutline, MessageOutline, LightningBolt}
        },
        template: `
            <div style="padding:24px;max-width:240px">
                <ks-steps :active direction="vertical" :space finish-status="success">
                    <ks-step :icon="AccountOutline" title="Create admin user" />
                    <ks-step :icon="MessageOutline" title="Tell us more" />
                    <ks-step :icon="LightningBolt" title="Start Kestra UI" />
                </ks-steps>
                <div style="margin-top:12px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Prev</button>
                    <button @click="active = Math.min(4, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
}

export const SmallWithIcon: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsSteps, KsStep},
        setup() {
            return {active: ref(1), space: ref(48), AccountOutline, MessageOutline, LightningBolt}
        },
        template: `
            <div style="padding:24px;max-width:240px">
                <ks-steps :active direction="vertical" :space size="small" finish-status="success">
                    <ks-step :icon="AccountOutline" title="Create admin user" />
                    <ks-step :icon="MessageOutline" title="Tell us more" />
                    <ks-step :icon="LightningBolt" title="Start Kestra UI" />
                </ks-steps>
                <div style="margin-top:12px;display:flex;gap:8px">
                    <button @click="active = Math.max(0, active - 1)">Prev</button>
                    <button @click="active = Math.min(4, active + 1)">Next</button>
                </div>
            </div>
        `,
    }),
}
