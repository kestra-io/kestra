import {beforeEach, describe, it, expect, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import type {Flow} from "../../stores/flow"

const loadFlow = vi.fn()
vi.mock("../../stores/flow", () => ({
    useFlowStore: () => ({flow: undefined, loadFlow}),
}))
vi.mock("../../composables/useEditorBindings", () => ({
    useEditorBindings: () => ({}),
}))

import WebhookCurl from "./WebhookCurl.vue"

const flow = {id: "hooked", namespace: "company.team"} as Flow

describe("WebhookCurl", () => {
    beforeEach(() => {
        vi.clearAllMocks()
    })

    it("rethrows a failed flow load with its message and the load error as cause", async () => {
        const failure = new Error("flow not found")
        loadFlow.mockRejectedValueOnce(failure)
        const errorHandler = vi.fn()

        const wrapper = i18nMount(WebhookCurl, {props: {flow}, global: {config: {errorHandler}, stubs: {KsEditor: true}}})
        await flushPromises()

        expect(loadFlow).toHaveBeenCalledWith({namespace: "company.team", id: "hooked"})
        const thrown = errorHandler.mock.calls[0][0] as Error
        expect(thrown.message).toBe("Failed to load flow: Error: flow not found")
        expect(thrown.cause).toBe(failure)
        wrapper.unmount()
    })
})
