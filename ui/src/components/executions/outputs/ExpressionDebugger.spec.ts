import {beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"
import {evalExpression} from "@kestra-io/kestra-sdk/executions"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import {routedPinia} from "../../../../tests/unit/memoryRouter"
import type {Execution} from "../../../stores/executions"
import ExpressionDebugger from "./ExpressionDebugger.vue"

vi.mock("@kestra-io/kestra-sdk/executions", async (importOriginal) => ({
    ...(await importOriginal<typeof import("@kestra-io/kestra-sdk/executions")>()),
    evalExpression: vi.fn(),
}))

const KsEditor = {name: "KsEditor", props: ["modelValue", "readOnly"], template: "<div />"}

describe("ExpressionDebugger", () => {
    beforeEach(() => setActivePinia(routedPinia()))

    test("an auto-evaluated expression replaced before its answer does not show that answer", async () => {
        let answerFirst: (value: {result: string}) => void = () => {}
        vi.mocked(evalExpression)
            .mockImplementationOnce(() => new Promise((resolve) => { answerFirst = resolve }) as ReturnType<typeof evalExpression>)
            .mockResolvedValueOnce({result: "\"second\""} as Awaited<ReturnType<typeof evalExpression>>)

        const wrapper = i18nMount(ExpressionDebugger, {
            props: {execution: {id: "exec"} as Execution, autoEvaluate: true},
            global: {stubs: {KsEditor}},
        })
        await wrapper.setProps({expression: "{{ first }}"})
        await wrapper.setProps({expression: "{{ second }}"})
        await flushPromises()
        answerFirst({result: "\"first\""})
        await flushPromises()

        expect(evalExpression).toHaveBeenCalledTimes(2)
        const result = wrapper.findAllComponents({name: "KsEditor"}).find((editor) => editor.props("readOnly"))
        expect(result?.props("modelValue")).toBe("\"second\"")
    })
})
