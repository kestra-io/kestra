import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, fn, userEvent, waitFor, within} from "storybook/test"
import KsJsonTree from "./KsJsonTree.vue"
import {KsCard} from "@kestra-io/design-system"

const NESTED_OBJECT = {
    event: "deploy.completed",
    status: "success",
    duration: 1840,
    timestamp: "2026-06-04T13:33:56.680Z",
    meta: {
        namespace: "company.data",
        flowId: "etl-pipeline",
        executionId: "4Q9z27FJ26FRIhdv037HtF",
    },
    tags: ["production", "scheduled"],
    error: null,
    retried: false,
}

const meta: Meta<typeof KsJsonTree> = {
    title: "Data/KsJsonTree",
    component: KsJsonTree,
    tags: ["autodocs"],
    argTypes: {
        defaultExpanded: {control: "boolean"},
    },
}

export default meta
type Story = StoryObj<typeof meta>

export const Object_Story: Story = {
    name: "Object",
    args: {value: NESTED_OBJECT, defaultExpanded: true, basePath: "", selectedPath: ""},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
}

export const Array_Story: Story = {
    name: "Array",
    args: {value: ["production", "scheduled", "data-team", "priority-high"], defaultExpanded: true},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
}

export const Collapsed: Story = {
    args: {value: NESTED_OBJECT, defaultExpanded: false},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} onSelect={selectSpy} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        await userEvent.click(canvas.getByText("variable_explorer.n_keys"))
        await waitFor(() => expect(canvas.getByText('"namespace"')).toBeTruthy())
        await waitFor(() => expect(selectSpy).toHaveBeenCalledWith(".meta", NESTED_OBJECT.meta))
    },
}

const selectSpy = fn()

export const DeeplyNested: Story = {
    args: {
        value: {
            level1: {
                level2: {
                    level3: {level4: {value: "deep"}, array: [1, 2, 3]},
                    sibling: true,
                },
                count: 42,
            },
            topLevel: "string",
        },
        defaultExpanded: true,
    },
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
}

export const MixedTypes: Story = {
    args: {
        value: {
            string: "hello world",
            number: 3.14,
            boolean: true,
            null_: null,
            array: [1, "two", false, null],
            nested: {a: 1, b: 2},
        },
        defaultExpanded: true,
    },
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
}

export const RowsWithGutter: Story = {
    args: {
        value: NESTED_OBJECT,
        selectedPath: "execution.meta.executionId",
        basePath: "execution",
        defaultExpanded: true
    },
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
}

/** Empty containers used to render as `[object Object]` and as a blank. */
export const EmptyContainers: Story = {
    args: {
        value: {outputFiles: {}, tags: [], nested: {inner: {}}, populated: {a: 1}},
        defaultExpanded: true,
    },
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        // Keys render quoted, so match the quoted form the component actually writes.
        await waitFor(() => expect(canvas.getByText("\"outputFiles\"")).toBeTruthy())
        expect(canvasElement.textContent).not.toContain("[object Object]")

        // One `{}` per empty object, and the empty array reads as `[]` rather than as a blank.
        expect(canvas.getAllByText("{}")).toHaveLength(2)
        expect(canvas.getByText("[]")).toBeTruthy()
    },
}

/** An empty root rendered nothing at all, which hid a log line whose message was `{}`. */
export const EmptyRoot: Story = {
    args: {value: {}, defaultExpanded: true},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        await waitFor(() => expect(within(canvasElement).getByText("{}")).toBeTruthy())
    },
}

export const EmptyRootArray: Story = {
    args: {value: [], defaultExpanded: true},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        await waitFor(() => expect(within(canvasElement).getByText("[]")).toBeTruthy())
    },
}

/** A leaf holding a storage URI reads as a file: a symbol for its type, named by its key. */
export const FileOutputs: Story = {
    args: {
        value: {
            outputFiles: {
                abc: "kestra:///company/team/6Yd2A/outputs/8f2c1d",
                "report.csv": "kestra:///company/team/6Yd2A/outputs/3a71bc.csv",
            },
            attachments: [
                "kestra:///company/team/6Yd2A/outputs/chart.png",
                "kestra:///company/team/6Yd2A/outputs/run.log",
            ],
            exitCode: 0,
        },
        defaultExpanded: true,
    },
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        // The key names the file, and the raw URI is left to the tooltip.
        await waitFor(() => expect(canvas.getByText("abc")).toBeTruthy())
        expect(canvasElement.textContent).not.toContain("kestra:///company")

        // An array index is no name, so those rows fall back to the URI's own segment.
        expect(canvas.getByText("chart.png")).toBeTruthy()

        expect(canvasElement.querySelector(".file-delimited-outline-icon")).toBeTruthy()
        expect(canvasElement.querySelector(".file-image-outline-icon")).toBeTruthy()
    },
}

const actionSpy = fn()

/** The `actions` slot puts controls at the end of each row, shown on hover; a click on them does not select the row. */
export const RowActions: Story = {
    args: {value: {meta: {flowId: "etl-pipeline"}, retried: false}, defaultExpanded: true},
    render: (args) => ({
        setup() {
            return () => (
                <KsCard style="font-size:13px;padding:1rem">
                    <KsJsonTree {...args} onSelect={actionSelectSpy} v-slots={{
                        actions: ({path}: {path: string}) => (
                            <button type="button" onClick={() => actionSpy(path)}>{`copy ${path}`}</button>
                        ),
                    }} />
                </KsCard>
            )
        },
    }),
    play: async ({canvasElement}: {canvasElement: HTMLElement}) => {
        const canvas = within(canvasElement)

        await userEvent.click(await canvas.findByRole("button", {name: "copy .meta.flowId"}))
        expect(actionSpy).toHaveBeenCalledWith(".meta.flowId")
        expect(actionSelectSpy).not.toHaveBeenCalled()
        expect(canvas.getAllByRole("button", {name: /^copy /})).toHaveLength(3)
    },
}

const actionSelectSpy = fn()
