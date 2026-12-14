import {afterAll, describe, test, expect} from "vitest"
import {ref} from "vue"
import KestraDesignSystem from "@kestra-io/design-system"
import TaskComplex from "./TaskComplex.vue"

import {i18nMount} from "../../../../../tests/unit/i18nMount"
import {taskComponentsReady} from "./useBlockComponent"
import {FULL_SCHEMA_INJECTION_KEY} from "../../injectionKeys"

const ASSERTION = "io.kestra.core.test.flow.Assertion"

const fullSchema = {
    $ref: "",
    definitions: {
        [ASSERTION]: {
            type: "object",
            properties: {
                value: {type: "string"},
                description: {type: "string"},
                equalTo: {type: "string", $group: "operators"},
                isNull: {type: "boolean", $group: "operators"},
            },
            required: ["value"],
            $requiredGroups: ["operators"],
        },
    },
}

function mountAssertion(modelValue: Record<string, unknown> | undefined) {
    return i18nMount(TaskComplex, {
        props: {schema: {$ref: `#/definitions/${ASSERTION}`}, modelValue, root: "assertions[0]"},
        global: {
            plugins: [KestraDesignSystem],
            provide: {[FULL_SCHEMA_INJECTION_KEY as symbol]: ref(fullSchema)},
        },
    })
}

afterAll(() => taskComponentsReady())

describe("TaskComplex required group", () => {
    test("renders the required group of a $ref item and keeps its other fields flat", () => {
        const wrapper = mountAssertion({value: "x"})
        const titles = wrapper.findAll(".gh-title")

        expect(titles.map(title => title.text())).toEqual(["Operators"])
        expect(titles[0].classes()).toContain("is-required")
        expect(wrapper.find("[data-test='field-description']").exists()).toBe(true)
    })

    test("flags the group while none of its properties is set", () => {
        const wrapper = mountAssertion({value: "x"})

        expect(wrapper.find("[data-test='group-required-missing']").isVisible()).toBe(true)
        expect(wrapper.find("[data-required-path='assertions[0].equalTo']").exists()).toBe(true)
    })

    test("stops flagging the group once one of its properties is set", () => {
        const wrapper = mountAssertion({value: "x", isNull: true})

        expect(wrapper.find("[data-test='group-required-missing']").exists()).toBe(false)
    })
})
