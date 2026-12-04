import {beforeEach, describe, expect, test, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nShallowMount} from "../../../tests/unit/i18nMount"
import {routedPinia} from "../../../tests/unit/memoryRouter"

import {setActivePinia} from "pinia"
import InputsForm from "./InputsForm.vue"
import {useExecutionsStore, type ValidationResponse} from "../../stores/executions.ts"
import type {Flow} from "../../stores/flow"

const response: ValidationResponse = {
    checks: [],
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

        i18nShallowMount(InputsForm, {
            props: {
                flow: {id: "restart_service", namespace: "infrastructure.ops"} as unknown as Flow,
                initialInputs: [{id: "reason", type: "STRING"}],
                validate,
            },
        })
        await flushPromises()

        expect(validate).toHaveBeenCalledTimes(1)
        expect(validateExecution).not.toHaveBeenCalled()
    })
})
