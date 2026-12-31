import {afterEach, describe, expect, it} from "vitest"
import {
    cleanup,
    EDITED_SOURCE,
    EDITOR_PATH,
    SAVED_SOURCE,
    openExecuteModal,
    settle,
    type Scenario,
} from "../../../tests/unit/openExecuteModal"

afterEach(cleanup)

const BOOLEANS = [true, false]

describe("execute-never-opens-leave-dialog", () => {
    for (const draft of BOOLEANS) {
        for (const newTab of BOOLEANS) {
            it(`never navigates the editor tab or opens the leave dialog with unsaved edits (draft ${draft}, new tab ${newTab})`, async () => {
                const run = await openExecuteModal({edited: true, draft, newTab})
                await run.execute()

                expect(run.triggerExecution).toHaveBeenCalledOnce()
                expect(run.router.currentRoute.value.path).toBe(EDITOR_PATH)
                expect(run.leaveDialog).not.toHaveBeenCalled()
            })
        }
    }
})

describe("execute-never-touches-edits", () => {
    for (const newTab of BOOLEANS) {
        it(`leaves the editor buffer identical through Execute and the toast link (new tab ${newTab})`, async () => {
            const run = await openExecuteModal({edited: true, newTab, editorActions: true})
            const before = {yaml: run.flowStore.flowYaml, origin: run.flowStore.flowYamlOrigin}

            await run.execute()
            run.toastAction()?.click()
            await settle()

            expect({yaml: run.flowStore.flowYaml, origin: run.flowStore.flowYamlOrigin}).toEqual(before)
            expect(run.flowStore.flowYaml).toBe(EDITED_SOURCE)
            expect(run.flowStore.flowYamlOrigin).toBe(SAVED_SOURCE)
            expect(run.saveDraft).not.toHaveBeenCalled()
            expect(run.publish).not.toHaveBeenCalled()
        })
    }
})

describe("alert-names-the-revision-that-runs", () => {
    it.each([3, 12, 140])("names revision %i and Execute submits that same revision", async (revision) => {
        const run = await openExecuteModal({edited: true, revision})

        expect(run.alertText()).toContain(`revision ${revision}`)

        await run.execute()

        expect(run.triggerExecution).toHaveBeenCalledWith(expect.objectContaining({revision}))
    })
})

describe("one-warning-alert-at-a-time", () => {
    for (const edited of BOOLEANS) {
        for (const draft of BOOLEANS) {
            it(`never shows the draft alert and the unsaved changes alert together (edited ${edited}, draft ${draft})`, async () => {
                const run = await openExecuteModal({edited, draft})

                const visible = [run.draftAlertShown(), run.alertText() !== ""].filter(Boolean)
                expect(visible.length).toBeLessThanOrEqual(1)
            })
        }
    }
})

describe("alert-iff-unsaved-source-of-this-flow", () => {
    for (const edited of BOOLEANS) {
        for (const draft of BOOLEANS) {
            for (const editingAnotherFlow of BOOLEANS) {
                for (const abandoned of BOOLEANS) {
                    const scenario: Scenario = {edited, draft, editingAnotherFlow, abandoned}
                    it(`is visible exactly for unsaved edits of this flow on a published revision (${JSON.stringify(scenario)})`, async () => {
                        const run = await openExecuteModal(scenario)

                        const expected = edited && !draft && !editingAnotherFlow && !abandoned
                        expect(run.alertText() !== "").toBe(expected)
                    })
                }
            }
        }
    }
})

describe("save-execute-enabled-iff-valid-and-editable", () => {
    for (const errors of BOOLEANS) {
        for (const readOnly of BOOLEANS) {
            it(`is enabled exactly when the editor has no errors and the flow is editable (errors ${errors}, read only ${readOnly})`, async () => {
                const run = await openExecuteModal({edited: true, errors, readOnly})

                expect(run.alertButton()?.disabled).toBe(errors || readOnly)
            })
        }
    }
})

describe("no-execution-without-successful-save", () => {
    it("creates no execution when the save fails", async () => {
        const run = await openExecuteModal({edited: true, editorActions: true, saveSucceeds: false})

        run.alertButton()!.click()
        await settle()

        expect(run.saveDraft).toHaveBeenCalledOnce()
        expect(run.triggerExecution).not.toHaveBeenCalled()
        expect(run.publish).not.toHaveBeenCalled()
    })

    it("runs the revision the save produced once the save succeeded", async () => {
        const run = await openExecuteModal({edited: true, editorActions: true, revision: 12})

        run.alertButton()!.click()
        await settle()
        await run.execute()

        expect(run.saveDraft).toHaveBeenCalledOnce()
        expect(run.triggerExecution).toHaveBeenCalledOnce()
        expect(run.triggerExecution).toHaveBeenCalledWith(expect.objectContaining({revision: 13}))
    })
})
