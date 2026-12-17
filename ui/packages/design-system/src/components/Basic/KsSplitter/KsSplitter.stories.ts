import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {within, expect} from "storybook/test"
import KsSplitter from "./KsSplitter.vue"
import KsSplitterPanel from "./KsSplitterPanel.vue"

const meta: Meta<typeof KsSplitter> = {
    title: "Components/Basic/KsSplitter",
    component: KsSplitter,
    tags: ["autodocs"],
    parameters: {
        docs: {
            description: {
                component:
                    "KsSplitter is the Kestra design-system abstraction over `ElSplitter` from Element Plus. " +
                    "It divides a container into resizable panels.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof KsSplitter>

/** Default horizontal splitter */
export const Default: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:300px">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="30%" min="20%">
                        <div style="padding:16px;background:var(--ks-bg-base);height:100%">
                            <h4 style="margin:0 0 8px">Left Panel</h4>
                            <p style="margin:0;opacity:0.6;font-size:13px">Sidebar content</p>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <div style="padding:16px;height:100%">
                            <h4 style="margin:0 0 8px">Right Panel</h4>
                            <p style="margin:0;opacity:0.6;font-size:13px">Main content area</p>
                        </div>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await expect(canvas.getByText("Left Panel")).toBeTruthy()
        await expect(canvas.getByText("Right Panel")).toBeTruthy()

        const dragger = canvasElement.querySelector(".kel-splitter-bar__dragger-horizontal")!
        await expect(getComputedStyle(dragger).width).toBe("8px")
    },
    parameters: {controls: {disable: true}},
}

/** Vertical splitter */
export const Vertical: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:400px">
                <ks-splitter layout="vertical" style="height:100%">
                    <ks-splitter-panel size="40%" min="20%">
                        <div style="padding:16px;height:100%">
                            <h4 style="margin:0 0 8px">Top Panel</h4>
                            <p style="margin:0;opacity:0.6;font-size:13px">Upper content area</p>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <div style="padding:16px;height:100%">
                            <h4 style="margin:0 0 8px">Bottom Panel</h4>
                            <p style="margin:0;opacity:0.6;font-size:13px">Lower content area</p>
                        </div>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const dragger = canvasElement.querySelector(".kel-splitter-bar__dragger-vertical")!
        await expect(getComputedStyle(dragger).height).toBe("8px")
    },
    parameters: {controls: {disable: true}},
}

/** Three-panel layout */
export const ThreePanels: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:300px">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="20%" min="15%">
                        <div style="padding:12px;height:100%;font-size:13px">
                            <strong>Navigator</strong>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <div style="padding:12px;height:100%;font-size:13px">
                            <strong>Editor</strong>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel size="25%" min="15%">
                        <div style="padding:12px;height:100%;font-size:13px">
                            <strong>Properties</strong>
                        </div>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Size constraints – panels respect min and max */
export const SizeConstraints: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:280px">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="40%" min="25%" max="60%">
                        <div style="padding:16px;height:100%">
                            <p style="margin:0;font-size:13px">Min 25% · Max 60%</p>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <div style="padding:16px;height:100%">
                            <p style="margin:0;font-size:13px">Takes remaining space</p>
                        </div>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Non-resizable panel */
export const NonResizable: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:280px">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="240px" :resizable="false">
                        <div style="padding:16px;height:100%">
                            <p style="margin:0;font-size:13px;opacity:0.6">Fixed sidebar (240px, non-resizable)</p>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <div style="padding:16px;height:100%">
                            <p style="margin:0;font-size:13px">Flexible main area</p>
                        </div>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Nested splitters */
export const Nested: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:360px">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="25%" min="15%">
                        <div style="padding:12px;height:100%">
                            <strong style="font-size:13px">Sidebar</strong>
                        </div>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <ks-splitter layout="vertical" style="height:100%">
                            <ks-splitter-panel size="60%">
                                <div style="padding:12px;height:100%">
                                    <strong style="font-size:13px">Editor</strong>
                                </div>
                            </ks-splitter-panel>
                            <ks-splitter-panel>
                                <div style="padding:12px;height:100%">
                                    <strong style="font-size:13px">Terminal</strong>
                                </div>
                            </ks-splitter-panel>
                        </ks-splitter>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    parameters: {controls: {disable: true}},
}

/** Panel variables set around a splitter style its own panels only, not those of a splitter nested inside them */
export const NestedInStyledSplitter: Story = {
    render: () => ({
        components: {KsSplitter, KsSplitterPanel},
        template: `
            <div style="padding:24px;height:360px;--ks-splitter-bar-size:4px;--ks-splitter-panel-display:grid;--ks-splitter-panel-rows:auto 1fr">
                <ks-splitter style="height:100%">
                    <ks-splitter-panel size="30%" data-test="outer-panel">
                        <strong style="font-size:13px">Styled panel</strong>
                    </ks-splitter-panel>
                    <ks-splitter-panel>
                        <ks-splitter style="height:100%">
                            <ks-splitter-panel data-test="inner-panel">
                                <strong style="font-size:13px">Nested panel</strong>
                            </ks-splitter-panel>
                            <ks-splitter-panel>
                                <strong style="font-size:13px">Nested panel</strong>
                            </ks-splitter-panel>
                        </ks-splitter>
                    </ks-splitter-panel>
                </ks-splitter>
            </div>
        `,
    }),
    async play({canvasElement}) {
        const outer = canvasElement.querySelector<HTMLElement>("[data-test=outer-panel]")!
        const inner = canvasElement.querySelector<HTMLElement>("[data-test=inner-panel]")!
        await expect(getComputedStyle(outer).display).toBe("grid")
        await expect(getComputedStyle(inner).display).toBe("block")
        await expect(getComputedStyle(inner).gridTemplateRows).toBe("none")
    },
    parameters: {controls: {disable: true}},
}
