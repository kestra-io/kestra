import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises, type VueWrapper} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import {i18nMount} from "../../../tests/unit/i18nMount"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type InputMetaData} from "../../stores/executions"
import type {Flow} from "../../stores/flow"

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

const inputs = [{id: "replicas", type: "INT"}, {id: "retries", type: "INT"}] as InputMetaData[]

let mounted: VueWrapper | undefined

describe("InputsForm focusInput", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
    })

    afterEach(() => {
        mounted?.unmount()
    })

    test("moves the focus to the control of the input it is given, and does nothing for an input the form does not have", async () => {
        useExecutionsStore().validateExecution = vi.fn().mockResolvedValue({
            checks: [],
            inputs: inputs.map((input) => ({enabled: true, isDefault: false, input, errors: []})),
        })
        const wrapper = i18nMount(InputsForm, {
            attachTo: document.body,
            props: {flow: {namespace: "io.kestra.tests", id: "my_flow"} as Flow, initialInputs: inputs},
        })
        mounted = wrapper
        await flushPromises()

        wrapper.vm.focusInput("retries")

        const focused = document.activeElement
        expect(focused?.tagName).toBe("INPUT")
        expect(wrapper.findAll(".kel-form-item").at(1)?.element.contains(focused)).toBe(true)

        wrapper.vm.focusInput("unknown")

        expect(document.activeElement).toBe(focused)
    })
})
