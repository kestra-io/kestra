import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {provide} from "vue";
import {expect, fireEvent, userEvent, waitFor, within} from "storybook/test";
import {vueRouter} from "storybook-vue3-router";
import FileExplorer, {FILES_OPEN_TAB_INJECTION_KEY, FILES_CLOSE_TAB_INJECTION_KEY} from "./FileExplorer.vue";
import {setMockClient, type AxiosLikeClient} from "@kestra-io/kestra-sdk"
import {mockResponse, mockStoryApiRoutes} from "../../../.storybook/apiMock"

const FILES = [
    {fileName: "directory 1", type: "Directory"},
    {fileName: "directory 2", type: "Directory"},
    {fileName: "animals.txt", type: "File"},
]

const meta: Meta<typeof FileExplorer> = {
    title: "inputs/FileExplorer",
    component: FileExplorer,
    decorators: [
        vueRouter([
            {
                path: "/",
                component: {template: "<div></div>"}
            },
        ])
    ]
}

export default meta;

export const Default: StoryObj<typeof FileExplorer> = {
    render: () => ({
        setup() {
            const axios: Partial<AxiosLikeClient> = {}

            provide(FILES_OPEN_TAB_INJECTION_KEY, () => {})
            provide(FILES_CLOSE_TAB_INJECTION_KEY, () => false)


            axios.get = async <T,>() => mockResponse<T>(FILES)

            setMockClient(axios);
            mockStoryApiRoutes({"GET /namespaces/:namespace/files/directory": FILES});


            return () => <div style="margin: 1rem;">
                <FileExplorer currentNS="example"/>
            </div>
        }
    })
};

export const ContextMenuDismissal: StoryObj<typeof FileExplorer> = {
    ...Default,
    play: async ({canvasElement}) => {
        const canvas = within(canvasElement)
        const file = await canvas.findByText("animals.txt")
        const explorer = canvasElement.querySelector<HTMLElement>("[data-test='file-explorer']")!
        const menu = () => canvasElement.querySelector("[data-test='file-explorer-context-menu']")

        const openMenu = async () => {
            await fireEvent.contextMenu(explorer)
            await waitFor(() => expect(menu()).toBeInTheDocument())
        }

        await openMenu()
        await userEvent.keyboard("{Escape}")
        await waitFor(() => expect(menu()).not.toBeInTheDocument())

        await openMenu()
        await userEvent.click(file)
        await waitFor(() => expect(menu()).not.toBeInTheDocument())

        await openMenu()
        await fireEvent.contextMenu(file)
        await waitFor(() => expect(menu()).not.toBeInTheDocument())
    },
};
