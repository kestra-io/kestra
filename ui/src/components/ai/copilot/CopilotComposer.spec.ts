import {describe, it, expect, vi} from "vitest"
import {nextTick} from "vue"
import {mount} from "@vue/test-utils"
import CopilotComposer from "./CopilotComposer.vue"
import {mountGlobal} from "../../../../tests/unit/components/ai/copilot/_helpers"

const mountComposer = (props = {}) =>
    mount(CopilotComposer, {props: {mode: "ASK", ...props}, global: mountGlobal})

const input = (w: ReturnType<typeof mountComposer>) => w.find("[data-test=\"copilot-composer-input\"]")
const sendBtn = (w: ReturnType<typeof mountComposer>) => w.find("[data-test=\"copilot-send\"]")

describe("CopilotComposer", () => {
    it("offers the three modes ordered by capability (Ask / Plan / Edit)", () => {
        const labels = mountComposer().findAll("[data-test='copilot-mode-option']").map((b) => b.text())
        expect(labels).toEqual(["Ask", "Plan", "Edit"])
    })

    it("disables send until there is non-whitespace input", async () => {
        const w = mountComposer()
        expect(sendBtn(w).attributes("disabled")).toBeDefined()

        await input(w).setValue("   ")
        expect(sendBtn(w).attributes("disabled")).toBeDefined()

        await input(w).setValue("hello")
        expect(sendBtn(w).attributes("disabled")).toBeUndefined()
    })

    it("emits submit with trimmed text and clears the draft on click", async () => {
        const w = mountComposer()
        await input(w).setValue("  make a flow  ")
        await sendBtn(w).trigger("click")

        expect(w.emitted("submit")?.[0]).toEqual(["make a flow"])
        expect((input(w).element as HTMLTextAreaElement).value).toBe("")
    })

    it("submits on Enter but not on Shift+Enter", async () => {
        const w = mountComposer()
        await input(w).setValue("hi")

        await input(w).trigger("keydown", {key: "Enter", shiftKey: true})
        expect(w.emitted("submit")).toBeUndefined()

        await input(w).trigger("keydown", {key: "Enter"})
        expect(w.emitted("submit")?.[0]).toEqual(["hi"])
    })

    it("relays mode changes from the dropdown via update:mode", async () => {
        const w = mountComposer()
        // The dropdown items are Ask / Plan / Edit; clicking "Plan" (index 1) emits PLAN.
        await w.findAll("[data-test='copilot-mode-option']")[1].trigger("click")
        expect(w.emitted("update:mode")?.[0]).toEqual(["PLAN"])
    })

    it("does not submit while disabled", async () => {
        const w = mountComposer({disabled: true})
        await input(w).setValue("hi")
        await input(w).trigger("keydown", {key: "Enter"})
        expect(w.emitted("submit")).toBeUndefined()
    })

    it("disables every control and explains why on Send when there is a lasting reason", async () => {
        const w = mountComposer({disabledReason: "No provider", describedBy: "why", modelValue: "hi"})

        expect(input(w).attributes("disabled")).toBeDefined()
        expect(input(w).attributes("aria-describedby")).toBe("why")
        const mode = w.find(".copilot-mode-trigger")
        expect(mode.attributes("disabled")).toBeDefined()
        expect(mode.attributes("aria-describedby")).toBe("why")
        expect(sendBtn(w).attributes("disabled")).toBeDefined()
        expect(sendBtn(w).attributes("aria-describedby")).toBe("why")
        expect(w.find(".ks-tooltip").attributes("data-tooltip")).toBe("No provider")

        await input(w).trigger("keydown", {key: "Enter"})
        expect(w.emitted("submit")).toBeUndefined()
    })

    it("shows the Send tooltip on hover and on keyboard focus, and hides it once both leave", async () => {
        const w = mountComposer({disabledReason: "No provider"})
        const wrapper = w.find("[data-test=\"copilot-send-wrapper\"]")
        const visible = () => w.find(".ks-tooltip").attributes("data-visible")
        expect(visible()).toBe("false")

        await wrapper.trigger("focus")
        expect(visible()).toBe("true")
        await wrapper.trigger("mouseenter")
        await wrapper.trigger("blur")
        expect(visible()).toBe("true")
        await wrapper.trigger("mouseleave")
        expect(visible()).toBe("false")
    })

    it("shows no tooltip on Send while the composer is usable", () => {
        expect(mountComposer().find(".ks-tooltip").attributes("data-tooltip")).toBeUndefined()
    })

    it("hides the mic when the Web Speech API is unavailable (e.g. jsdom)", () => {
        // No SpeechRecognition in jsdom → voice input degrades gracefully to no mic button.
        expect(mountComposer().find("[data-test=\"copilot-mic\"]").exists()).toBe(false)
    })

    it("reflects an external v-model value in the textarea (seed/prefill)", () => {
        const w = mountComposer({modelValue: "Fix this error"})
        expect((input(w).element as HTMLTextAreaElement).value).toBe("Fix this error")
        // A seeded prompt is submittable straight away.
        expect(sendBtn(w).attributes("disabled")).toBeUndefined()
    })

    it("grows to fit a multiline draft that is already in the model when it mounts", async () => {
        // jsdom has no layout, so stand in for the height a multiline draft would measure.
        const scrollHeight = vi.spyOn(HTMLTextAreaElement.prototype, "scrollHeight", "get").mockReturnValue(210)
        try {
            const w = mountComposer({modelValue: "Fix this flow\n\njava.lang.RuntimeException\n\tat io.kestra"})
            await nextTick()
            // Without sizing on mount the box keeps its one-row height around the whole prompt.
            expect((input(w).element as HTMLTextAreaElement).style.height).toBe("210px")
        } finally {
            scrollHeight.mockRestore()
        }
    })

    it("emits update:modelValue as the user types", async () => {
        const w = mountComposer()
        await input(w).setValue("hello")
        expect(w.emitted("update:modelValue")?.at(-1)).toEqual(["hello"])
    })

    it("replaces send with stop while streaming", async () => {
        const w = mountComposer({streaming: true, disabled: true})
        expect(sendBtn(w).exists()).toBe(false)
        const stop = w.find("[data-test=\"copilot-stop\"]")
        expect(stop.exists()).toBe(true)
        expect(stop.attributes("disabled")).toBeUndefined()

        await stop.trigger("click")
        expect(w.emitted("stop")).toHaveLength(1)
    })

    it("shows nothing about usage for a provider with no ceiling configured", () => {
        const w = mountComposer({usage: {enabled: false, remainingPercent: 100, warning: false, exceeded: false, warningThresholdPercent: 10}})
        expect(w.find("[data-test=\"copilot-usage\"]").exists()).toBe(false)
    })

    it("shows what is left, and warns once inside the threshold", () => {
        const w = mountComposer({usage: {enabled: true, remainingPercent: 8, warning: true, exceeded: false, warningThresholdPercent: 10}})
        const tag = w.find("[data-test=\"copilot-usage\"]")

        expect(tag.text()).toBe("8% left")
        expect(tag.attributes("data-type")).toBe("warning")
        expect(w.find(".ks-tooltip-content").text()).toContain("close to this provider's AI usage limit")
        // Still sendable: a warning is a heads-up, not a refusal.
        expect(sendBtn(w).attributes("disabled")).toBeDefined()
    })

    it("stops a turn being sent once the ceiling is reached", async () => {
        const w = mountComposer({usage: {enabled: true, remainingPercent: 0, warning: true, exceeded: true, warningThresholdPercent: 10}})
        await input(w).setValue("make a flow")

        // The server refuses this before calling the model, so sending would spend a round trip to be told so.
        expect(sendBtn(w).attributes("disabled")).toBeDefined()
        expect(w.find("[data-test=\"copilot-usage\"]").attributes("data-type")).toBe("danger")
        await sendBtn(w).trigger("click")
        expect(w.emitted("submit")).toBeUndefined()
    })

    it("locks the prompt as read-only and hides non-send controls while still allowing submit", async () => {
        const w = mountComposer({
            modelValue: "Prefilled tour prompt",
            readonly: true,
            providers: [{id: "p1", displayName: "GPT"}],
        })

        expect(input(w).attributes("readonly")).toBeDefined()
        expect(w.find("[data-test=\"copilot-mode-selector\"]").exists()).toBe(false)
        expect(w.find("[data-test=\"copilot-provider-selector\"]").exists()).toBe(false)
        expect(w.find("[data-test=\"copilot-mic\"]").exists()).toBe(false)
        expect(sendBtn(w).attributes("disabled")).toBeUndefined()

        await sendBtn(w).trigger("click")
        expect(w.emitted("submit")).toEqual([["Prefilled tour prompt"]])
    })
})
