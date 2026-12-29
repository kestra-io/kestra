import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, waitFor, within} from "storybook/test"

import Vars from "./Vars.vue"

const meta: Meta<typeof Vars> = {
    title: "Components/Executions/Vars",
    component: Vars,
}

export default meta
type Story = StoryObj<typeof meta>;

/** Only thousands are grouped: a grouped decimal reads as another number. */
export const DecimalOutput: Story = {
    args: {data: {amount: 1234.5678}, execution: {id: "execution"}},
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        await waitFor(() => expect(canvas.getByText("1 234.5678")).toBeTruthy())
    },
}
