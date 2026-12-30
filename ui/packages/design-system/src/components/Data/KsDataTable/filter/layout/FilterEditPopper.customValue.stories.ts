import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {expect, fn, screen, userEvent, waitFor, within} from "storybook/test"
import FilterEditPopper from "./FilterEditPopper.vue"
import {Comparators, COMPARATOR_LABELS, type FilterKeyConfig} from "../utils/filterTypes"

const TYPES = [
    {label: "Instance", value: "aws.ec2.Instance", description: "aws.ec2.Instance", count: 3},
    {label: "Instance", value: "gcp.compute.Instance", description: "gcp.compute.Instance", count: 1},
    {label: "Table", value: "io.kestra.plugin.ee.assets.Table"},
]

const typeKey: FilterKeyConfig = {
    key: "type",
    label: "Type",
    valueType: "select",
    allowCustomValue: true,
    comparators: [Comparators.EQUALS, Comparators.NOT_EQUALS, Comparators.CONTAINS, Comparators.STARTS_WITH, Comparators.ENDS_WITH],
    valueProvider: async (options) => TYPES.filter(({value}) => value.toLowerCase().includes(options?.search?.toLowerCase() ?? "")),
}

const meta = {
    title: "Components/Data/KsFilter/Select editor with typed values",
    component: FilterEditPopper,
    args: {
        filterKey: typeKey,
        showComparatorSelection: true,
        filter: {
            id: "type",
            key: "type",
            keyLabel: "Type",
            comparator: Comparators.EQUALS,
            comparatorLabel: "",
            value: "",
            valueLabel: "",
        },
        onUpdate: fn(),
    },
} satisfies Meta<typeof FilterEditPopper>

export default meta
type Story = StoryObj<typeof meta>

export const SearchedByName: Story = {
    play: async ({canvasElement, args}) => {
        const input = await within(canvasElement).findByRole("combobox")
        await userEvent.click(input)
        await waitFor(() => expect(screen.getAllByRole("option")).toHaveLength(3))

        await userEvent.type(input, "GCP")
        await waitFor(() => expect(screen.queryByText("aws.ec2.Instance")).not.toBeInTheDocument())
        await userEvent.click(await screen.findByText("gcp.compute.Instance"))
        await waitFor(() => expect(args.onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({value: "gcp.compute.Instance", valueLabel: "Instance"})))
    },
}

export const TypedValue: Story = {
    play: async ({canvasElement, args}) => {
        const input = await within(canvasElement).findByRole("combobox")
        await userEvent.click(input)
        await userEvent.type(input, "AWS::EC2::VPC")
        await waitFor(() => expect(screen.getAllByRole("option").map(option => option.textContent)).toEqual(["AWS::EC2::VPC"]))
        await userEvent.keyboard("{Enter}")
        await waitFor(() => expect(args.onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({value: "AWS::EC2::VPC", valueLabel: "AWS::EC2::VPC"})))
    },
}

export const EnterWithMatches: Story = {
    play: async ({canvasElement, args}) => {
        const input = await within(canvasElement).findByRole("combobox")
        await userEvent.click(input)
        await userEvent.type(input, "gcp")
        await waitFor(() => expect(screen.queryByText("aws.ec2.Instance")).not.toBeInTheDocument())

        await userEvent.keyboard("{Enter}")
        await userEvent.keyboard("{ArrowDown}{Enter}")
        await waitFor(() => expect(args.onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({value: "gcp.compute.Instance"})))
        expect(args.onUpdate).not.toHaveBeenCalledWith(expect.objectContaining({value: "gcp"}))
    },
}

export const EnterAfterACorrectedSearch: Story = {
    play: async ({canvasElement, args}) => {
        const input = await within(canvasElement).findByRole("combobox")
        await userEvent.click(input)
        await userEvent.type(input, "gcx")
        await waitFor(() => expect(screen.getAllByRole("option").map(option => option.textContent)).toEqual(["gcx"]))

        await userEvent.type(input, "{Backspace}p")
        const match = await screen.findByText("gcp.compute.Instance")
        await userEvent.keyboard("{Enter}")
        await userEvent.click(match)
        await waitFor(() => expect(args.onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({value: "gcp.compute.Instance"})))
        expect(args.onUpdate).not.toHaveBeenCalledWith(expect.objectContaining({value: "gcp"}))
    },
}

export const ExistingUnlistedValue: Story = {
    args: {filter: {...meta.args.filter, value: "AWS::EC2::VPC", valueLabel: "AWS::EC2::VPC"}},
    play: async ({canvasElement, args}) => {
        const canvas = within(canvasElement)
        await waitFor(() => expect(canvas.getAllByText("AWS::EC2::VPC").length).toBeGreaterThan(0))

        for (const comparator of [Comparators.NOT_EQUALS, Comparators.CONTAINS, Comparators.EQUALS]) {
            await userEvent.click(canvasElement.querySelector("[data-test=\"filter-comparator-select-filter-operator\"]")!)
            await userEvent.click(await screen.findByRole("menuitem", {name: COMPARATOR_LABELS[comparator]}))
            await waitFor(() => expect(args.onUpdate).toHaveBeenLastCalledWith(expect.objectContaining({comparator, value: "AWS::EC2::VPC"})))
        }
    },
}

export const Dark: Story = {
    ...SearchedByName,
    globals: {theme: "dark"},
}
