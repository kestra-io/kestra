
import { afterEach, describe, expect, it, vi } from "vitest"
import { mount, flushPromises } from "@vue/test-utils"
import { defineComponent, computed, nextTick } from "vue"
import { useMediaQuery, useResizeObserver } from "@vueuse/core"
import MarkdownTooltip from "./MarkdownTooltip.vue"

vi.mock("@vueuse/core", async (importOriginal) => {
    const actual = await importOriginal<typeof import("@vueuse/core")>()

    return {
        ...actual,
        useMediaQuery: vi.fn(() => computed(() => true)),
        useResizeObserver: vi.fn(),
    }
})

vi.mock("@kestra-io/design-system", () => ({
    KsMarkdown: defineComponent({
        name: "KsMarkdown",
        props: { content: String },
        template: '<div data-test="markdown">{{ content }}</div>',
    }),

    KsPopover: defineComponent({
        name: "KsPopover",
        props: {
            visible: Boolean,
            trigger: String,
            placement: String,
            width: Number,
        },
        template: '<div><slot name="reference" /><slot /></div>',
    }),

    KsIconButton: defineComponent({
        name: "KsIconButton",
        template: '<button type="button"><slot /></button>',
    }),

    KsButton: defineComponent({
        name: "KsButton",
        template: '<button type="button"><slot /></button>',
    }),
}))

const KsDrawer = defineComponent({
    name: "KsDrawer",
    props: { modelValue: Boolean, title: String },
    template: '<div data-test="drawer"><slot /></div>',
})

const mountTooltip = (
    props: Record<string, string | boolean> = {},
) =>
    mount(MarkdownTooltip, {
        props: { id: "flow", ...props },
        global: {
            components: { KsDrawer },
            mocks: {
                $t: (key: string) => key,
            },
        },
    })

const setOverflowDimensions = (
    wrapper: ReturnType<typeof mountTooltip>,
    scrollHeight: number,
    clientHeight: number,
): void => {
    const element = wrapper.get(".description-preview").element

    Object.defineProperty(element, "scrollHeight", {
        configurable: true,
        value: scrollHeight,
    })

    Object.defineProperty(element, "clientHeight", {
        configurable: true,
        value: clientHeight,
    })
}

const simulateOverflow = async (
    wrapper: ReturnType<typeof mountTooltip>,
    scrollHeight: number,
    clientHeight: number,
) => {
    setOverflowDimensions(wrapper, scrollHeight, clientHeight)

    const calls = vi.mocked(useResizeObserver).mock.calls
    const callback = calls[calls.length - 1][1]

    callback([], {} as ResizeObserver)
    await nextTick()
}

afterEach(() => {
    vi.clearAllMocks()
})

describe("MarkdownTooltip", () => {
    it("renders nothing when the description is empty", () => {
        const wrapper = mountTooltip({ description: "" })

        expect(wrapper.find("#tooltip-desc-flow").exists()).toBe(false)
    })

    it("renders nothing when the description is left out", () => {
        const wrapper = mountTooltip()

        expect(wrapper.find("#tooltip-desc-flow").exists()).toBe(false)
    })

    it("renders an accessible help button when a description is given", () => {
        const wrapper = mountTooltip({
            title: "Flow help",
            description: "Some **help**",
        })

        const button = wrapper.get("#tooltip-desc-flow")

        expect(button.element.tagName).toBe("BUTTON")
        expect(button.attributes("aria-label")).toBe("Flow help")
        expect(button.find(".material-design-icon").exists()).toBe(true)
    })

    it("builds the icon id from the id prop", () => {
        const wrapper = mountTooltip({
            id: "namespace",
            description: "Some help",
        })

        expect(wrapper.find("#tooltip-desc-namespace").exists()).toBe(true)
    })

    it("keeps the drawer closed until the icon is clicked", async () => {
        const wrapper = mountTooltip({
            description: "Some help",
        })

        expect(wrapper.findComponent({ name: "KsDrawer" }).exists()).toBe(false)

        await wrapper.get("#tooltip-desc-flow").trigger("click")

        expect(wrapper.findComponent({ name: "KsDrawer" }).exists()).toBe(true)
    })

    it("passes the description and title to the opened drawer", async () => {
        const wrapper = mountTooltip({
            title: "Flow help",
            description: "Some **help**",
        })

        await wrapper.get("#tooltip-desc-flow").trigger("click")

        const drawer = wrapper.getComponent({ name: "KsDrawer" })

        expect(drawer.props("title")).toBe("Flow help")
        expect(
            drawer.findComponent({ name: "KsMarkdown" }).props("content"),
        ).toBe("Some **help**")
    })

    it("renders a popover when hover preview is enabled", () => {
        const wrapper = mountTooltip({
            description: "Some help",
            hoverPreview: true,
        })

        expect(wrapper.findComponent({ name: "KsPopover" }).exists()).toBe(true)
        expect(wrapper.findComponent({ name: "KsDrawer" }).exists()).toBe(false)
    })

    it("uses hover trigger on desktop", () => {
        const wrapper = mountTooltip({
            description: "Some help",
            hoverPreview: true,
        })

        const popover = wrapper.getComponent({ name: "KsPopover" })

        expect(popover.props("trigger")).toBe("hover")
        expect(popover.props("placement")).toBe("right")
    })

    it("uses click trigger on touch devices", () => {
        vi.mocked(useMediaQuery).mockReturnValueOnce(computed(() => false))

        const wrapper = mountTooltip({
            description: "Some help",
            hoverPreview: true,
        })

        const popover = wrapper.getComponent({ name: "KsPopover" })

        expect(popover.props("trigger")).toBe("click")
        expect(popover.props("placement")).toBe("bottom")
    })

    it("does not show read more when the description fits", async () => {
        const wrapper = mountTooltip({
            description: "Short description",
            hoverPreview: true,
        })

        await wrapper.get("#tooltip-desc-flow").trigger("keydown", {
            key: "Enter",
        })

        await simulateOverflow(wrapper, 80, 160)

        expect(wrapper.find('[data-test="read-more"]').exists()).toBe(false)
    })

    it("updates read more when the preview size changes", async () => {
        const wrapper = mountTooltip({
            description: "A long markdown description",
            hoverPreview: true,
        })

        await wrapper.get("#tooltip-desc-flow").trigger("keydown", {
            key: "Enter",
        })

        await simulateOverflow(wrapper, 300, 160)

        expect(wrapper.find('[data-test="read-more"]').exists()).toBe(true)

        await simulateOverflow(wrapper, 100, 160)

        expect(wrapper.find('[data-test="read-more"]').exists()).toBe(false)
    })


    it("recalculates overflow when description changes without resize", async () => {
        let scrollHeight = 300

        const scrollSpy = vi.spyOn(
            Element.prototype,
            "scrollHeight",
            "get",
        ).mockImplementation(() => scrollHeight)

        const clientSpy = vi.spyOn(
            Element.prototype,
            "clientHeight",
            "get",
        ).mockReturnValue(160)

        const wrapper = mountTooltip({
            description: "Initial long description",
            hoverPreview: true,
        })

        try {
            // Open preview with overflowing content.
            await wrapper.get("#tooltip-desc-flow").trigger("keydown", {
                key: "Enter",
            })

            await flushPromises()
            await nextTick()

            expect(wrapper.find('[data-test="read-more"]').exists()).toBe(true)

            // Long -> Short, without triggering ResizeObserver.
            scrollHeight = 80

            await wrapper.setProps({
                description: "Short description",
            })

            await flushPromises()
            await nextTick()

            expect(wrapper.find('[data-test="read-more"]').exists()).toBe(false)

            // Short -> Long, without triggering ResizeObserver.
            scrollHeight = 300

            await wrapper.setProps({
                description: "Updated long description",
            })

            await flushPromises()
            await nextTick()

            expect(wrapper.find('[data-test="read-more"]').exists()).toBe(true)
        } finally {
            wrapper.unmount()
            scrollSpy.mockRestore()
            clientSpy.mockRestore()
        }
    })


    it("opens the full description drawer when read more is clicked", async () => {
        const description = "A long markdown description"

        const wrapper = mountTooltip({
            title: "Flow description",
            description,
            hoverPreview: true,
        })

        await wrapper.get("#tooltip-desc-flow").trigger("keydown", {
            key: "Enter",
        })

        const popover = wrapper.getComponent({ name: "KsPopover" })

        expect(popover.props("visible")).toBe(true)

        await simulateOverflow(wrapper, 300, 160)

        await wrapper.get('[data-test="read-more"]').trigger("click")

        const drawer = wrapper.getComponent({ name: "KsDrawer" })

        expect(drawer.props("title")).toBe("Flow description")
        expect(
            drawer.findComponent({ name: "KsMarkdown" }).props("content"),
        ).toBe(description)

        expect(popover.props("visible")).toBe(false)
    })

    it("supports keyboard activation and dismissal", async () => {
        const wrapper = mountTooltip({
            description: "Some help",
            hoverPreview: true,
        })

        const button = wrapper.get("#tooltip-desc-flow")
        const popover = wrapper.getComponent({ name: "KsPopover" })

        expect(popover.props("visible")).toBe(false)

        await button.trigger("keydown", { key: "Enter" })

        expect(popover.props("visible")).toBe(true)
        expect(button.attributes("aria-expanded")).toBe("true")

        await button.trigger("keydown", { key: "Escape" })

        expect(popover.props("visible")).toBe(false)
        expect(button.attributes("aria-expanded")).toBe("false")

        await button.trigger("keydown", { key: " " })

        expect(popover.props("visible")).toBe(true)

        await button.trigger("keydown", { key: " " })

        expect(popover.props("visible")).toBe(false)
    })
})
