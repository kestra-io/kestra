import {describe, expect, it, vi} from "vitest"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import type {Execution} from "../../../stores/executions"

const store = vi.hoisted(() => ({flow: undefined as unknown}))

vi.mock("../../../stores/executions", () => ({
    useExecutionsStore: () => store,
}))

import PlaygroundReview from "./PlaygroundReview.vue"

const FLOW = {
    id: "playground_approvals",
    namespace: "company.team",
    revision: 3,
    tasks: [
        {id: "approval_static", type: "io.kestra.plugin.core.flow.Approval"},
        {id: "wait", type: "io.kestra.plugin.core.flow.Pause"},
    ],
}

function runOn(taskId: string, flowRevision = 3, state = "PAUSED"): Execution {
    return {
        id: "e1",
        namespace: "company.team",
        flowId: "playground_approvals",
        flowRevision,
        state: {current: state},
        taskRunList: [{id: "tr1", taskId, state: {current: state}}],
    } as unknown as Execution
}

function mountFor(execution: Execution) {
    return i18nMount(PlaygroundReview, {
        props: {execution},
        global: {
            stubs: {
                Review: {template: "<div data-test=\"review\" />"},
                Resume: {template: "<div data-test=\"resume\" />"},
            },
        },
    })
}

describe("PlaygroundReview", () => {
    it("offers the review, not a plain resume, when the run waits on an Approval task", () => {
        store.flow = FLOW
        const wrapper = mountFor(runOn("approval_static"))

        expect(wrapper.find("[data-test='review']").exists()).toBe(true)
        expect(wrapper.find("[data-test='resume']").exists()).toBe(false)
    })

    it("offers a resume when the run waits on a Pause task", () => {
        store.flow = FLOW
        const wrapper = mountFor(runOn("wait"))

        expect(wrapper.find("[data-test='resume']").exists()).toBe(true)
        expect(wrapper.find("[data-test='review']").exists()).toBe(false)
    })

    it("offers neither while the run is not paused", () => {
        store.flow = FLOW
        const wrapper = mountFor(runOn("wait", 3, "RUNNING"))

        expect(wrapper.html()).not.toContain("data-test")
    })

    it("offers nothing until the revision the run is on is loaded", () => {
        store.flow = FLOW
        const wrapper = mountFor(runOn("approval_static", 4))

        expect(wrapper.html()).not.toContain("data-test")
    })
})
