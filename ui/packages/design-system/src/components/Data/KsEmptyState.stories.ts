import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect} from "storybook/test"
import KsEmptyState from "./KsEmptyState.vue"
import KsButton from "../Basic/KsButton/KsButton.vue"

const meta: Meta<typeof KsEmptyState> = {
    title: "Components/Data/KsEmptyState",
    component: KsEmptyState,
    tags: ["autodocs"],
    parameters: {
        docs: {
            description: {
                component:
                    "Onboarding empty state for surfaces that have no data yet. Renders a left-aligned artwork tile, title, description and an optional action button (slot). A `learnMore` URL adds a 'Learn more' button pointing at the feature's documentation.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof KsEmptyState>

export const Default: Story = {
    render: (args) => ({
        components: {KsEmptyState},
        setup() { return {args} },
        template: "<ks-empty-state v-bind=\"args\" />",
    }),
    args: {
        title: "You have no items yet!",
        description: "Add an item to get started.",
        learnMore: "",
    },
}

export const WithAction: Story = {
    render: () => ({
        components: {KsEmptyState, KsButton},
        template: `
            <ks-empty-state title="You have no apps yet!" description="Create an app to expose your flows as a hosted UI.">
                <template #action>
                    <ks-button type="primary">Create app</ks-button>
                </template>
            </ks-empty-state>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const WithLearnMore: Story = {
    render: () => ({
        components: {KsEmptyState, KsButton},
        template: `
            <ks-empty-state
                title="You have no policies yet!"
                description="Policies let you enforce rules on every flow in your tenant."
                learn-more="https://kestra.io/docs/enterprise/governance/policies"
            >
                <template #action>
                    <ks-button type="primary">Create policy</ks-button>
                </template>
            </ks-empty-state>
        `,
    }),
    parameters: {controls: {disable: true}},
}

export const SeveralActionsOnANarrowScreen: Story = {
    render: () => ({
        components: {KsEmptyState, KsButton},
        template: `
            <div data-test="narrow" style="width: 320px">
                <ks-empty-state
                    title="You have no deployments yet!"
                    description="A deployment is created each time a request from the Catalog runs."
                    learn-more="https://kestra.io/docs"
                >
                    <template #action>
                        <ks-button type="primary">New from catalog</ks-button>
                        <ks-button>Import existing</ks-button>
                    </template>
                </ks-empty-state>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
    play: async ({canvasElement}) => {
        const container = canvasElement.querySelector<HTMLElement>("[data-test='narrow']")!
        const right = container.getBoundingClientRect().right
        const actions = [...container.querySelectorAll<HTMLElement>("button, a")]
        await expect(actions).toHaveLength(3)
        for (const action of actions) {
            await expect(action.getBoundingClientRect().right).toBeLessThanOrEqual(right)
        }
    },
}

export const WithoutArtwork: Story = {
    render: () => ({
        components: {KsEmptyState},
        template:
            "<ks-empty-state title=\"Nothing here\" description=\"This variant has no artwork tile.\" />",
    }),
    parameters: {controls: {disable: true}},
}

export const TitleOnly: Story = {
    render: () => ({
        components: {KsEmptyState},
        template: "<ks-empty-state title=\"Nothing to show.\" />",
    }),
    parameters: {controls: {disable: true}},
}
