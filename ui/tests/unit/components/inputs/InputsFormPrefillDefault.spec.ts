import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises, mount} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {createI18n} from "vue-i18n"
import KestraDesignSystem from "@kestra-io/design-system"
import InputsForm from "../../../../src/components/inputs/InputsForm.vue"
import type {Flow} from "../../../../src/stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({get: vi.fn(), post: vi.fn()}),
}))

vi.mock("override/utils/route", () => ({
    apiUrl: () => "/api/v1",
    apiUrlWithoutTenants: () => "/api/v1",
    baseUrl: "/",
}))

const input = {id: "someKey", type: "STRING" as const, defaults: "test", required: false}

vi.mock("../../../../src/stores/executions", async (importOriginal) => {
    const original = await importOriginal<Record<string, unknown>>()
    return {
        ...original,
        useExecutionsStore: () => ({
            validateExecution: vi.fn().mockResolvedValue({data: {checks: [], inputs: [{
                enabled: true,
                input,
                errors: [],
                value: "test",
                isDefault: true,
            }]}}),
        }),
    }
})

function mountForm(selectedTrigger?: {inputs: Record<string, unknown>}) {
    return mount(InputsForm, {
        shallow: true,
        global: {plugins: [createI18n({legacy: false, locale: "en", missingWarn: false, fallbackWarn: false}), KestraDesignSystem]},
        props: {flow: {namespace: "company.team", id: "replay"} as Flow, initialInputs: [input], selectedTrigger},
    })
}

describe("InputsForm prefill of a value equal to the default", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => {document.body.innerHTML = ""})

    test("emits the prefilled value as a non-default input", async () => {
        const wrapper = mountForm()
        await flushPromises()

        wrapper.vm.prefillInputValue(input, "test")
        await flushPromises()

        expect(wrapper.emitted("update:modelValueNoDefault")?.at(-1)?.[0]).toEqual({someKey: "test"})
    })

    test("leaves the parent's no-default state untouched when prefilling trigger inputs on mount", async () => {
        const wrapper = mountForm({inputs: {someKey: "test"}})
        await flushPromises()

        expect(wrapper.emitted("update:modelValueNoDefault")).toBeUndefined()
    })
})
