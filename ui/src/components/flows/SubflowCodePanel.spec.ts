import {beforeEach, describe, expect, it, vi} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../tests/unit/i18nMount"
import SubflowCodePanel from "./SubflowCodePanel.vue"

const {mockLoadFlow} = vi.hoisted(() => ({mockLoadFlow: vi.fn()}))

vi.mock("../../stores/flow", () => ({useFlowStore: () => ({loadFlow: mockLoadFlow})}))
vi.mock("../../utils/kestraHttp", () => ({handled: vi.fn()}))
vi.mock("../../composables/useEditorBindings", () => ({useEditorBindings: () => ({})}))

const mountPanel = (props: Record<string, unknown>) => i18nMount(SubflowCodePanel, {
    props,
    global: {stubs: {KsEditor: {props: ["modelValue"], template: "<pre data-test=\"subflow-panel-editor\">{{ modelValue }}</pre>"}}},
})

describe("SubflowCodePanel", () => {
    beforeEach(() => mockLoadFlow.mockReset())

    it("fetches the pinned revision without touching the store or deleted flows", async () => {
        mockLoadFlow.mockResolvedValue({source: "id: child", revision: 3})

        const wrapper = mountPanel({namespace: "company.team", flowId: "child", revision: 3})
        await flushPromises()

        expect(mockLoadFlow).toHaveBeenCalledWith({namespace: "company.team", id: "child", revision: "3", store: false})
        expect(mockLoadFlow.mock.calls[0][0]).not.toHaveProperty("allowDeleted")
        expect(wrapper.get("[data-test=subflow-panel-editor]").text()).toBe("id: child")
    })

    it("does not call the API for a malformed reference", async () => {
        const wrapper = mountPanel({namespace: "../admin", flowId: "child"})
        await flushPromises()

        expect(mockLoadFlow).not.toHaveBeenCalled()
        expect(wrapper.find("[data-test=subflow-panel-empty]").exists()).toBe(true)
    })

    it("keeps the latest target when an earlier response arrives last", async () => {
        let resolveFirst!: (flow: {source: string, revision: number}) => void
        mockLoadFlow
            .mockReturnValueOnce(new Promise(resolve => { resolveFirst = resolve }))
            .mockResolvedValueOnce({source: "id: second", revision: 1})

        const wrapper = mountPanel({namespace: "company.team", flowId: "first"})
        await wrapper.setProps({flowId: "second"})
        await flushPromises()
        resolveFirst({source: "id: first", revision: 1})
        await flushPromises()

        expect(wrapper.get("[data-test=subflow-panel-editor]").text()).toBe("id: second")
    })
})
