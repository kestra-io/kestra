import {describe, it, expect, vi} from "vitest"
import {computed, reactive} from "vue"
import {createPinia} from "pinia"
import {flushPromises, mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import KestraDesignSystem from "@kestra-io/design-system"

const {update} = vi.hoisted(() => ({update: vi.fn()}))

const store = reactive<{server: Record<string, unknown> | null, loadFailed: boolean, update: typeof update}>({
    server: null,
    loadFailed: false,
    update,
})

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {tenant: "main", id: "default"}, query: {}}),
    useRouter: () => ({push: vi.fn()}),
}))
vi.mock("../../../../stores/mcp", () => ({useMcpStore: () => store}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {edition: "EE"}})}))
vi.mock("override/stores/auth", () => ({useAuthStore: () => ({auths: {oauths: []}, user: undefined, loadAuths: vi.fn()})}))
vi.mock("../useHelpers", () => ({useHelpers: () => ({listRoute: computed(() => ({name: "admin/mcp-servers/list"}))})}))
vi.mock("../../../../utils/toast", () => ({useToast: () => ({saved: vi.fn()})}))

import McpEdit from "./McpEdit.vue"

const mountEdit = () => mount(McpEdit, {
    global: {
        plugins: [
            createI18n({legacy: false, locale: "en", messages: {en: {}}, missingWarn: false, fallbackWarn: false}),
            createPinia(),
            KestraDesignSystem,
        ],
    },
})

describe("McpEdit while the server is not loaded", () => {
    it("shows no editable form until the requested server has loaded", async () => {
        const wrapper = mountEdit()
        await flushPromises()
        expect(wrapper.find(".id-input").exists()).toBe(false)

        store.server = {id: "another", serverType: "PRIVATE", authType: "BASIC", disabled: false}
        await flushPromises()
        expect(wrapper.find(".id-input").exists()).toBe(false)

        store.server = {id: "default", serverType: "PRIVATE", authType: "BASIC", disabled: false}
        await flushPromises()
        expect((wrapper.find(".id-input input").element as HTMLInputElement).value).toBe("default")
    })

    it("tells the user when the server failed to load instead of showing an empty form", async () => {
        store.server = null
        store.loadFailed = true
        const wrapper = mountEdit()
        await flushPromises()

        expect(wrapper.find(".id-input").exists()).toBe(false)
        expect(wrapper.text()).toContain("mcp.server_load_failed")
    })
})
