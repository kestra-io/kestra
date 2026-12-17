import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem from "@kestra-io/design-system"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type ValidationResponse, type InputMetaData} from "../../stores/executions"
import type {Flow} from "../../stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

describe("InputsForm JSON default", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        vi.useFakeTimers()
    })

    afterEach(() => {
        vi.useRealTimers()
        document.body.innerHTML = ""
    })

    test("submits a JSON input edited away from its default", async () => {
        const defaults = "{\"env\": \"dev\"}"
        useExecutionsStore().validateExecution = vi.fn(({formData}: {formData?: FormData}): Promise<ValidationResponse> => {
            const submitted = formData?.get("payload")
            return Promise.resolve({
                checks: [],
                inputs: [{
                    enabled: true,
                    isDefault: submitted == null,
                    value: JSON.parse(typeof submitted === "string" ? submitted : defaults),
                    input: {id: "payload", type: "JSON", required: false, defaults},
                }],
            })
        })

        const wrapper = i18nMount(InputsForm, {
            global: {
                plugins: [KestraDesignSystem],
                renderStubDefaultSlot: true,
                stubs: {KsEditor: {name: "KsEditor", template: "<div />"}},
            },
            shallow: true,
            props: {
                flow: {namespace: "company.team", id: "json_default"} as Flow,
                initialInputs: [{id: "payload", type: "JSON", defaults}] as InputMetaData[],
            },
        })
        await flushPromises()

        wrapper.findComponent({name: "KsEditor"}).vm.$emit("update:modelValue", "{\"env\": \"prod\"}")
        await flushPromises()
        vi.advanceTimersByTime(600)
        await flushPromises()

        expect(wrapper.emitted("update:modelValueNoDefault")?.at(-1)?.[0]).toMatchObject({payload: "{\"env\": \"prod\"}"})
    })
})
