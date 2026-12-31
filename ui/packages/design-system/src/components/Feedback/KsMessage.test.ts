import {describe, test, expect, vi, beforeEach, afterEach} from "vitest"
import {ElMessage} from "element-plus"
import type {MessageHandler} from "element-plus"
import {KsMessage} from "./KsMessage"
import CheckCircleOutline from "vue-material-design-icons/CheckCircleOutline.vue"
import InformationOutline from "vue-material-design-icons/InformationOutline.vue"
import AlertCircleOutline from "vue-material-design-icons/AlertCircleOutline.vue"
import AlertOutline from "vue-material-design-icons/AlertOutline.vue"

vi.mock("element-plus", () => ({
    ElMessage: Object.assign(
        vi.fn(),
        {
            success: vi.fn(),
            warning: vi.fn(),
            info: vi.fn(),
            error: vi.fn(),
            closeAll: vi.fn(),
        },
    ),
}))

describe("KsMessage", () => {
    beforeEach(() => {
        vi.mocked(ElMessage).mockReturnValue({close: vi.fn()} as MessageHandler)
        vi.mocked(ElMessage.success).mockReturnValue({close: vi.fn()})
        vi.mocked(ElMessage.warning).mockReturnValue({close: vi.fn()})
        vi.mocked(ElMessage.info).mockReturnValue({close: vi.fn()})
        vi.mocked(ElMessage.error).mockReturnValue({close: vi.fn()})
    })

    afterEach(() => {
        vi.clearAllMocks()
    })

    test("is callable as a function", () => {
        KsMessage({message: "test", type: "info"})
        expect(ElMessage).toHaveBeenCalledWith({
            message: expect.objectContaining({props: {"data-test": "ks-message-info"}, children: "test"}),
            type: "info",
            plain: true,
            icon: InformationOutline,
        })
    })

    test("KsMessage.success delegates to ElMessage.success", () => {
        KsMessage.success("saved")
        expect(ElMessage.success).toHaveBeenCalledWith({
            message: expect.objectContaining({props: {"data-test": "ks-message-success"}, children: "saved"}),
            plain: true,
            icon: CheckCircleOutline,
        })
    })

    test("KsMessage.warning delegates to ElMessage.warning", () => {
        KsMessage.warning("check this")
        expect(ElMessage.warning).toHaveBeenCalledWith({
            message: expect.objectContaining({props: {"data-test": "ks-message-warning"}, children: "check this"}),
            plain: true,
            icon: AlertCircleOutline,
        })
    })

    test("KsMessage.info delegates to ElMessage.info", () => {
        KsMessage.info({message: "fyi"})
        expect(ElMessage.info).toHaveBeenCalledWith({
            message: expect.objectContaining({props: {"data-test": "ks-message-info"}, children: "fyi"}),
            plain: true,
            icon: InformationOutline,
        })
    })

    test("KsMessage.error delegates to ElMessage.error", () => {
        KsMessage.error("something broke")
        expect(ElMessage.error).toHaveBeenCalledWith({
            message: expect.objectContaining({props: {"data-test": "ks-message-error"}, children: "something broke"}),
            plain: true,
            icon: AlertOutline,
        })
    })

    test("KsMessage.closeAll delegates to ElMessage.closeAll", () => {
        KsMessage.closeAll()
        expect(ElMessage.closeAll).toHaveBeenCalled()
    })

    test("KsMessage.closeAll passes type argument", () => {
        KsMessage.closeAll("error")
        expect(ElMessage.closeAll).toHaveBeenCalledWith("error")
    })

    test("returns a MessageHandler with a close function", () => {
        const handler = KsMessage({message: "hello"})
        expect(handler).toHaveProperty("close")
    })

    test("leaves an HTML message as it is", () => {
        KsMessage.error({message: "<b>broke</b>", dangerouslyUseHTMLString: true})
        expect(ElMessage.error).toHaveBeenCalledWith(expect.objectContaining({message: "<b>broke</b>"}))
    })
})
