import {describe, expect, it, vi} from "vitest"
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

function pressEnter(element: HTMLElement) {
    const keydown = new KeyboardEvent("keydown", {key: "Enter", code: "Enter", bubbles: true, cancelable: true})
    element.dispatchEvent(keydown)
    if(!keydown.defaultPrevented) {
        element.click()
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

async function expectTooltipToOpen() {
    await vi.waitFor(() => expect(document.querySelector(".validation-error-tooltip-popper")).not.toBeNull())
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

    it("opens the error list when the activatable error status receives focus", async () => {
        const wrapper = i18nMount(ValidationError, {
            props: {errors, activatable: true},
            messages,
        })
        const button = wrapper.find("[data-test='validation-error-next']").element as HTMLButtonElement

        button.dispatchEvent(new FocusEvent("focus"))

        await expectTooltipToOpen()
    })

    it("keeps Enter opening the error list without activating it when navigation is unavailable", async () => {
        const wrapper = i18nMount(ValidationError, {
            props: {errors, activatable: false},
            messages,
        })
        const status = wrapper.findComponent({name: "KsCodeStatus"}).element as HTMLElement

        pressEnter(status)

        await expectTooltipToOpen()
        expect(wrapper.emitted("activate")).toBeUndefined()
    })
})
