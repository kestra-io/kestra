import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {createPinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem from "@kestra-io/design-system"
import type {listSecrets as SdkListSecrets} from "@kestra-io/kestra-sdk/secrets"
import en from "../../translations/en.json"
import {useNamespacesStore} from "override/stores/namespaces"

const {secret: secretMessages, save} = en.en

const listSecrets = vi.fn<typeof SdkListSecrets>()

vi.mock("@kestra-io/kestra-sdk/secrets", () => ({
    listSecrets: (...args: Parameters<typeof SdkListSecrets>) => listSecrets(...args),
}))

import SecretsTable from "./SecretsTable.vue"

describe("SecretsTable create", () => {
    beforeEach(() => {
        window.sessionStorage.clear()
        window.localStorage.clear()
        listSecrets.mockReset()
        listSecrets.mockResolvedValue({readOnly: false, results: [{key: "OTHER"}], total: 30})
    })

    it("refuses a key that already exists instead of overwriting it", async () => {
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
        const createSecrets = vi.spyOn(useNamespacesStore(), "createSecrets").mockResolvedValue(undefined)
        listSecrets.mockResolvedValue({readOnly: false, results: [{key: "DB_PASSWORD"}], total: 1})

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
        })
        await vi.waitFor(() => expect(wrapper.text()).toContain(secretMessages.duplicate))
        wrapper.unmount()
    })
})
