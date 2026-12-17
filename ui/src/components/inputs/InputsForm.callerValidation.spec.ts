import {beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nShallowMount} from "../../../tests/unit/i18nMount"
import {routedPinia} from "../../../tests/unit/memoryRouter"

import {setActivePinia} from "pinia"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type ValidationResponse} from "../../stores/executions.ts"
import type {Flow} from "../../stores/flow"

const response: ValidationResponse = {
    checks: [{when: "{{ inputs.reason == 'QA' }}", message: "QA runs need a ticket", style: "WARNING", behavior: "CREATE_EXECUTION"}],
    inputs: [{
        enabled: true,
        isDefault: true,
        value: "QA",
        input: {id: "reason", type: "STRING", required: true},
    }],
}

describe("InputsForm validation by the caller", () => {
    beforeEach(() => {
        setActivePinia(routedPinia())
    })

    test("validates through the caller's function instead of the flow's endpoint", async () => {
        const store = useExecutionsStore()
        const validateExecution = vi.fn(() => Promise.resolve(response))
        store.validateExecution = validateExecution
        const validate = vi.fn(() => Promise.resolve(response))

        const wrapper = i18nShallowMount(InputsForm, {
            props: {
                flow: {id: "restart_service", namespace: "infrastructure.ops"} as unknown as Flow,
                initialInputs: [{id: "reason", type: "STRING"}],
                selectedTrigger: {inputs: {reason: "QA"}},
                validate,
            },
        })
        await flushPromises()

        expect(validate).toHaveBeenCalledWith(expect.any(FormData))
        expect(validateExecution).not.toHaveBeenCalled()
        expect(wrapper.emitted("update:checks")).toContainEqual([response.checks])
    })
})
