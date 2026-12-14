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

const vendor: InputMetaData = {id: "vendorId", type: "STRING", required: true}
const note: InputMetaData = {id: "note", type: "STRING", required: true}

describe("InputsForm locked inputs", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => {document.body.innerHTML = ""})

    async function mountForm(lockedInputs: string[] | undefined) {
        useExecutionsStore().validateExecution = vi.fn(async () => ({
            inputs: [
                {enabled: true, isDefault: false, value: "42", input: vendor},
                {enabled: true, isDefault: true, value: "", input: note},
            ],
        }))
        const wrapper = i18nMount(InputsForm, {
            shallow: true,
            global: {plugins: [KestraDesignSystem], renderStubDefaultSlot: true},
            props: {flow: {namespace: "company.team", id: "vendor"} as Flow, initialInputs: [vendor, note], lockedInputs},
        })
        await flushPromises()
        return wrapper
    }

    test("shows a locked input read-only with the value the link fixed, and leaves the others editable", async () => {
        const wrapper = await mountForm(["vendorId"])

        const locked = wrapper.find("[data-testid='input-form-vendorId']")
        expect(locked.element.tagName.toLowerCase()).toBe("ks-input-stub")
        expect(locked.attributes("disabled")).toBeDefined()
        expect(locked.attributes("modelvalue")).toBe("42")

        expect(wrapper.find("[data-testid='input-form-note']").element.tagName.toLowerCase()).toBe("ks-editor-stub")
    })

    test.each([
        ["INT", 7, "7"],
        ["BOOLEAN", true, "true"],
        ["FLOAT", 1.5, "1.5"],
        ["ARRAY", [1, 2], "[1,2]"],
        ["JSON", {region: "eu"}, "{\"region\":\"eu\"}"],
        ["DATETIME", "2026-12-10T11:00:00Z", "2026-12-10T11:00:00.000Z"],
    ])("shows a locked %s input as readable text", async (type, value, expected) => {
        const input = {id: "fixed", type, required: true} as InputMetaData
        useExecutionsStore().validateExecution = vi.fn(async () => ({
            inputs: [{enabled: true, isDefault: false, value, input}],
        }))
        const wrapper = i18nMount(InputsForm, {
            shallow: true,
            global: {plugins: [KestraDesignSystem], renderStubDefaultSlot: true},
            props: {flow: {namespace: "company.team", id: "vendor"} as Flow, initialInputs: [input], lockedInputs: ["fixed"]},
        })
        await flushPromises()

        const locked = wrapper.find("[data-testid='input-form-fixed']")
        expect(locked.element.tagName.toLowerCase()).toBe("ks-input-stub")
        expect(locked.attributes("modelvalue")).toBe(expected)
    })

    test("shows an empty read-only field when a locked input has no value", async () => {
        const input = {id: "fixed", type: "STRING", required: true} as InputMetaData
        useExecutionsStore().validateExecution = vi.fn(async () => ({
            inputs: [{enabled: true, isDefault: true, value: undefined, input}],
        }))
        const wrapper = i18nMount(InputsForm, {
            shallow: true,
            global: {plugins: [KestraDesignSystem], renderStubDefaultSlot: true},
            props: {flow: {namespace: "company.team", id: "vendor"} as Flow, initialInputs: [input], lockedInputs: ["fixed"]},
        })
        await flushPromises()

        const locked = wrapper.find("[data-testid='input-form-fixed']")
        expect(locked.attributes("disabled")).toBeDefined()
        expect(locked.attributes("modelvalue") ?? "").toBe("")
    })

    test("does not validate a locked input, so the user is never asked for it", async () => {
        const wrapper = await mountForm(["vendorId"])

        const [lockedItem, openItem] = wrapper.findAll("ks-form-item-stub")
        expect(lockedItem.attributes("prop")).toBeUndefined()
        expect(lockedItem.attributes("rules")).toBeUndefined()
        expect(openItem.attributes("prop")).toBe("note")
    })

    test("renders every input as usual when nothing is locked", async () => {
        const wrapper = await mountForm(undefined)

        expect(wrapper.find("[data-testid='input-form-vendorId']").element.tagName.toLowerCase()).toBe("ks-editor-stub")
    })
})
