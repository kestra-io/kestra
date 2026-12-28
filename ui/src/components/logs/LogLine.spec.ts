import {afterEach, describe, expect, it} from "vitest"
import {mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import KestraDesignSystem from "@kestra-io/design-system"
import LogLine from "./LogLine.vue"
import type {Log} from "../../stores/logs"

const i18n = createI18n({legacy: false, locale: "en", fallbackWarn: false, missingWarn: false})

const mountLine = (message: string) => mount(LogLine, {
    props: {log: {level: "INFO", message, timestamp: "2026-10-14T11:55:49.884Z"} as Log},
    global: {plugins: [i18n, KestraDesignSystem], stubs: {CopyToClipboard: true, LogValueActions: true}},
})

describe("LogLine", () => {
    afterEach(() => {
        localStorage.clear()
    })

    it("does not expand link markup that starts inside a style value", () => {
        // Given
        const message = "<span style=\"color:[[link x\">text execution=\"a\" flowId=\"b\" namespace=\"c\"]]</span>"

        // When
        const span = mountLine(message).find(".log-message > span")

        // Then
        expect(span.element.getAttributeNames()).toEqual(["style"])
        expect(span.text()).toBe("text execution=\"a\" flowId=\"b\" namespace=\"c\"]]")
    })

    it("links a URL in the text and leaves one in a style value alone", () => {
        // Given
        const message = "<span style=\"font-family:https://style.example\">https://text.example</span>"

        // When
        const wrapper = mountLine(message)

        // Then
        expect(wrapper.findAll(".log-message a").map(link => link.attributes("href"))).toEqual(["https://text.example"])
        expect(wrapper.find(".log-message > span").attributes("style")).toBe("font-family:https://style.example;")
    })
})
