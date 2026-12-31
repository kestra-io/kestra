import {describe, test, expect, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {createRouter, createMemoryHistory} from "vue-router"
import KestraDesignSystem from "../../../index"
import KsEntityLink from "./KsEntityLink.vue"
import KsTooltip from "../../Feedback/KsTooltip.vue"

const router = createRouter({
    history: createMemoryHistory(),
    routes: [
        {path: "/", component: {template: "<div/>"}},
        {name: "namespaces/update", path: "/namespaces/edit/:id", component: {template: "<div/>"}},
        {name: "flows/update", path: "/flows/edit/:namespace/:id", component: {template: "<div/>"}},
    ],
})

// The DS test setup globally stubs RouterLink with a plain <a><slot/></a> (no
// href/navigation) so unrelated tests don't need a router. Opt out here since
// this component's contract (navigation, stopPropagation) depends on the real one.
const globalConfig = {plugins: [router, KestraDesignSystem], stubs: {RouterLink: false}}

describe("KsEntityLink", () => {
    test("renders an anchor whose accessible name is the value", () => {
        const wrapper = mount(KsEntityLink, {
            props: {
                entity: "namespace",
                value: "company.team",
                to: {name: "namespaces/update", params: {id: "company.team"}},
            },
            global: globalConfig,
        })
        const link = wrapper.find("a")
        expect(link.exists()).toBe(true)
        expect(link.text()).toBe("company.team")
    })

    test("offers the full value in a tooltip, since narrow cells clip it", () => {
        const wrapper = mount(KsEntityLink, {
            props: {
                entity: "flow",
                value: "seo-generate-draft-batch",
                to: {name: "flows/update", params: {namespace: "company.team", id: "seo-generate-draft-batch"}},
            },
            global: globalConfig,
        })
        expect(wrapper.findComponent(KsTooltip).props("content")).toBe("seo-generate-draft-batch")
    })

    test("renders the namespace icon for the namespace entity", () => {
        const wrapper = mount(KsEntityLink, {
            props: {entity: "namespace", value: "company.team", to: "/namespaces/edit/company.team"},
            global: globalConfig,
        })
        expect(wrapper.find(".folder-open-outline-icon").exists()).toBe(true)
        expect(wrapper.find(".file-tree-outline-icon").exists()).toBe(false)
    })

    test("renders the flow icon for the flow entity", () => {
        const wrapper = mount(KsEntityLink, {
            props: {entity: "flow", value: "order_pipeline", to: "/flows/edit/company.team/order_pipeline"},
            global: globalConfig,
        })
        expect(wrapper.find(".file-tree-outline-icon").exists()).toBe(true)
        expect(wrapper.find(".folder-open-outline-icon").exists()).toBe(false)
    })

    test("renders no icon when noIcon is set, keeping the value", () => {
        const wrapper = mount(KsEntityLink, {
            props: {
                entity: "namespace",
                value: "company.team",
                to: "/namespaces/edit/company.team",
                noIcon: true,
            },
            global: globalConfig,
        })
        expect(wrapper.find(".material-design-icon").exists()).toBe(false)
        expect(wrapper.find("a").text()).toBe("company.team")
    })

    test("the icon is decorative", () => {
        const wrapper = mount(KsEntityLink, {
            props: {entity: "namespace", value: "company.team", to: "/namespaces/edit/company.team"},
            global: globalConfig,
        })
        expect(wrapper.find(".material-design-icon").attributes("aria-hidden")).toBe("true")
    })

    test("names the link ks-entity-link when the caller gives no data-test", () => {
        const wrapper = mount(KsEntityLink, {
            props: {entity: "flow", value: "order_pipeline", to: "/flows/edit/company.team/order_pipeline"},
            global: globalConfig,
        })
        expect(wrapper.find("a").attributes("data-test")).toBe("ks-entity-link")
    })

    test("puts the caller's data-test on the link, since the tooltip root renders no element", () => {
        const wrapper = mount(KsEntityLink, {
            props: {entity: "flow", value: "order_pipeline", to: "/flows/edit/company.team/order_pipeline"},
            attrs: {"data-test": "mcp-tool-flows-entity-link"},
            global: globalConfig,
        })
        expect(wrapper.find("a").attributes("data-test")).toBe("mcp-tool-flows-entity-link")
        expect(wrapper.findAll("[data-test='ks-entity-link']")).toHaveLength(0)
    })

    test("stops click propagation while still triggering navigation", async () => {
        const pushSpy = vi.spyOn(router, "push")
        let rowClicked = false

        const wrapper = mount({
            components: {KsEntityLink},
            setup() {
                return {onRowClick: () => { rowClicked = true }}
            },
            template: "<div @click=\"onRowClick\"><ks-entity-link entity=\"namespace\" value=\"company.team\" :to=\"{name: 'namespaces/update', params: {id: 'company.team'}}\" /></div>",
        }, {global: globalConfig})

        await wrapper.find("a").trigger("click")

        expect(rowClicked).toBe(false)
        expect(pushSpy).toHaveBeenCalledWith({name: "namespaces/update", params: {id: "company.team"}})
    })
})
