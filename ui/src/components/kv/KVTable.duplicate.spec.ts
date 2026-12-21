import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {createPinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem from "@kestra-io/design-system"
import type {keyValue as SdkKeyValue, listAllKeys as SdkListAllKeys} from "@kestra-io/kestra-sdk/kv"
import {useNamespacesStore} from "override/stores/namespaces"

const listAllKeys = vi.fn<typeof SdkListAllKeys>()
const keyValue = vi.fn<typeof SdkKeyValue>()

vi.mock("@kestra-io/kestra-sdk/kv", () => ({
    listAllKeys: (...args: Parameters<typeof SdkListAllKeys>) => listAllKeys(...args),
    keyValue: (...args: Parameters<typeof SdkKeyValue>) => keyValue(...args),
}))

import KVTable from "./KVTable.vue"

async function mountTable() {
    const router = createRouter({
        history: createMemoryHistory(),
        routes: [{name: "kv/list", path: "/:tenant?/kv", component: {template: "<div/>"}}],
    })
    await router.push({name: "kv/list", params: {tenant: "main"}})
    await router.isReady()
    const i18n = createI18n({legacy: false, locale: "en", messages: {en: {}}, missingWarn: false, fallbackWarn: false})
    const wrapper = mount(KVTable, {
        props: {namespace: "company.team"},
        global: {
            plugins: [i18n, createPinia(), router, KestraDesignSystem],
            stubs: {
                KsFilter: true,
                KsDrawer: {props: ["title"], template: "<div><h2 data-test='kv-drawer-title'>{{ title }}</h2><slot /><slot name='footer' /></div>"},
            },
        },
    })
    await flushPromises()
    return wrapper
}

describe("KVTable create", () => {
    beforeEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
        listAllKeys.mockReset()
        keyValue.mockReset()
        listAllKeys.mockResolvedValue({results: [{namespace: "company.team", key: "key01"}], total: 30})
    })

    afterEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
    })

    it("refuses a key that exists on another page instead of overwriting it", async () => {
        keyValue.mockResolvedValue({type: "STRING"})
        const wrapper = await mountTable()
        const store = useNamespacesStore()
        const createKv = vi.spyOn(store, "createKv").mockResolvedValue(undefined as never)
        store.addKvModalVisible = true
        await flushPromises()

        await wrapper.get("[data-test='kv-key'] input").setValue("key30")
        await wrapper.get("[data-test='kv-value'] textarea, [data-test='kv-value'] input").setValue("NEW")
        await wrapper.get("[data-test='kv-save']").trigger("click")
        await flushPromises()

        expect(keyValue).toHaveBeenCalledWith({namespace: "company.team", key: "key30"}, expect.anything())
        expect(createKv).not.toHaveBeenCalled()
        await vi.waitFor(() => expect(wrapper.get("[data-test='kv-key']").text()).toContain("kv.duplicate"))
    })

    it("looks a new key up on the server once the field is left, not on every keystroke", async () => {
        keyValue.mockResolvedValue({type: "STRING"})
        const wrapper = await mountTable()
        useNamespacesStore().addKvModalVisible = true
        await flushPromises()

        const input = wrapper.get("[data-test='kv-key'] input")
        for (const typed of ["k", "ke", "key", "key3", "key30"]) {
            await input.setValue(typed)
        }
        await flushPromises()
        expect(keyValue).not.toHaveBeenCalled()

        await input.trigger("blur")
        await flushPromises()
        expect(keyValue).toHaveBeenCalledExactlyOnceWith({namespace: "company.team", key: "key30"}, expect.anything())
        await vi.waitFor(() => expect(wrapper.get("[data-test='kv-key']").text()).toContain("kv.duplicate"))
    })

    it("keeps the Create title while creating, also after a refused key, and names the key when editing", async () => {
        keyValue.mockResolvedValue({type: "STRING"})
        const wrapper = await mountTable()
        const store = useNamespacesStore()
        vi.spyOn(store, "createKv").mockResolvedValue(undefined as never)
        const title = () => wrapper.get("[data-test='kv-drawer-title']").text()

        store.addKvModalVisible = true
        await flushPromises()
        await wrapper.get("[data-test='kv-key'] input").setValue("key30")
        await wrapper.get("[data-test='kv-save']").trigger("click")
        await flushPromises()
        expect(title()).toBe("kv.add")

        store.addKvModalVisible = false
        await flushPromises()
        await wrapper.get("[data-test='kv-edit']").trigger("click")
        await flushPromises()
        expect(title()).toBe("kv.update")
    })
})
