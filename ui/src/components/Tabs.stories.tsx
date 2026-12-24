import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {ref} from "vue";
import {useRoute} from "vue-router";
import {expect, waitFor, within} from "storybook/test";
import Tabs, {type Tab} from "./Tabs.vue";
import {vueRouter} from "storybook-vue3-router";

const meta: Meta<typeof Tabs> = {
    title: "components/Tabs",
    component: Tabs,
    decorators: [
        vueRouter([
            {
                path: "/:tab?",
                name: "home",
                component: {template: "<div>home</div>"}
            },
        ])
    ],
}

export default meta;

const tabs = [
    {
        title: "Tab 1",
        name: "first",
    },
    {
        title: "Tab 2",
        name: "second",
    },
    {
        title: "Tab 3",
        name: "third",
    },
]

export const Default: StoryObj<typeof Tabs> = {
    render: () => ({
        setup(){
            const activeTab = ref<string | undefined>(tabs[0].name)

            function tabChanged(tab: Tab) {
                activeTab.value = tab.name
            }

            return () => <Tabs tabs={tabs} onChanged={tabChanged} embedActiveTab={activeTab.value} />
        }
    }),
}

export const RoutedPaddingClick: StoryObj<typeof Tabs> = {
    render: () => ({
        setup() {
            const route = useRoute()
            return () => (
                <div>
                    <Tabs tabs={tabs} routeName="home" />
                    <span data-test="tabs-story-active-param">{route.params.tab}</span>
                </div>
            )
        },
    }),
    play: async ({canvasElement}) => {
        const canvas = within(canvasElement)
        const item = canvas.getByText("Tab 2").closest("[role=tab]") as HTMLElement
        const rect = item.getBoundingClientRect()

        const hit = document.elementFromPoint(rect.left + 2, rect.top + 2) as HTMLElement
        hit.click()

        const param = canvasElement.querySelector("[data-test=tabs-story-active-param]")
        await waitFor(() => expect(param).toHaveTextContent("second"))
    },
}
