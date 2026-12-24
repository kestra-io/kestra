import {beforeEach, describe, expect, it, vi} from "vitest"
import {computed, ref} from "vue"
import {flushPromises} from "@vue/test-utils"
import type {Execution} from "../../../stores/executions"

const reviewAllowed = vi.hoisted(() => ({value: true}))
vi.mock("../../../stores/executions", () => ({
    useExecutionsStore: () => ({
        flow: {tasks: [{id: "a", type: "io.kestra.plugin.core.flow.Approval", approval: true}]},
        isReviewAllowed: () => Promise.resolve(reviewAllowed.value),
    }),
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: () => true}}),
}))

const approvalLink = ref<{label: string; to: unknown}>()
vi.mock("override/components/executions/overview/OverviewExtensions", () => ({
    useApprovalLink: () => computed(() => approvalLink.value),
}))

import ApprovalActions from "./ApprovalActions.vue"
import {i18nMount} from "../../../../tests/unit/i18nMount"

const execution = {
    id: "e1",
    namespace: "ns",
    taskRunList: [{id: "tr-a", taskId: "a", state: {current: "PAUSED"}}],
} as unknown as Execution

const mountActions = (props: {execution: Execution; taskRun: {id: string}; flow?: unknown} = {execution, taskRun: {id: "tr-a"}}) => i18nMount(ApprovalActions, {
    props,
    global: {
        stubs: {
            KsDropdown: {template: "<div v-bind=\"$attrs\" data-split><slot /><slot name=\"dropdown\" /></div>"},
            KsDropdownMenu: {template: "<div><slot /></div>"},
            KsDropdownItem: {template: "<a v-bind=\"$attrs\"><slot /></a>"},
            KsButton: {props: ["to", "tag", "icon"], template: "<button v-bind=\"$attrs\" :data-to=\"JSON.stringify(to)\"><slot /></button>"},
            ReviewDialog: {name: "ReviewDialog", props: ["taskRun"], template: "<div data-test=\"dialog\" :data-task-run=\"taskRun.id\" />"},
        },
    },
})

describe("ApprovalActions", () => {
    beforeEach(() => {
        reviewAllowed.value = true
        approvalLink.value = undefined
    })

    it("shows Open approval and Review as two separate buttons", async () => {
        approvalLink.value = {label: "Open approval", to: {name: "approvals/update", params: {id: "c1"}}}

        const wrapper = mountActions()
        await flushPromises()

        expect(wrapper.find("[data-split]").exists()).toBe(false)
        expect(wrapper.findAll("button").map(button => button.attributes("data-test"))).toEqual(["open-approval", "approval-review"])
        expect(JSON.parse(wrapper.find("[data-test='open-approval']").attributes("data-to")!)).toEqual({name: "approvals/update", params: {id: "c1"}})

        await wrapper.find("[data-test='approval-review']").trigger("click")
        expect(wrapper.find("[data-test='dialog']").attributes("data-task-run")).toBe("tr-a")
    })

    it("reviews the Approval of a flow the host hands over, which the store does not hold", async () => {
        const hosted = {...execution, taskRunList: [{id: "tr-b", taskId: "b", state: {current: "PAUSED"}}]} as unknown as Execution
        const flow = {tasks: [{id: "b", type: "io.kestra.plugin.core.flow.Approval", approval: true}]}

        const withoutFlow = mountActions({execution: hosted, taskRun: {id: "tr-b"}})
        await flushPromises()
        expect(withoutFlow.find("[data-test='approval-review']").exists()).toBe(false)

        const wrapper = mountActions({execution: hosted, taskRun: {id: "tr-b"}, flow})
        await flushPromises()
        await wrapper.find("[data-test='approval-review']").trigger("click")
        expect(wrapper.find("[data-test='dialog']").attributes("data-task-run")).toBe("tr-b")
    })

    it("tells its host once the request is reviewed", async () => {
        const wrapper = mountActions()
        await flushPromises()
        await wrapper.find("[data-test='approval-review']").trigger("click")

        wrapper.findComponent({name: "ReviewDialog"}).vm.$emit("reviewed", "APPROVE")

        expect(wrapper.emitted("reviewed")).toHaveLength(1)
    })

    it("leaves the store's flow alone while the host is still loading its own", async () => {
        const wrapper = mountActions({execution, taskRun: {id: "tr-a"}, flow: null})
        await flushPromises()

        expect(wrapper.find("[data-test='approval-review']").exists()).toBe(false)
    })

    it("shows a plain Review button when no approval backs the request", async () => {
        const wrapper = mountActions()
        await flushPromises()

        expect(wrapper.find("[data-split]").exists()).toBe(false)
        expect(wrapper.find("[data-test='approval-review']").exists()).toBe(true)
        expect(wrapper.find("[data-test='open-approval']").exists()).toBe(false)
    })

    it("still links the approval to a user who cannot review the request", async () => {
        reviewAllowed.value = false
        approvalLink.value = {label: "Open approval", to: {name: "approvals/update", params: {id: "c1"}}}

        const wrapper = mountActions()
        await flushPromises()

        expect(wrapper.find("[data-test='approval-review']").exists()).toBe(false)
        expect(JSON.parse(wrapper.find("[data-test='open-approval']").attributes("data-to")!)).toEqual({name: "approvals/update", params: {id: "c1"}})
    })
})
