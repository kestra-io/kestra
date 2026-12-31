import {afterEach, describe, expect, it} from "vitest"
import en from "../../translations/en.json"
import {
    cleanup,
    EDITED_SOURCE,
    EDITOR_PATH,
    EXECUTION_PATH,
    FLOW_ID,
    NAMESPACE,
    isClosed,
    openExecuteModal,
    settle,
} from "../../../tests/unit/openExecuteModal"

afterEach(cleanup)

describe("Execute from the editor with unsaved changes", () => {
    it("runs the saved revision, closes the modal and keeps the author in the editor with their edits", async () => {
        const run = await openExecuteModal({edited: true})
        await run.execute()

        expect(run.triggerExecution).toHaveBeenCalledOnce()
        expect(run.triggerExecution).toHaveBeenCalledWith(expect.objectContaining({id: FLOW_ID, namespace: NAMESPACE, revision: 12, kind: "NORMAL"}))
        expect(isClosed(run.dialog())).toBe(true)
        expect(run.router.currentRoute.value.path).toBe(EDITOR_PATH)
        expect(run.flowStore.flowYaml).toBe(EDITED_SOURCE)
        expect(run.leaveDialog).not.toHaveBeenCalled()
        expect(run.toastAction()).toBeDefined()
    })

    it("opens the execution in a new tab from the toast without touching the editor", async () => {
        const run = await openExecuteModal({edited: true})
        await run.execute()

        run.toastAction()!.click()
        await settle()

        expect(run.windowOpen).toHaveBeenCalledOnce()
        expect(String(run.windowOpen.mock.calls[0][0])).toContain(EXECUTION_PATH)
        expect(run.windowOpen.mock.calls[0][1]).toBe("_blank")
        expect(run.router.currentRoute.value.path).toBe(EDITOR_PATH)
        expect(run.flowStore.flowYaml).toBe(EDITED_SOURCE)
        expect(run.leaveDialog).not.toHaveBeenCalled()
    })

    it("shows only the draft alert on a draft head with unsaved edits, and still keeps the author in the editor", async () => {
        const run = await openExecuteModal({edited: true, draft: true})

        expect(run.draftAlertShown()).toBe(true)
        expect(run.alertButton()).toBeNull()

        await run.execute()

        expect(run.router.currentRoute.value.path).toBe(EDITOR_PATH)
        expect(run.leaveDialog).not.toHaveBeenCalled()
        expect(run.toastAction()).toBeDefined()
    })
})

describe("Execute from a clean editor", () => {
    it("takes the author to the execution page, as before", async () => {
        const run = await openExecuteModal({edited: false})
        await run.execute()

        expect(run.router.currentRoute.value.path).toContain(EXECUTION_PATH)
        expect(run.leaveDialog).not.toHaveBeenCalled()
        expect(run.toastAction()).toBeUndefined()
    })
})

describe("Execute with the new tab behaviour", () => {
    for (const edited of [true, false]) {
        it(`opens the execution in a new tab and leaves the editor untouched (${edited ? "with" : "without"} unsaved changes)`, async () => {
            const run = await openExecuteModal({edited, newTab: true})
            await run.execute()

            expect(run.windowOpen).toHaveBeenCalledOnce()
            expect(String(run.windowOpen.mock.calls[0][0])).toContain(EXECUTION_PATH)
            expect(run.router.currentRoute.value.path).toBe(EDITOR_PATH)
            expect(run.leaveDialog).not.toHaveBeenCalled()
            expect(run.toastAction()).toBeUndefined()
        })
    }
})

describe("Unsaved changes alert in the Execute modal", () => {
    it("says the saved revision runs, not the edits, and offers Publish & Execute", async () => {
        const run = await openExecuteModal({edited: true})

        expect(run.alertText()).toContain("Unsaved Changes")
        expect(run.alertText()).toContain("12")
        expect(run.alertButton()?.textContent).toContain("Publish & Execute")
        expect(run.alertButton()?.disabled).toBe(false)
    })

    it("hands over to the publish flow when Publish & Execute is clicked", async () => {
        const run = await openExecuteModal({edited: true})

        run.alertButton()!.click()
        await settle()

        expect(run.flowStore.executeFlow).toBe("publish")
    })

    it("saves a draft and reopens the modal in publish mode when Publish & Execute is clicked", async () => {
        const run = await openExecuteModal({edited: true, editorActions: true})

        run.alertButton()!.click()
        await settle()

        expect(run.saveDraft).toHaveBeenCalledOnce()
        expect(isClosed(run.dialog())).toBe(false)
        expect(run.alertButton()).toBeNull()
        expect(document.querySelector("[data-test=\"execute-dialog-button\"]")?.textContent).toContain("Publish & Execute")
    })

    it("disables Publish & Execute while the editor has errors and still runs the saved revision from Execute", async () => {
        const run = await openExecuteModal({edited: true, errors: true})

        expect(run.alertButton()?.disabled).toBe(true)

        await run.execute()

        expect(run.triggerExecution).toHaveBeenCalledWith(expect.objectContaining({revision: 12}))
    })

    it("disables Publish & Execute when the flow is read only", async () => {
        const run = await openExecuteModal({edited: true, readOnly: true})

        expect(run.alertButton()?.disabled).toBe(true)
    })

    it("lists the editor errors inside the alert and points the disabled button at them", async () => {
        const run = await openExecuteModal({edited: true, errors: true})

        const explanation = document.querySelector<HTMLElement>("[data-test=\"unsaved-errors\"]")
        expect(explanation).not.toBeNull()
        expect(explanation!.textContent).toContain(en.en["error detected"])
        expect(explanation!.textContent).toContain("1 Error(s)")
        expect(explanation!.textContent).toContain(en.en.unsaved_changes_execute_blocked)
        expect(explanation!.querySelectorAll("[data-test=\"unsaved-error-line\"]")).toHaveLength(1)
        expect(run.alertButton()?.getAttribute("aria-describedby")).toBe(explanation!.id)
    })

    it("collapses more than three editor errors behind an Expand toggle", async () => {
        const run = await openExecuteModal({edited: true, errors: true})
        run.flowStore.flowValidation = {
            errors: ["a", "b", "c", "d", "e"].map(name => ({path: `tasks[0].${name}`, detail: `${name} is invalid`})),
        } as never
        await settle()

        const lines = () => document.querySelectorAll("[data-test=\"unsaved-error-line\"]").length
        const toggle = () => document.querySelector<HTMLButtonElement>("[data-test=\"unsaved-errors-toggle\"]")!
        expect(lines()).toBe(3)
        expect(toggle().textContent).toContain("Expand")

        toggle().click()
        await settle()

        expect(lines()).toBe(5)
        expect(toggle().getAttribute("aria-expanded")).toBe("true")
        expect(toggle().textContent).toContain("Collapse")
    })

    it("keeps the modal and the alert, and runs nothing, when the save fails", async () => {
        const run = await openExecuteModal({edited: true, editorActions: true, saveSucceeds: false})

        run.alertButton()!.click()
        await settle()

        expect(run.saveDraft).toHaveBeenCalledOnce()
        expect(run.triggerExecution).not.toHaveBeenCalled()
        expect(isClosed(run.dialog())).toBe(false)
        expect(run.alertButton()).not.toBeNull()
        expect(run.flowStore.flowYaml).toBe(EDITED_SOURCE)
    })

    it("targets the revision the save produced and runs nothing until Execute is pressed", async () => {
        const run = await openExecuteModal({edited: true, editorActions: true})

        run.alertButton()!.click()
        await settle()

        expect(run.triggerExecution).not.toHaveBeenCalled()
        expect(run.alertButton()).toBeNull()

        await run.execute()

        expect(run.triggerExecution).toHaveBeenCalledOnce()
        expect(run.triggerExecution).toHaveBeenCalledWith(expect.objectContaining({revision: 13}))
    })

    it.each([
        ["a clean editor", {edited: false}],
        ["a draft head", {edited: true, draft: true}],
        ["edits that belong to another flow", {edited: true, editingAnotherFlow: true}],
        ["stale edits left behind by an abandoned editor", {edited: true, abandoned: true}],
    ])("is absent for %s", async (_name, scenario) => {
        const run = await openExecuteModal(scenario)

        expect(run.alertButton()).toBeNull()
        expect(run.alertText()).toBe("")
    })
})
