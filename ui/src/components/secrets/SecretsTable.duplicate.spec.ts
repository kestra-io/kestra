import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {createPinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem from "@kestra-io/design-system"
import type {listSecrets as SdkListSecrets} from "@kestra-io/kestra-sdk/secrets"
import en from "../../translations/en.json"
import {useNamespacesStore} from "override/stores/namespaces"

const {secret: secretMessages, save, update} = en.en

const listSecrets = vi.fn<typeof SdkListSecrets>()

vi.mock("@kestra-io/kestra-sdk/secrets", () => ({
    listSecrets: (...args: Parameters<typeof SdkListSecrets>) => listSecrets(...args),
}))

import SecretsTable from "./SecretsTable.vue"

const mountTable = async () => {
    const router = createRouter({
        history: createMemoryHistory(),
        routes: [{name: "namespaces/update", path: "/:tenant?/namespaces/edit/:id/:tab?", component: {template: "<div/>"}}],
    })
    await router.push({name: "namespaces/update", params: {tenant: "main", id: "company.team", tab: "secrets"}})
    await router.isReady()
    const wrapper = i18nMount(SecretsTable, {
        locales: en,
        props: {namespace: "company.team", addSecretModalVisible: true},
        global: {
            plugins: [createPinia(), router, KestraDesignSystem],
            stubs: {
                KsFilter: {name: "KsFilter", props: ["prefix"], template: "<div />"},
                KsDialog: {template: "<div><slot /><slot name='footer' /></div>"},
            },
        },
    })
    await flushPromises()
    return wrapper
}

describe("SecretsTable duplicate key", () => {
    beforeEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
        listSecrets.mockReset()
    })

    it("refuses a key that already exists past the first page of matches instead of overwriting it", async () => {
        listSecrets.mockResolvedValue({readOnly: false, results: [{key: "OTHER"}], total: 30})
        const wrapper = await mountTable()
        const createSecrets = vi.spyOn(useNamespacesStore(), "createSecrets").mockResolvedValue(undefined)
        listSecrets
            .mockResolvedValueOnce({readOnly: false, results: [{key: "OLD_DB_PASSWORD"}], total: 1001})
            .mockResolvedValueOnce({readOnly: false, results: [{key: "DB_PASSWORD"}], total: 1001})

        await wrapper.get(`input[placeholder='${secretMessages.keyPlaceholder}']`).setValue("DB_PASSWORD")
        await wrapper.get(`textarea[placeholder='${secretMessages.valuePlaceholder}']`).setValue("NEW")
        await wrapper.findAll("button").find(b => b.text() === save)!.trigger("click")
        await flushPromises()

        expect(createSecrets).not.toHaveBeenCalled()
        expect(listSecrets).toHaveBeenLastCalledWith({
            filters: [
                {field: "namespace", operation: "EQUALS", value: "company.team"},
                {field: "q", operation: "EQUALS", value: "DB_PASSWORD"},
            ],
            page: 2,
            size: 1000,
        })
        await vi.waitFor(() => expect(wrapper.text()).toContain(secretMessages.duplicate))
        wrapper.unmount()
    })

    it("saves an edit of an existing secret without flagging its own key as a duplicate", async () => {
        const listed = {key: "DB_PASSWORD", namespace: "company.team"}
        listSecrets.mockResolvedValue({readOnly: false, results: [listed], total: 1})
        const wrapper = await mountTable()
        const patchSecret = vi.spyOn(useNamespacesStore(), "patchSecret").mockReturnValue(new Promise(() => {}))

        await wrapper.findAllComponents({name: "KsIconButton"}).find(b => b.props("tooltip") === update)!.get("button").trigger("click")
        await wrapper.findAll("button").find(b => b.text() === save)!.trigger("click")
        await flushPromises()

        expect(patchSecret).toHaveBeenCalledWith({namespace: "company.team", secret: {key: "DB_PASSWORD", description: undefined, tags: []}})
        wrapper.unmount()
    })
})
