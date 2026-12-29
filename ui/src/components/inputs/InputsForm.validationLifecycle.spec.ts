import {afterEach, beforeEach, describe, expect, test, vi} from "vitest"
import {defineComponent, ref, watch} from "vue"
import {flushPromises} from "@vue/test-utils"
import {createPinia, setActivePinia} from "pinia"
import KestraDesignSystem, {KsForm, type FormInstance} from "@kestra-io/design-system"
import {i18nMount} from "../../../tests/unit/i18nMount"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type InputMetaData} from "../../stores/executions"
import type {Flow} from "../../stores/flow"

const messages = {"is required": "{field} is required"}

vi.mock("vue-router", () => ({
    useRoute: () => ({query: {}, params: {}, name: "flow"}),
    useRouter: () => ({replace: vi.fn(), push: vi.fn()}),
}))

vi.mock("@kestra-io/design-system", async (importOriginal) => {
    const actual = await importOriginal() as Record<string, unknown>
    const {useFormItem} = await import("element-plus")
    return {
        ...actual,
        KsMarkdown: {name: "KsMarkdown", props: ["content"], template: "<div>{{ content }}</div>"},
        KsEditor: defineComponent({
            name: "KsEditor",
            props: ["modelValue", "dataTestid"],
            emits: ["update:modelValue", "confirm"],
            setup(props) {
                const {formItem} = useFormItem()
                watch(() => props.modelValue, () => formItem?.validate("change").catch(() => {}))
            },
            template: "<div class=\"stub-editor\"><textarea :value=\"modelValue\" @input=\"$emit('update:modelValue', $event.target.value)\" @blur=\"$emit('update:modelValue', $event.target.value)\" /></div>",
        }),
    }
})

const flow = {namespace: "io.kestra.tests", id: "my_flow"} as Flow

function createTestHarness(inputsList: InputMetaData[]) {
    return defineComponent({
        components: {KsForm, InputsForm},
        setup() {
            const formRef = ref<FormInstance | null>(null)
            const inputs = ref<Record<string, unknown>>({})
            return {formRef, inputs, inputsList, flow}
        },
        template: `
            <KsForm ref="formRef" :model="inputs" labelPosition="top">
                <InputsForm
                    :flow="flow"
                    :initialInputs="inputsList"
                    v-model="inputs"
                />
            </KsForm>
        `,
    })
}

describe("InputsForm real form validation lifecycle (#22065)", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
    })

    afterEach(() => {
        document.body.innerHTML = ""
    })

    test("exercises the exact reproduction sequence: empty submit, error appears, valid KsEditor entry, blur, error disappears", async () => {
        const store = useExecutionsStore()
        store.validateExecution = vi.fn().mockResolvedValue({
            checks: [],
            inputs: [
                {
                    enabled: true,
                    isDefault: false,
                    input: {id: "reason", type: "STRING", required: true},
                    errors: [],
                },
            ],
        })

        const harness = createTestHarness([
            {id: "reason", type: "STRING", required: true},
        ])

        const wrapper = i18nMount(harness, {
            messages,
            global: {
                plugins: [KestraDesignSystem],
            },
        })
        await flushPromises()

        const form = wrapper.vm.formRef
        expect(form).toBeDefined()

        expect(wrapper.text()).not.toContain("reason is required")

        let isValid: boolean | undefined
        await form?.validate((valid: boolean) => {
            isValid = valid
        })
        await flushPromises()

        expect(isValid).toBe(false)
        await vi.waitFor(() => {
            expect(wrapper.text()).toContain("reason is required")
        })

        const textarea = wrapper.find("textarea")
        expect(textarea.exists()).toBe(true)
        textarea.element.value = "deploying urgent hotfix"
        await textarea.trigger("input")

        await textarea.trigger("blur")
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text()).not.toContain("reason is required")
        })
    })

    test("clears error on dotted field paths without clearing unrelated field errors", async () => {
        const store = useExecutionsStore()
        store.validateExecution = vi.fn().mockResolvedValue({
            checks: [],
            inputs: [
                {enabled: true, isDefault: false, input: {id: "approval.approver", type: "STRING", required: true, displayName: "Approver"}, errors: []},
                {enabled: true, isDefault: false, input: {id: "reason", type: "STRING", required: true}, errors: []},
            ],
        })

        const harness = createTestHarness([
            {id: "approval.approver", type: "STRING", required: true, displayName: "Approver"},
            {id: "reason", type: "STRING", required: true},
        ])

        const wrapper = i18nMount(harness, {
            messages,
            global: {
                plugins: [KestraDesignSystem],
            },
        })
        await flushPromises()

        const form = wrapper.vm.formRef
        await form?.validate(() => {})
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text().match(/is required/g)).toHaveLength(2)
            expect(wrapper.text()).toContain("Approver is required")
            expect(wrapper.text()).not.toContain("approval.approver is required")
            expect(wrapper.text()).toContain("reason is required")
        })

        const textareas = wrapper.findAll("textarea")
        expect(textareas).toHaveLength(2)
        textareas[0].element.value = "admin-user"
        await textareas[0].trigger("input")
        await textareas[0].trigger("blur")
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text().match(/is required/g)).toHaveLength(1)
            expect(wrapper.text()).not.toContain("approval.approver is required")
            expect(wrapper.text()).toContain("reason is required")
        })
    })

    test("shows a server-side error again after another invalid value, even when the message is unchanged", async () => {
        const store = useExecutionsStore()
        const errorMessage = "Invalid value: must match pattern ^[A-Z]+$"
        store.validateExecution = vi.fn().mockResolvedValue({
            checks: [],
            inputs: [
                {
                    enabled: true,
                    isDefault: false,
                    input: {id: "code", type: "STRING", required: true},
                    errors: [{message: errorMessage, renderError: false}],
                },
            ],
        })

        const harness = createTestHarness([
            {id: "code", type: "STRING", required: true},
        ])

        const wrapper = i18nMount(harness, {
            messages,
            global: {
                plugins: [KestraDesignSystem],
            },
        })
        await flushPromises()

        expect(wrapper.text()).not.toContain(errorMessage)

        const textarea = wrapper.find("textarea")
        expect(textarea.exists()).toBe(true)
        textarea.element.value = "invalid-1"
        await textarea.trigger("input")
        await textarea.trigger("blur")
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text()).toContain(errorMessage)
        }, {timeout: 3000})

        const callsBeforeEdit = vi.mocked(store.validateExecution).mock.calls.length
        textarea.element.value = "invalid-2"
        await textarea.trigger("input")
        await textarea.trigger("blur")
        await flushPromises()

        await vi.waitFor(() => {
            expect(vi.mocked(store.validateExecution).mock.calls.length).toBeGreaterThan(callsBeforeEdit)
        })
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text()).toContain(errorMessage)
        })
    })

    describe("required error clears after a value is entered in a control that does not validate itself", () => {
        async function mountRequired(id: string, type: InputMetaData["type"]) {
            const store = useExecutionsStore()
            store.validateExecution = vi.fn().mockResolvedValue({
                checks: [],
                inputs: [{enabled: true, isDefault: false, input: {id, type, required: true}, errors: []}],
            })
            const wrapper = i18nMount(createTestHarness([{id, type, required: true}]), {
                messages,
                global: {plugins: [KestraDesignSystem]},
            })
            await flushPromises()
            await wrapper.vm.formRef?.validate(() => {})
            await flushPromises()
            await vi.waitFor(() => expect(wrapper.text()).toContain(`${id} is required`))
            return wrapper
        }

        async function expectNoFieldError(wrapper: Awaited<ReturnType<typeof mountRequired>>, id: string) {
            await vi.waitFor(() => {
                expect(wrapper.text()).not.toContain(`${id} is required`)
                expect(wrapper.text()).not.toContain(`${id} is not`)
            }, {timeout: 2000})
        }

        test("FILE", async () => {
            const wrapper = await mountRequired("document", "FILE")
            const fileInput = wrapper.find("[data-testid='input-form-document']")
            Object.defineProperty(fileInput.element, "files", {value: [new File(["content"], "report.txt", {type: "text/plain"})]})
            await fileInput.trigger("change")

            await expectNoFieldError(wrapper, "document")
        })

        test("DURATION", async () => {
            const wrapper = await mountRequired("timeout", "DURATION")
            wrapper.findComponent({name: "KsDurationPicker"}).vm.$emit("update:modelValue", "PT1H")
            await flushPromises()

            await expectNoFieldError(wrapper, "timeout")
        })

        test("ARRAY", async () => {
            const wrapper = await mountRequired("tags", "ARRAY")
            const button = (label: string) => wrapper.findAll("button").find(b => b.text() === label)!
            await button("edit").trigger("click")
            await button("add_new_item").trigger("click")
            const cell = wrapper.find("[data-testid='array-item-field-tags-0'] input")
            await cell.setValue("prod")
            await button("save").trigger("click")
            await flushPromises()

            await expectNoFieldError(wrapper, "tags")
        })
    })

    test("shows the server error when an edit is reverted to the value whose check is still in flight", async () => {
        const store = useExecutionsStore()
        const errorMessage = "Invalid value: must match pattern ^[0-9]+$"
        const withError = {
            checks: [],
            inputs: [{enabled: true, isDefault: false, input: {id: "code", type: "STRING", required: true}, errors: [{message: errorMessage, renderError: false}]}],
        }
        let answerInFlight: (value: typeof withError) => void = () => {}
        store.validateExecution = vi.fn()
            .mockResolvedValueOnce({checks: [], inputs: [{enabled: true, isDefault: false, input: {id: "code", type: "STRING", required: true}, errors: []}]})
            .mockImplementationOnce(() => new Promise(resolve => { answerInFlight = resolve }))
            .mockResolvedValue(withError)

        const wrapper = i18nMount(createTestHarness([{id: "code", type: "STRING", required: true}]), {
            messages,
            global: {plugins: [KestraDesignSystem]},
        })
        await flushPromises()
        const textarea = wrapper.find("textarea")

        textarea.element.value = "A"
        await textarea.trigger("input")
        await vi.waitFor(() => expect(store.validateExecution).toHaveBeenCalledTimes(2), {timeout: 2000})

        textarea.element.value = "B"
        await textarea.trigger("input")
        textarea.element.value = "A"
        await textarea.trigger("input")
        await new Promise(resolve => setTimeout(resolve, 2100))

        answerInFlight(withError)
        await flushPromises()

        await vi.waitFor(() => expect(wrapper.text()).toContain(errorMessage), {timeout: 2000})
    })
})
