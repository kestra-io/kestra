import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {createPinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem from "@kestra-io/design-system"
import type {listAllKeys as SdkListAllKeys} from "@kestra-io/kestra-sdk/kv"
import en from "../../translations/en.json"
import {useNamespacesStore} from "override/stores/namespaces"

const listAllKeys = vi.fn<typeof SdkListAllKeys>()
let detailBody = ""

vi.mock("../../utils/toast", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/toast")>(),
    useToast: () => ({saved: vi.fn(), success: vi.fn(), error: vi.fn(), confirm: vi.fn()}),
}))

vi.mock("@kestra-io/kestra-sdk/kv", () => ({
    listAllKeys: (...args: Parameters<typeof SdkListAllKeys>) => listAllKeys(...args),
    keyValue: async (_parameters: unknown, options?: {parseAs?: string}) => options?.parseAs === "text" ? detailBody : JSON.parse(detailBody),
}))

import KVTable from "./KVTable.vue"

async function editDescription() {
    const router = createRouter({
        history: createMemoryHistory(),
        routes: [{name: "kv/list", path: "/:tenant?/kv", component: {template: "<div/>"}}],
    })
    await router.push({name: "kv/list", params: {tenant: "main"}})
    await router.isReady()
    const wrapper = i18nMount(KVTable, {
        locales: en,
        props: {namespace: "company.team"},
        global: {
            plugins: [createPinia(), router, KestraDesignSystem],
            stubs: {
                KsFilter: {name: "KsFilter", props: ["prefix"], template: "<div />"},
                KsDrawer: {template: "<div><slot /><slot name='footer' /></div>"},
                KsEditor: {template: "<div />"},
            },
        },
    })
    await flushPromises()
    const createKv = vi.spyOn(useNamespacesStore(), "createKv").mockResolvedValue(undefined)

    await wrapper.get("[data-test='kv-edit']").trigger("click")
    await flushPromises()
    await wrapper.get("[data-test='kv-description'] input").setValue("only the description")
    await wrapper.get("[data-test='kv-save']").trigger("click")
    await flushPromises()
    wrapper.unmount()

    return createKv
}

describe("KVTable edit", () => {
    beforeEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
        listAllKeys.mockReset()
        listAllKeys.mockResolvedValue({results: [{namespace: "company.team", key: "big", description: "", updateDate: "2026-10-01T08:00:00Z"}], total: 1})
    })

    afterEach(() => {
        vi.useRealTimers()
    })

    it.each([
        {type: "JSON", stored: "{\"id\":12345678901234567890,\"name\":\"a,b}\"}"},
        {type: "NUMBER", stored: "12345678901234567890"},
    ])("should save a $type value with every digit when only the description changes", async ({type, stored}) => {
        detailBody = `{"type":"${type}","value":${stored},"revision":1}`

        const createKv = await editDescription()

        expect(createKv).toHaveBeenCalledWith(expect.objectContaining({value: stored, description: "only the description"}))
    })

    it.each([
        {expirationDate: "2026-11-30T21:59:57Z", ttl: "P60DT13H59M57S"},
        {expirationDate: "2026-11-30T08:00:00Z", ttl: "P60D"},
    ])("should keep an expiration more than a month away as $ttl when only the description changes", async ({expirationDate, ttl}) => {
        vi.useFakeTimers({toFake: ["Date"]})
        vi.setSystemTime(new Date("2026-10-01T08:00:00Z"))
        detailBody = "{\"type\":\"STRING\",\"value\":\"v\",\"revision\":1}"
        listAllKeys.mockResolvedValue({results: [{namespace: "company.team", key: "big", description: "", updateDate: "2026-10-01T08:00:00Z", expirationDate}], total: 1})

        const createKv = await editDescription()

        expect(createKv).toHaveBeenCalledWith(expect.objectContaining({ttl, description: "only the description"}))
    })
})
