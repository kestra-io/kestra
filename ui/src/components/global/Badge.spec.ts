import {describe, expect, test} from "vitest"
import {KsTag, KsTooltip} from "@kestra-io/design-system"
import {i18nMount} from "../../../tests/unit/i18nMount"
import Badge from "./Badge.vue"

const mountBadge = (props: {label: string; tooltip?: string; tooltipPlacement?: "right"; tooltipShowAfter?: number}) =>
    i18nMount(Badge, {
        props,
        global: {
            stubs: {
                KsTooltip: {
                    props: ["placement", "showAfter"],
                    template: "<div><slot /><div class=\"tooltip-content\"><slot name=\"content\" /></div></div>",
                },
            },
        },
    })

describe("Badge", () => {
    test("renders the label on the tag", () => {
        const wrapper = mountBadge({label: "Production"})

        expect(wrapper.text()).toContain("Production")
    })

    test("uses the tooltip as the tooltip content when it is given", () => {
        const wrapper = mountBadge({label: "Production", tooltip: "Live environment"})

        expect(wrapper.find(".tooltip-content").text()).toBe("Live environment")
    })

    test("falls back to the label as the tooltip content when no tooltip is given", () => {
        const wrapper = mountBadge({label: "Production"})

        expect(wrapper.find(".tooltip-content").text()).toBe("Production")
    })

    test("forwards tooltip options to the tooltip", () => {
        const wrapper = mountBadge({label: "Production", tooltipPlacement: "right", tooltipShowAfter: 300})
        const tooltip = wrapper.findComponent(KsTooltip)

        expect(tooltip.props("placement")).toBe("right")
        expect(tooltip.props("showAfter")).toBe(300)
    })

    test("renders the tag as a small round primary tag", () => {
        const wrapper = mountBadge({label: "Production"})
        const tag = wrapper.findComponent(KsTag)

        expect(tag.props("type")).toBe("primary")
        expect(tag.props("size")).toBe("small")
        expect(tag.props("round")).toBe(true)
    })
})
