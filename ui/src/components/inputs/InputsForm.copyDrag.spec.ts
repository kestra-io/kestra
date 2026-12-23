import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"

import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem, {KsMessage} from "@kestra-io/design-system"
import InputsForm from "./InputsForm.vue"
import type {Flow} from "../../stores/flow"
import type {InputMetaData} from "../../stores/executions"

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

vi.mock("../../stores/executions", async (importOriginal) => {
    const original = await importOriginal<typeof import("../../stores/executions")>()
    return {
        ...original,
        useExecutionsStore: () => ({
            validateExecution: vi.fn().mockResolvedValue({checks: [], inputs: [{
                enabled: true,
                input: {id: "region", type: "STRING", required: false},
                errors: [],
                value: null,
                isDefault: true,
            }]}),
        }),
    }
})

const copyMock = vi.fn().mockResolvedValue(undefined)

vi.mock("../../utils/utils", async (importOriginal) => ({
    ...await importOriginal<typeof import("../../utils/utils")>(),
    copy: (...args: unknown[]) => copyMock(...args),
}))

const globalConfig = {
    plugins: [KestraDesignSystem],
}

const flow = {namespace: "io.kestra.tests", id: "my_flow"} as Flow
const initialInputs = [{id: "region", type: "STRING", required: false}] as InputMetaData[]

function mountForm() {
    return i18nMount(InputsForm, {
        messages: {copied: "Copied", copy_to_clipboard: "Copy to clipboard"},
        global: globalConfig,
        shallow: true,
        props: {flow, initialInputs},
    })
}

function mountLabels(references?: boolean) {
    return i18nMount(InputsForm, {
        messages: {copied: "Copied", copy_to_clipboard: "Copy to clipboard"},
        global: {...globalConfig, stubs: {KsEditor: true, KsMarkdown: true}},
        props: {flow, initialInputs, references},
    })
}

describe("InputsForm copy/drag affordances", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        vi.clearAllMocks()
    })

    afterEach(() => {
        document.body.innerHTML = ""
    })

    test("copyInputRef calls Utils.copy with the correct Pebble reference expression", async () => {
        // Given: the component is mounted with an input "region"
        const wrapper = mountForm()
        await flushPromises()

        const ksMessageSpy = vi.spyOn(KsMessage, "success")

        // When: copyInputRef is called for "region"
        await wrapper.vm.copyInputRef("region")

        // Then: Utils.copy is called with the correct expression
        expect(copyMock).toHaveBeenCalledWith("{{ inputs.region }}")
        expect(ksMessageSpy).toHaveBeenCalled()
    })

    test("onInputDragStart sets effectAllowed and text/plain on the dataTransfer", () => {
        // Given: the component is mounted
        const wrapper = mountForm()

        const dataTransferMock = {
            effectAllowed: "",
            data: {} as Record<string, string>,
            setData(type: string, value: string) { this.data[type] = value },
            getData(type: string) { return this.data[type] },
        }

        // When: a drag is started for input "region"
        const event = {dataTransfer: dataTransferMock} as unknown as DragEvent
        wrapper.vm.onInputDragStart(event, "region")

        // Then: effectAllowed is "move" and the reference expression is in text/plain
        expect(dataTransferMock.effectAllowed).toBe("move")
        expect(dataTransferMock.data["text/plain"]).toBe("{{ inputs.region }}")
    })

    test("onInputDragStart is a no-op when dataTransfer is null", () => {
        // Given: the component is mounted
        const wrapper = mountForm()

        // When: a drag event has no dataTransfer (e.g. Firefox programmatic call)
        const event = {dataTransfer: null} as unknown as DragEvent

        // Then: no error is thrown
        expect(() => wrapper.vm.onInputDragStart(event, "region")).not.toThrow()
    })

    test("offers the copy button and the drag handle on a label by default", async () => {
        const wrapper = mountLabels()
        await flushPromises()

        expect(wrapper.find("[data-test='inputs-form-copy-input-ref']").exists()).toBe(true)
        expect(wrapper.find(".input-label-row").attributes("draggable")).toBe("true")
    })

    test("leaves both off a form someone only fills in", async () => {
        const wrapper = mountLabels(false)
        await flushPromises()

        expect(wrapper.find(".input-label-row").exists()).toBe(true)
        expect(wrapper.find("[data-test='inputs-form-copy-input-ref']").exists()).toBe(false)
        expect(wrapper.find(".input-label-row").attributes("draggable")).toBeUndefined()
    })
})
