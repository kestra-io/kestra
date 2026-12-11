import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {defineComponent, ref} from "vue"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem, {KsForm, type FormInstance} from "@kestra-io/design-system"
import {i18nMount} from "../../../tests/unit/i18nMount"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type InputMetaData} from "../../stores/executions"
import type {Flow} from "../../stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

vi.mock("@kestra-io/design-system", async (importOriginal) => ({
    ...await importOriginal<typeof import("@kestra-io/design-system")>(),
    KsEditor: {name: "KsEditor", props: ["modelValue"], template: "<div />"},
}))

const flow = {namespace: "io.kestra.tests", id: "my_flow"} as Flow

async function formWith(type: string, value: unknown) {
    const input = {id: "field", type, required: true, defaults: value} as InputMetaData
    useExecutionsStore().validateExecution = vi.fn().mockResolvedValue({
        checks: [],
        inputs: [{enabled: true, isDefault: value !== undefined, value, input, errors: []}],
    })

    const wrapper = i18nMount(defineComponent({
        components: {KsForm, InputsForm},
        setup() {
            const formRef = ref<FormInstance | null>(null)
            const inputs = ref<Record<string, unknown>>({})
            return {formRef, inputs, inputsList: [input], flow}
        },
        template: `
            <KsForm ref="formRef" :model="inputs" labelPosition="top">
                <InputsForm :flow="flow" :initialInputs="inputsList" v-model="inputs" />
            </KsForm>
        `,
    }), {
        messages: {"is required": "{field} is required"},
        global: {plugins: [KestraDesignSystem]},
    })
    await flushPromises()

    return {isValid: () => wrapper.vm.formRef!.validate().then(() => true, () => false)}
}

describe("InputsForm required rule", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
    })

    afterEach(() => {
        document.body.innerHTML = ""
    })

    test.each([
        ["STRING", "x"],
        ["INT", 3],
        ["FLOAT", 1.5],
        ["DATE", "2026-01-01"],
        ["DATETIME", "2026-01-01T10:00:00Z"],
        ["TIME", "10:00:00"],
        ["DURATION", "PT5M"],
        ["FILE", "nsfile:///data.csv"],
        ["JSON", "{\"a\": 1}"],
        ["YAML", "a: 1"],
        ["ARRAY", "[\"a\"]"],
        ["SECRET", "s3cret"],
    ])("lets a filled required %s input through", async (type, value) => {
        const {isValid} = await formWith(type, value)

        expect(await isValid()).toBe(true)
    })

    test.each(["STRING", "INT", "DURATION", "FILE", "JSON", "ARRAY"])("refuses an empty required %s input", async (type) => {
        const {isValid} = await formWith(type, undefined)

        expect(await isValid()).toBe(false)
    })
})
