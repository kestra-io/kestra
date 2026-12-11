import {describe, it, expect, vi} from "vitest"
import {i18nMount} from "../../../tests/unit/i18nMount"
import type {Flow} from "../../stores/flow"

vi.mock("override/utils/route", () => ({
    apiUrl: () => "/kestra/api/v1/main",
}))
vi.mock("../../composables/useEditorBindings", () => ({
    useEditorBindings: () => ({}),
}))

import Curl from "./Curl.vue"
import CopyToClipboard from "../layout/CopyToClipboard.vue"

const flow = {id: "dates", namespace: "company.team", inputs: []} as unknown as Flow
const stubs = {CopyToClipboard: true, KsEditor: {props: {modelValue: String, lang: String, readOnly: Boolean}, template: "<div />"}}

function curlText(props: Record<string, unknown>) {
    const wrapper = i18nMount(Curl, {props: {flow, inputs: {}, verbose: false, ...props}, global: {stubs}})
    const command = wrapper.findComponent(CopyToClipboard).props("text")
    wrapper.unmount()
    return command
}

describe("Curl behind a context path", () => {
    it("builds an absolute execution url that keeps the context path", () => {
        expect(curlText({})).toContain(`'${window.location.origin}/kestra/api/v1/main/executions/company.team/dates'`)
    })

    it("builds an absolute replay url that keeps the context path", () => {
        expect(curlText({replay: {executionId: "abc123"}}))
            .toContain(`'${window.location.origin}/kestra/api/v1/main/executions/abc123/actions/replay-with-inputs'`)
    })
})
