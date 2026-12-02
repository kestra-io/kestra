import {describe, expect, it} from "vitest"
import {i18nMount} from "../../../tests/unit/i18nMount"
import ValidationError from "./ValidationError.vue"

const errors = ["tasks[0].message: must not be null", "tasks[1].duration: must not be null"]

const messages = {
    flow_editor_stats: {
        errors: {
            label: "{count} Error(s)",
            action: "{count} error(s), go to the next error",
        },
    },
}

function pressEnter(button: HTMLButtonElement) {
    const keydown = new KeyboardEvent("keydown", {key: "Enter", code: "Enter", bubbles: true, cancelable: true})
    button.dispatchEvent(keydown)
    if(!keydown.defaultPrevented) {
        button.click()
    }
}

function pressSpace(button: HTMLButtonElement) {
    const keydown = new KeyboardEvent("keydown", {key: " ", code: "Space", bubbles: true, cancelable: true})
    button.dispatchEvent(keydown)
    const keyup = new KeyboardEvent("keyup", {key: " ", code: "Space", bubbles: true, cancelable: true})
    button.dispatchEvent(keyup)
    if(!keydown.defaultPrevented && !keyup.defaultPrevented) {
        button.click()
    }
}

describe("ValidationError.vue", () => {
    it("moves to the next error when Enter or Space is pressed on the error status", () => {
        const wrapper = i18nMount(ValidationError, {
            props: {errors, activatable: true},
            messages,
        })
        const button = wrapper.find("[data-test='validation-error-next']").element as HTMLButtonElement

        pressEnter(button)
        expect(wrapper.emitted("activate")).toHaveLength(1)

        pressSpace(button)
        expect(wrapper.emitted("activate")).toHaveLength(2)
    })
})
