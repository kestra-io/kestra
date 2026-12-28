import {afterEach, describe, expect, it} from "vitest"
import LogLine from "./LogLine.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"

const mountLine = (message = "hello") => i18nMount(LogLine, {
    props: {log: {level: "INFO", message, timestamp: "2026-10-14T11:55:49.884Z"}},
    global: {stubs: {CopyToClipboard: true, LogValueActions: true}},
})

describe("LogLine", () => {
    afterEach(() => {
        localStorage.clear()
    })

    it("renders the full timestamp with a space between the date and the time", () => {
        // Given / When
        const wrapper = mountLine()

        // Then
        expect(wrapper.find(".log-time").text()).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}$/)
    })

    it("renders a single time element per line", () => {
        // Given / When
        const wrapper = mountLine()

        // Then
        expect(wrapper.findAll("time")).toHaveLength(1)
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
