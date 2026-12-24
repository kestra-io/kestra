import {afterAll, beforeEach, describe, expect, it, vi} from "vitest"
import {DOMWrapper, flushPromises} from "@vue/test-utils"
import {defineComponent, reactive} from "vue"

const route = vi.hoisted(() => ({current: {query: {} as Record<string, string>}}))
const replace = vi.hoisted(() => vi.fn())
const isReviewAllowed = vi.hoisted(() => vi.fn())
const narrow = vi.hoisted(() => ({value: false}))

vi.mock("vue-router", () => ({
    useRoute: () => route.current,
    useRouter: () => ({replace}),
}))

vi.mock("@vueuse/core", async (importOriginal) => {
    const {ref} = await import("vue")
    return {...await importOriginal<typeof import("@vueuse/core")>(), useMediaQuery: () => ref(narrow.value)}
})

vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({
        flow: {id: "f1", namespace: "ns", tasks: [{id: "approval", type: "io.kestra.plugin.core.flow.Approval", approval: true}, {id: "pause", type: "io.kestra.plugin.core.flow.Pause"}]},
        isReviewAllowed,
    }),
}))

vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: () => true}}),
}))

const reviewReturn = vi.hoisted(() => ({value: undefined as undefined | {label: string; to: string}}))
vi.mock("override/components/executions/overview/OverviewExtensions", async () => {
    const {ref} = await import("vue")
    return {
        useReviewReturn: () => () => reviewReturn.value,
        useApprovalLink: () => ref(undefined),
        approvalReviewDetailsComponent: {props: ["taskRun", "outputs"], template: "<span data-test=\"approval-details\">{{ taskRun.id }} {{ outputs.title }}</span>"},
    }
})

import ReviewPanel from "./ReviewPanel.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"
import type {Execution} from "../../stores/executions"

const executionWith = (...taskRuns: [id: string, state: string, taskId?: string][]) => ({
    id: "e1",
    namespace: "ns",
    flowId: "f1",
    taskRunList: taskRuns.map(([id, current, taskId = "approval"]) => ({id, taskId, state: {current}})),
}) as unknown as Execution

const Host = defineComponent({
    components: {ReviewPanel},
    props: {execution: {type: Object, required: true}},
    data: () => ({open: false}),
    template: "<ReviewPanel v-model:open=\"open\" :execution=\"execution\" />",
})

function mountPanel(execution: Execution) {
    return i18nMount(Host, {
        props: {execution},
        global: {
            stubs: {
                ReviewForm: {
                    props: ["taskRun", "readonly", "afterReview"],
                    emits: ["reviewed"],
                    template: `<div data-test="form" :data-task-run="taskRun.id" :data-readonly="readonly" :data-after-review="afterReview?.label">
                        <input><button @click="$emit('reviewed', 'APPROVE')" /><slot :outputs="{title: 'Deploy'}" />
                    </div>`,
                },
                ReviewOutcome: {props: ["taskRun"], template: "<div data-test=\"outcome\" :data-task-run=\"taskRun.id\" />"},
            },
        },
    })
}

// The panel is teleported out of the wrapper; stubbing Teleport would remount its content on every render.
const page = new DOMWrapper(document.body)
const form = () => page.find("[data-test='form']")
const outcome = () => page.find("[data-test='outcome']")

describe("ReviewPanel", () => {
    afterAll(() => {
        document.body.innerHTML = ""
    })

    beforeEach(() => {
        document.body.innerHTML = "<div id=\"app-body\"></div>"
        route.current = reactive({query: {}})
        narrow.value = false
        replace.mockReset().mockImplementation(({query}) => {
            route.current.query = query
        })
        reviewReturn.value = undefined
        isReviewAllowed.mockReset().mockResolvedValue(true)
    })

    it("opens on an execution waiting for an approval, and stays away from a plain pause", async () => {
        const wrapper = mountPanel(executionWith(["tr1", "PAUSED", "pause"]))
        await flushPromises()
        expect(page.find("[data-test='review-panel']").exists()).toBe(false)

        await wrapper.setProps({execution: executionWith(["tr1", "SUCCESS", "pause"], ["tr2", "PAUSED"])})
        await flushPromises()
        expect(wrapper.vm.open).toBe(true)
        expect(form().attributes("data-readonly")).toBe("false")
    })

    it("waits for a click on Review where it would cover the page", async () => {
        narrow.value = true
        const wrapper = mountPanel(executionWith(["tr1", "PAUSED"]))
        await flushPromises()

        expect(wrapper.vm.open).toBe(false)
    })

    it("keeps what was typed when it is closed, and stays closed while the execution refreshes", async () => {
        const wrapper = mountPanel(executionWith(["tr1", "PAUSED"]))
        await flushPromises()
        await form().find("input").setValue("half written")

        await page.find("[data-test='review-panel-close']").trigger("click")
        await wrapper.setProps({execution: executionWith(["tr0", "SUCCESS", "pause"], ["tr1", "PAUSED"])})
        expect(wrapper.vm.open).toBe(false)

        await wrapper.setData({open: true})
        expect((form().find("input").element as HTMLInputElement).value).toBe("half written")
    })

    it("shows who decides, without the form, to a user who can't review", async () => {
        isReviewAllowed.mockResolvedValue(false)
        mountPanel(executionWith(["tr1", "PAUSED"]))
        await flushPromises()

        expect(form().attributes("data-readonly")).toBe("true")
        expect(page.find("[data-test='approval-details']").text()).toBe("tr1 Deploy")
        expect(page.find("[data-test='review-panel-refused']").exists()).toBe(true)
    })

    it("shows the decision once it is made, before the execution says so, then the next approval", async () => {
        const wrapper = mountPanel(executionWith(["tr1", "PAUSED"]))
        await flushPromises()

        await form().find("button").trigger("click")
        expect(outcome().attributes("data-task-run")).toBe("tr1")
        expect(wrapper.vm.open).toBe(true)

        await wrapper.setProps({execution: executionWith(["tr1", "SUCCESS"])})
        expect(outcome().exists()).toBe(true)

        await wrapper.setProps({execution: executionWith(["tr1", "SUCCESS"], ["tr2", "PAUSED"])})
        expect(form().attributes("data-task-run")).toBe("tr2")
    })

    it("opens the approval of a review link rather than the first one waiting, with the way back it came with", async () => {
        narrow.value = true
        route.current.query = {review: "tr1", foo: "bar"}
        reviewReturn.value = {label: "Back to Approvals", to: "/approvals"}
        const wrapper = mountPanel(executionWith(["tr0", "PAUSED"], ["tr1", "PAUSED"]))
        await flushPromises()

        expect(wrapper.vm.open).toBe(true)
        expect(form().attributes("data-task-run")).toBe("tr1")
        expect(form().attributes("data-after-review")).toBe("Back to Approvals")
        expect(isReviewAllowed).toHaveBeenCalledWith({id: "e1", taskRunId: "tr1"})
        expect(replace).toHaveBeenCalledWith({query: {foo: "bar"}})
    })

    it("shows the decision for a review link to an approval that is already decided", async () => {
        route.current.query = {review: "tr1"}
        const wrapper = mountPanel(executionWith(["tr1", "SUCCESS"]))
        await flushPromises()

        expect(wrapper.vm.open).toBe(true)
        expect(outcome().attributes("data-task-run")).toBe("tr1")
    })

    it("falls back to the approval waiting when a review link names an unknown task run", async () => {
        route.current.query = {review: "unknown"}
        mountPanel(executionWith(["tr1", "PAUSED"]))
        await flushPromises()

        expect(replace).toHaveBeenCalledWith({query: {}})
        expect(form().attributes("data-task-run")).toBe("tr1")
    })

    it("waits for an approval that is still pausing instead of calling it decided", async () => {
        route.current.query = {review: "tr1"}
        const wrapper = mountPanel(executionWith(["tr1", "PAUSING"]))
        await flushPromises()
        expect(page.find("[data-test='review-panel']").exists()).toBe(false)
        expect(replace).not.toHaveBeenCalled()

        await wrapper.setProps({execution: executionWith(["tr1", "PAUSED"])})
        await flushPromises()
        expect(form().exists()).toBe(true)
    })
})
