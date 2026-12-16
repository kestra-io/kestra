import {ref} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"

const {store} = vi.hoisted(() => ({
    store: {available: true, readyToStart: true, runUntilTask: vi.fn()},
}))

vi.mock("vue-i18n", () => ({useI18n: () => ({t: (key: string) => key})}))
vi.mock("@kestra-io/topology/flow-yaml-utils", () => ({
    getTasksLines: () => ({first: {start: 2, end: 3}, second: {start: 5, end: 6}}),
}))
vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => store}))

import useRunTaskGlyphs from "./useRunTaskGlyphs"

describe("useRunTaskGlyphs", () => {
    beforeEach(() => {
        vi.clearAllMocks()
        store.available = true
        store.readyToStart = true
    })

    it("puts a run glyph on the first line of every task, reaching down to its last line", () => {
        const {runGlyphs} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runGlyphs.value).toEqual([
            {id: "first", line: 2, endLine: 3, label: "playground.run_task_glyph", disabled: false},
            {id: "second", line: 5, endLine: 6, label: "playground.run_task_glyph", disabled: false},
        ])
    })

    it("disables the glyphs while a run is in progress", () => {
        store.readyToStart = false

        const {runGlyphs} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runGlyphs.value?.every(glyph => glyph.disabled)).toBe(true)
    })

    it.each([
        ["the editor is not an editable flow", false, true],
        ["the playground is unavailable", true, false],
    ])("gives no glyph list, so no glyph margin, when %s", (_, enabled, available) => {
        store.available = available

        const {runGlyphs} = useRunTaskGlyphs(ref(enabled), ref("tasks"))

        expect(runGlyphs.value).toBeUndefined()
    })

    it("runs up to the task on click and with its downstream tasks on Shift+click", () => {
        const {onRunGlyph} = useRunTaskGlyphs(ref(true), ref("tasks"))

        onRunGlyph({id: "second", shiftKey: false})
        onRunGlyph({id: "first", shiftKey: true})

        expect(store.runUntilTask).toHaveBeenNthCalledWith(1, "second", false)
        expect(store.runUntilTask).toHaveBeenNthCalledWith(2, "first", true)
    })
})
