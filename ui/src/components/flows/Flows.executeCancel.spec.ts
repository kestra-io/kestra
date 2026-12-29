import {afterEach, describe, expect, it, vi} from "vitest"
import {createPinia} from "pinia"
import {nextTick} from "vue"
import {i18nShallowMount} from "../../../tests/unit/i18nMount"

vi.mock("vue-router", async (importOriginal) => ({
    ...(await importOriginal<typeof import("vue-router")>()),
    useRoute: () => ({name: "flows/list", params: {tenant: "main"}, query: {}, meta: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn(), resolve: vi.fn(() => ({href: ""}))}),
}))

import Flows from "./Flows.vue"
import FlowRunActions from "./FlowRunActions.vue"

describe("Flows execute dialog", () => {
    const originalTitle = document.title
    afterEach(() => {
        document.title = originalTitle
    })

    it("closes on Cancel", async () => {
        const wrapper = i18nShallowMount(Flows, {
            global: {
                plugins: [createPinia()],
                stubs: {KsDialog: {name: "KsDialog", props: ["modelValue"], template: "<div><slot name=\"footer\" /></div>"}},
            },
        })
        const dialog = wrapper.findComponent({name: "KsDialog"})
        dialog.vm.$emit("update:modelValue", true)
        await nextTick()

        wrapper.findComponent(FlowRunActions).props("onCancel")!()
        await nextTick()

        expect(dialog.props("modelValue")).toBe(false)
    })
})
