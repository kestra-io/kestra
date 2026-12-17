import {ref} from "vue";
import {useRoute} from "vue-router";
import {expect, waitFor, within} from "storybook/test";
import Tabs from "../../../src/components/Tabs.vue";
import {vueRouter} from "storybook-vue3-router";

const meta = {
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

/**
 * @type {import('@storybook/vue3-vite').StoryObj<typeof ShowCase>}
 */
export const Default = {
    render: () => ({
        setup(){
            const activeTab = ref(tabs[0].name)

            function tabChanged(tab) {
                activeTab.value = tab.name
            }

            return () => <Tabs tabs={tabs} onChanged={tabChanged} embedActiveTab={activeTab.value} />
        }
    }),
}
export const RoutedPaddingClick = {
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
        const item = canvas.getByText("Tab 2").closest("[role=tab]")
        const rect = item.getBoundingClientRect()

        const hit = document.elementFromPoint(rect.left + 2, rect.top + 2)
        hit.click()

        const param = canvasElement.querySelector("[data-test=tabs-story-active-param]")
        await waitFor(() => expect(param).toHaveTextContent("second"))
    },
}
