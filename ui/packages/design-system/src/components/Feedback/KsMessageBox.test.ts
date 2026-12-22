import {describe, test, expect, vi, beforeEach, afterEach} from "vitest"
import {ElMessageBox, type MessageBoxData} from "element-plus"
import {nextTick} from "vue"
import {KsMessageBox} from "./KsMessageBox"

vi.mock("element-plus", () => ({
    ElMessageBox: Object.assign(
        vi.fn(),
        {
            alert: vi.fn(),
            confirm: vi.fn(),
            prompt: vi.fn(),
            close: vi.fn(),
        },
    ),
}))

describe("KsMessageBox", () => {
    beforeEach(() => {
        vi.mocked(ElMessageBox).mockResolvedValue("confirm" as MessageBoxData)
        vi.mocked(ElMessageBox.alert).mockResolvedValue("confirm" as MessageBoxData)
        vi.mocked(ElMessageBox.confirm).mockResolvedValue("confirm" as MessageBoxData)
        vi.mocked(ElMessageBox.prompt).mockResolvedValue({value: "input", action: "confirm"} as MessageBoxData)
    })

    afterEach(() => {
        vi.clearAllMocks()
    })

    test("is callable as a function with options object", () => {
        KsMessageBox({title: "Confirm", message: "Are you sure?"})
        expect(ElMessageBox).toHaveBeenCalledWith(expect.objectContaining({title: "Confirm", message: "Are you sure?"}))
    })

    test("KsMessageBox.confirm delegates to ElMessageBox.confirm", () => {
        KsMessageBox.confirm("Delete item?", "Confirmation", {type: "warning"})
        expect(ElMessageBox.confirm).toHaveBeenCalledWith(
            "Delete item?",
            "Confirmation",
            expect.objectContaining({type: "warning"}),
        )
    })

    test("KsMessageBox.alert delegates to ElMessageBox.alert", () => {
        KsMessageBox.alert("Read this", "Notice")
        expect(ElMessageBox.alert).toHaveBeenCalledWith("Read this", "Notice", expect.anything())
    })

    test("KsMessageBox.prompt delegates to ElMessageBox.prompt", () => {
        KsMessageBox.prompt("Enter value", "Input")
        expect(ElMessageBox.prompt).toHaveBeenCalledWith("Enter value", "Input", expect.anything())
    })

    test("KsMessageBox.close delegates to ElMessageBox.close", () => {
        KsMessageBox.close()
        expect(ElMessageBox.close).toHaveBeenCalled()
    })

    test("KsMessageBox.confirm returns a promise", () => {
        const result = KsMessageBox.confirm("Sure?", "Title")
        expect(result).toBeInstanceOf(Promise)
    })

    test("puts the marker classes in the options when they are passed in place of the title", () => {
        KsMessageBox.confirm("Delete item?", {title: "Confirmation", confirmButtonClass: "danger"})
        expect(ElMessageBox.confirm).toHaveBeenCalledWith(
            "Delete item?",
            expect.objectContaining({title: "Confirmation", confirmButtonClass: "danger ks-message-box-confirm", cancelButtonClass: "ks-message-box-cancel"}),
            undefined,
        )
    })

    test("names the confirm and cancel buttons once the box is open", async () => {
        const confirmButton = document.createElement("button")
        const cancelButton = document.createElement("button")
        vi.mocked(ElMessageBox.confirm).mockImplementation((_message, _title, options) => {
            confirmButton.className = options?.confirmButtonClass ?? ""
            cancelButton.className = options?.cancelButtonClass ?? ""
            document.body.append(confirmButton, cancelButton)
            return Promise.resolve("confirm" as MessageBoxData)
        })

        KsMessageBox.confirm("Delete item?", "Confirmation", {confirmButtonClass: "danger"})
        await nextTick()

        expect(confirmButton.classList).toContain("danger")
        expect(confirmButton.getAttribute("data-test")).toBe("message-box-confirm")
        expect(cancelButton.getAttribute("data-test")).toBe("message-box-cancel")
        confirmButton.remove()
        cancelButton.remove()
    })
})
