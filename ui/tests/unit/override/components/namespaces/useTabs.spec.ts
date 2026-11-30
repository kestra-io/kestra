import {describe, it, expect, vi} from "vitest"
import {defineComponent, h, nextTick, reactive} from "vue"
import {mount} from "@vue/test-utils"
import {createPinia} from "pinia"

const route = reactive({params: {id: "company.team.sub"}})

vi.mock("vue-router", () => ({
    useRoute: () => route,
}))

vi.mock("vue-i18n", () => ({useI18n: () => ({t: (key: string) => key})}))

import {useTabs} from "../../../../../src/override/components/namespaces/useTabs"

describe("namespace useTabs", () => {
    it("should forward the current namespace to the KV tab when the route moves to another namespace", async () => {
        let captured: ReturnType<typeof useTabs>
        mount(defineComponent({
            setup() {
                captured = useTabs()
                return () => h("div")
            },
        }), {global: {plugins: [createPinia()]}})

        route.params.id = "company.team"
        await nextTick()

        expect(captured!.tabs.value.find((tab) => tab.name === "kv")?.props?.namespace).toBe("company.team")
    })
})
