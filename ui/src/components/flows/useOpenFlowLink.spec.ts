import {beforeEach, describe, expect, it, vi} from "vitest"
import {mount} from "@vue/test-utils"
import {defineComponent, h, provide} from "vue"

import {useOpenFlowLink, type FlowLink} from "./useOpenFlowLink"
import {SUBFLOW_OPEN_TAB_INJECTION_KEY} from "./subflowPanelKeys"

const {openFlowInNewTab} = vi.hoisted(() => ({openFlowInNewTab: vi.fn()}))

vi.mock("../../utils/openFlow", () => ({openFlowInNewTab}))
vi.mock("vue-router", () => ({useRouter: () => ({})}))

function openWith(link: FlowLink, openSubflowTab?: () => void) {
    let open!: (link: FlowLink) => void
    const Child = defineComponent({
        setup() {
            open = useOpenFlowLink()
            return () => null
        },
    })
    mount(defineComponent({
        setup() {
            if (openSubflowTab) provide(SUBFLOW_OPEN_TAB_INJECTION_KEY, openSubflowTab)
            return () => h(Child)
        },
    }))
    open(link)
}

describe("useOpenFlowLink", () => {
    beforeEach(() => openFlowInNewTab.mockClear())

    it("opens the subflow panel inside the flow editor", () => {
        const openSubflowTab = vi.fn()

        openWith({namespace: "company.team", id: "child"}, openSubflowTab)

        expect(openSubflowTab).toHaveBeenCalledWith({namespace: "company.team", flowId: "child"})
        expect(openFlowInNewTab).not.toHaveBeenCalled()
    })

    it("opens the pinned revision of the subflow", () => {
        const openSubflowTab = vi.fn()

        openWith({namespace: "company.team", id: "child", revision: 1}, openSubflowTab)

        expect(openSubflowTab).toHaveBeenCalledWith({namespace: "company.team", flowId: "child", revision: 1})
    })

    it.each([
        ["outside the flow editor", {namespace: "company.team", id: "child"}, undefined],
        ["for an execution link", {namespace: "company.team", id: "child", executionId: "abc"}, vi.fn()],
        ["for a malformed target", {namespace: "../admin", id: "child"}, vi.fn()],
    ])("falls back to a new browser tab %s", (_, link, openSubflowTab) => {
        openWith(link, openSubflowTab)

        expect(openSubflowTab ?? vi.fn()).not.toHaveBeenCalled()
        expect(openFlowInNewTab).toHaveBeenCalledWith(expect.objectContaining({namespace: link.namespace, flowId: link.id}), {})
    })
})
