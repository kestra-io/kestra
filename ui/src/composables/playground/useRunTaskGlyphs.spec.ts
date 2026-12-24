import {ref} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"

const {store} = vi.hoisted(() => ({
    store: {available: true, readyToStart: true, panelOpen: true, latestExecution: undefined as unknown, runUntilTask: vi.fn()},
}))

const stoppedBeforeSecond = {
    id: "run",
    state: {current: "BREAKPOINT"},
    taskRunList: [
        {id: "tr-first", taskId: "first", state: {current: "SUCCESS"}},
        {id: "tr-second", taskId: "second", state: {current: "BREAKPOINT"}},
    ],
}

vi.mock("vue-i18n", () => ({useI18n: () => ({t: (key: string) => key})}))
vi.mock("@kestra-io/topology/flow-yaml-utils", () => ({
    getTasksLines: () => ({first: {start: 2, end: 3}, second: {start: 5, end: 6}}),
}))
vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => store}))
vi.mock("../../stores/executions", () => ({
    useExecutionsStore: () => ({reusedTaskRunIdsOf: () => [], reusedTaskRunSourceOf: () => undefined}),
}))

import useRunTaskGlyphs from "./useRunTaskGlyphs"

describe("useRunTaskGlyphs", () => {
    beforeEach(() => {
        vi.clearAllMocks()
        store.available = true
        store.readyToStart = true
        store.panelOpen = true
        store.latestExecution = undefined
    })

    it("puts a run glyph on the first line of every task", () => {
        const {runGlyphs} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runGlyphs.value).toEqual([
            {id: "first", line: 2, label: "playground.run_task_glyph", disabled: false},
            {id: "second", line: 5, label: "playground.run_task_glyph", disabled: false},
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

    it("tints every line of the task the run stopped before, and says so on its glyph", () => {
        store.latestExecution = stoppedBeforeSecond

        const {runGlyphs, runLines} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runLines.value).toEqual([{start: 5, end: 6, status: "breakpoint"}])
        expect(runGlyphs.value?.map(glyph => glyph.markLabel)).toEqual(["playground.reuse.mark_ran", "playground.run_position.breakpoint"])
    })

    it("keeps the mark icons but drops the labels after the code once the Playground tab is closed", () => {
        Object.assign(store, {latestExecution: stoppedBeforeSecond, panelOpen: false})

        const {runGlyphs} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runGlyphs.value?.map(({mark, markLabel}) => ({mark, markLabel}))).toEqual([
            {mark: "ran", markLabel: undefined},
            {mark: undefined, markLabel: undefined},
        ])
    })

    it.each([
        ["the Playground panel is closed", {panelOpen: false}],
        ["the playground is unavailable", {available: false}],
    ])("tints nothing when %s", (_, state) => {
        Object.assign(store, {latestExecution: stoppedBeforeSecond}, state)

        const {runLines} = useRunTaskGlyphs(ref(true), ref("tasks"))

        expect(runLines.value).toBeUndefined()
    })

    it("runs up to the task on click and with its downstream tasks on Shift+click", () => {
        const {onRunGlyph} = useRunTaskGlyphs(ref(true), ref("tasks"))

        onRunGlyph({id: "second", shiftKey: false})
        onRunGlyph({id: "first", shiftKey: true})

        expect(store.runUntilTask).toHaveBeenNthCalledWith(1, "second", false)
        expect(store.runUntilTask).toHaveBeenNthCalledWith(2, "first", true)
    })
})
