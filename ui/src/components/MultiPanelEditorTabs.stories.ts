import {markRaw} from "vue"
import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor, within} from "storybook/test"
import FileDocumentEditOutline from "vue-material-design-icons/FileDocumentEditOutline.vue"
import MouseRightClickOutline from "vue-material-design-icons/MouseRightClickOutline.vue"
import FileTreeOutline from "vue-material-design-icons/FileTreeOutline.vue"
import BookOpenOutline from "vue-material-design-icons/BookOpenOutline.vue"
import type {Tab} from "../utils/multiPanelTypes"
import MultiPanelEditorTabs from "./MultiPanelEditorTabs.vue"

const tab = (uid: string, label: string, icon: Tab["button"]["icon"]): Tab => ({
    uid,
    button: {label, icon: markRaw(icon)},
    component: markRaw({template: "<div />"}),
})

const tabs = [
    tab("code", "Flow Code", FileDocumentEditOutline),
    tab("nocode", "No Code", MouseRightClickOutline),
    tab("topology", "Topology", FileTreeOutline),
    tab("doc", "Documentation", BookOpenOutline),
]

const meta: Meta<typeof MultiPanelEditorTabs> = {
    title: "components/MultiPanelEditorTabs",
    component: MultiPanelEditorTabs,
    args: {tabs, openTabs: ["code", "nocode", "doc"], shownTabs: ["nocode", "doc"]},
    parameters: {
        docs: {
            description: {
                component:
                    "Flow editor panel bar. Flow Code is open but hidden behind No Code, so a click brings it to the front; a click on a shown panel closes it.",
            },
        },
    },
}
export default meta
type Story = StoryObj<typeof MultiPanelEditorTabs>

export const ShownHiddenAndClosed: Story = {
    async play({canvasElement}) {
        const button = (name: string) => within(canvasElement).getByRole("button", {name})

        await expect(button("No Code")).toHaveAttribute("data-panel-state", "shown")
        await expect(button("Flow Code")).toHaveAttribute("data-panel-state", "hidden")
        await expect(button("Flow Code")).toHaveAttribute("aria-pressed", "true")
        await expect(button("Topology")).toHaveAttribute("data-panel-state", "closed")
        await expect(getComputedStyle(button("Flow Code")).backgroundColor)
            .not.toBe(getComputedStyle(button("No Code")).backgroundColor)
    },
}

export const NarrowDropdown: Story = {
    decorators: [() => ({template: "<div style=\"width: 400px\"><story /></div>"})],
    async play({canvasElement}) {
        await userEvent.click(await within(canvasElement).findByRole("button", {name: /Select view/}))

        const item = async (name: string) => (await within(document.body).findByText(name)).closest("[data-panel-state]")
        await waitFor(async () => expect(await item("Flow Code")).toHaveAttribute("data-panel-state", "hidden"))
        await expect((await item("Flow Code"))?.querySelector(".check-icon")).toBeNull()
        await expect((await item("No Code"))?.querySelector(".check-icon")).not.toBeNull()
    },
}
