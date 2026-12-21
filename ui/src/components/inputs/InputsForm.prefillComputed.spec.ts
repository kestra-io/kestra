import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem from "@kestra-io/design-system"
import {i18nMount} from "../../../tests/unit/i18nMount"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type InputMetaData} from "../../stores/executions"
import type {Flow} from "../../stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

const size: InputMetaData = {id: "size", type: "STRING", defaults: "small", required: false}
const estimate: InputMetaData = {
    id: "estimate",
    type: "STRING",
    dependsOn: {inputs: ["size"]},
    defaults: "{{ inputs.size }} costs",
    required: false,
}

async function mountForm() {
    const store = useExecutionsStore()
    // Like the server: a value that is sent is kept, a missing one takes its default.
    store.validateExecution = vi.fn(async ({formData}: Parameters<typeof store.validateExecution>[0]) => {
        const sent = (id: string) => (formData?.get(id) ?? null) as string | null
        const chosen = sent("size") ?? "small"
        return {
            inputs: [
                {enabled: true, isDefault: sent("size") === null, value: chosen, input: size},
                {enabled: true, isDefault: sent("estimate") === null, value: sent("estimate") ?? `${chosen} costs`, input: estimate},
            ],
        }
    })
    const wrapper = i18nMount(InputsForm, {
        shallow: true,
        global: {plugins: [KestraDesignSystem]},
        props: {flow: {namespace: "company.team", id: "replay"} as Flow, initialInputs: [size, estimate]},
    })
    await flushPromises()
    return wrapper
}

describe("InputsForm prefill of an input computed from other inputs", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => {document.body.innerHTML = ""})

    test("computes it again from the prefilled inputs instead of keeping the previous answer", async () => {
        const wrapper = await mountForm()

        wrapper.vm.prefillInputValue(size, "large")
        wrapper.vm.prefillInputValue(estimate, "small costs")
        await wrapper.vm.validateInputs()
        await flushPromises()

        expect(wrapper.vm.inputsValues.estimate).toBe("large costs")
        wrapper.unmount()
    })
})
