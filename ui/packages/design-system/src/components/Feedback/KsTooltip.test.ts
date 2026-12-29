import {afterAll, afterEach, beforeAll, describe, expect, test, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {nextTick} from "vue"
import KestraDesignSystem from "../../index"
import KsTooltip from "./KsTooltip.vue"

const ElTooltipStub = {
    name: "ElTooltip",
    template: "<div><slot /></div>",
    props: ["effect", "content", "placement", "trigger", "enterable", "rawContent", "disabled", "autoClose", "popperClass", "popperOptions"],
}

const globalConfig = {plugins: [KestraDesignSystem]}
const globalConfigWithStub = {
    plugins: [KestraDesignSystem],
    stubs: {ElTooltip: ElTooltipStub},
}

beforeAll(() => {
    vi.stubGlobal(
        "MutationObserver",
        class {
            observe() {}
            disconnect() {}
        },
    )
})

afterAll(() => {
    vi.unstubAllGlobals()
})

describe("KsTooltip", () => {
    test("renders tooltip trigger element", () => {
        const wrapper = mount(KsTooltip, {
            props: {content: "Test tooltip"},
            slots: {default: "<button>Hover me</button>"},
            global: globalConfig,
        })
        expect(wrapper.element.childElementCount > 0 || wrapper.html().includes("button")).toBe(true)
    })

    test("disabled prop is accepted", () => {
        const wrapper = mount(KsTooltip, {
            props: {content: "Test", disabled: true},
            slots: {default: "<button>Hover me</button>"},
            global: globalConfig,
        })
        expect(wrapper).toBeTruthy()
    })
})

describe("KsTooltip — default effect", () => {
    afterEach(() => {
        document.documentElement.classList.remove("dark")
    })

    test("defaults to light effect on light theme", () => {
        const wrapper = mount(KsTooltip, {global: globalConfigWithStub})

        expect(wrapper.findComponent(ElTooltipStub).props("effect")).toBe("light")
    })

    test("defaults to light effect on dark theme", async () => {
        document.documentElement.classList.add("dark")
        const wrapper = mount(KsTooltip, {global: globalConfigWithStub})
        await nextTick()

        expect(wrapper.findComponent(ElTooltipStub).props("effect")).toBe("light")
    })

    test("explicit effect prop overrides default", async () => {
        const wrapper = mount(KsTooltip, {
            props: {effect: "dark"},
            global: globalConfigWithStub,
        })
        await nextTick()

        expect(wrapper.findComponent(ElTooltipStub).props("effect")).toBe("dark")
    })

    test("passes ks-tooltip and the caller's popperClass to ElTooltip", () => {
        const wrapper = mount(KsTooltip, {
            props: {popperClass: "my-tooltip"},
            global: globalConfigWithStub,
        })

        expect(wrapper.findComponent(ElTooltipStub).props("popperClass")).toStrictEqual(["ks-tooltip", "my-tooltip"])
    })
})

describe("KsTooltip — viewport gap", () => {
    const modifiersOf = (wrapper: ReturnType<typeof mount>) =>
        (wrapper.findComponent(ElTooltipStub).props("popperOptions") as {modifiers: Array<{name: string; options?: unknown}>}).modifiers

    test("keeps the popper 8px inside the viewport", () => {
        const wrapper = mount(KsTooltip, {global: globalConfigWithStub})

        expect(modifiersOf(wrapper)).toStrictEqual([{name: "preventOverflow", options: {padding: 8}}])
    })

    test("appends the caller's modifiers after the default so they take precedence", () => {
        const flip = {name: "flip", options: {padding: 4}}
        const preventOverflow = {name: "preventOverflow", options: {padding: 0}}
        const wrapper = mount(KsTooltip, {
            props: {popperOptions: {strategy: "fixed", modifiers: [flip, preventOverflow]}},
            global: globalConfigWithStub,
        })

        const popperOptions = wrapper.findComponent(ElTooltipStub).props("popperOptions") as {strategy: string}
        expect(popperOptions.strategy).toBe("fixed")
        expect(modifiersOf(wrapper)).toStrictEqual([{name: "preventOverflow", options: {padding: 8}}, flip, preventOverflow])
    })
})
