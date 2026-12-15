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

const input: InputMetaData = {id: "someKey", type: "STRING", defaults: "test", required: false}

async function mountForm(selectedTrigger?: {inputs: Record<string, unknown>}) {
    const store = useExecutionsStore()
    store.validateExecution = vi.fn(async () => ({
        inputs: [{enabled: true, isDefault: true, value: "test", input}],
    }))
    const wrapper = i18nMount(InputsForm, {
        shallow: true,
        global: {plugins: [KestraDesignSystem]},
        props: {flow: {namespace: "company.team", id: "replay"} as Flow, initialInputs: [input], selectedTrigger},
    })
    await flushPromises()
    return wrapper
}

describe("InputsForm prefill of a value equal to the default", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => {document.body.innerHTML = ""})

    test("emits the prefilled value as a non-default input", async () => {
        const wrapper = await mountForm()

        wrapper.vm.prefillInputValue(input, "test")
        await flushPromises()

        expect(wrapper.emitted("update:modelValueNoDefault")?.at(-1)?.[0]).toEqual({someKey: "test"})
    })

    test("emits a trigger input equal to the default as a non-default input", async () => {
        const wrapper = await mountForm({inputs: {someKey: "test"}})

        expect(wrapper.emitted("update:modelValueNoDefault")?.at(-1)?.[0]).toEqual({someKey: "test"})
    })
})
