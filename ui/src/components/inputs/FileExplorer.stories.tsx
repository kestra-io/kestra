import type {Meta, StoryObj} from "@storybook/vue3-vite";
import {provide, ref} from "vue";
import {expect, fireEvent, userEvent, waitFor, within} from "storybook/test";
import {vueRouter} from "storybook-vue3-router";
import FileExplorer, {FILES_ACTIVE_PATH_INJECTION_KEY, FILES_OPEN_TAB_INJECTION_KEY, FILES_CLOSE_TAB_INJECTION_KEY} from "./FileExplorer.vue";
import {setMockClient, type AxiosLikeClient} from "@kestra-io/kestra-sdk"
import {mockResponse, mockStoryApiRoutes, type ApiRouteContext} from "../../../.storybook/apiMock"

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

const NESTED_FILES = [
    {fileName: "nested.txt", type: "File"},
]

const activePath = ref<string>()

const selectedRows = (canvasElement: HTMLElement) =>
    Array.from(canvasElement.querySelectorAll<HTMLElement>("[data-test='file-tree-node'][data-selected='true']"))
        .map(row => row.textContent?.trim())

export const FollowsActiveTab: StoryObj<typeof FileExplorer> = {
    render: () => ({
        setup() {
            activePath.value = "animals.txt"
            provide(FILES_OPEN_TAB_INJECTION_KEY, () => {})
            provide(FILES_CLOSE_TAB_INJECTION_KEY, () => false)
            provide(FILES_ACTIVE_PATH_INJECTION_KEY, activePath)

            mockStoryApiRoutes({
                "GET /namespaces/:namespace/files/directory": ({query}: ApiRouteContext) =>
                    query.get("path") === "directory 1" ? NESTED_FILES : FILES,
            });

            return () => <div style="margin: 1rem;">
                <FileExplorer currentNS="example"/>
            </div>
        }
    }),
    async play({canvasElement}) {
        const canvas = within(canvasElement)
        await canvas.findByText("animals.txt")
        await waitFor(() => expect(selectedRows(canvasElement)).toEqual(["animals.txt"]))

        activePath.value = "directory 1/nested.txt"
        await canvas.findByText("nested.txt")
        await waitFor(() => expect(selectedRows(canvasElement)).toEqual(["nested.txt"]))

        activePath.value = undefined
        await waitFor(() => expect(selectedRows(canvasElement)).toEqual([]))
    },
};
