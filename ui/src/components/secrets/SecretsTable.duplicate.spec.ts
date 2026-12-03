import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import {createPinia} from "pinia"
import {createMemoryHistory, createRouter} from "vue-router"
import KestraDesignSystem from "@kestra-io/design-system"
import type {listSecrets as SdkListSecrets} from "@kestra-io/kestra-sdk/secrets"
import {useNamespacesStore} from "override/stores/namespaces"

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

    it("refuses a key that already exists past the first page of matches instead of overwriting it", async () => {
        const router = createRouter({
            history: createMemoryHistory(),
            routes: [{name: "namespaces/update", path: "/:tenant?/namespaces/edit/:id/:tab?", component: {template: "<div/>"}}],
        })
        await router.push({name: "namespaces/update", params: {tenant: "main", id: "company.team", tab: "secrets"}})
        await router.isReady()
        const i18n = createI18n({legacy: false, locale: "en", messages: {en: {}}, missingWarn: false, fallbackWarn: false})
        const wrapper = mount(SecretsTable, {
            props: {namespace: "company.team", addSecretModalVisible: true},
            global: {
                plugins: [i18n, createPinia(), router, KestraDesignSystem],
                stubs: {
                    KsFilter: {name: "KsFilter", props: ["prefix"], template: "<div />"},
                    KsDialog: {template: "<div><slot /><slot name='footer' /></div>"},
                },
            },
        })
        await flushPromises()
        const createSecrets = vi.spyOn(useNamespacesStore(), "createSecrets").mockResolvedValue(undefined)
        listSecrets
            .mockResolvedValueOnce({readOnly: false, results: [{key: "OLD_DB_PASSWORD"}], total: 1001})
            .mockResolvedValueOnce({readOnly: false, results: [{key: "DB_PASSWORD"}], total: 1001})

        await wrapper.get("input[placeholder='secret.keyPlaceholder']").setValue("DB_PASSWORD")
        await wrapper.get("textarea[placeholder='secret.valuePlaceholder']").setValue("NEW")
        await wrapper.findAll("button").find(b => b.text() === "save")!.trigger("click")
        await flushPromises()

        expect(createSecrets).not.toHaveBeenCalled()
        expect(listSecrets.mock.lastCall?.[0]).toEqual({
            filters: [
                {field: "namespace", operation: "EQUALS", value: "company.team"},
                {field: "q", operation: "EQUALS", value: "DB_PASSWORD"},
            ],
            page: 2,
            size: 1000,
        })
        await vi.waitFor(() => expect(wrapper.text()).toContain("secret.duplicate"))
        wrapper.unmount()
    })
})
