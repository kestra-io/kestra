import {describe, it, expect, vi} from "vitest"
import {mount} from "@vue/test-utils"
import type {Flow} from "../../stores/flow"

vi.mock("override/utils/route", () => ({
    apiUrl: () => "/kestra/api/v1/main",
}))

import Curl from "./Curl.vue"

const flow = {id: "dates", namespace: "company.team", inputs: []} as unknown as Flow

describe("Curl behind a context path", () => {
    it("builds an absolute execution url that keeps the context path", () => {
        const wrapper = mount(Curl, {
            props: {flow, inputs: {}, verbose: false},
            global: {mocks: {$t: (key: string) => key}, stubs: {CopyToClipboard: true, ElAlert: true, KsAlert: true}},
        })

        expect(wrapper.find("code").text())
            .toContain(`'${window.location.origin}/kestra/api/v1/main/executions/company.team/dates'`)
        wrapper.unmount()
    })
})
