import {defineComponent, nextTick, reactive, ref, shallowRef} from "vue"
import {beforeEach, describe, expect, it, vi} from "vitest"
import type * as monaco from "monaco-editor/editor/editor.api"
import {i18nMount} from "../../../tests/unit/i18nMount"

const {playgroundStore} = vi.hoisted(() => ({
    playgroundStore: {available: true, readyToStart: true, runUntilTask: (() => {}) as (...args: unknown[]) => void},
}))

vi.mock("@kestra-io/topology/flow-yaml-utils", () => ({
    getTasksLines: () => ({first: {start: 2, end: 3}, second: {start: 5, end: 6}}),
}))

const store = reactive(playgroundStore)
vi.mock("../../stores/playground", () => ({usePlaygroundStore: () => store}))

import useRunTaskGlyphs from "./useRunTaskGlyphs"

const GLYPH_MARGIN = 2

function fakeEditor() {
    const set = vi.fn()
    let onMouseDown: (event: unknown) => void = () => {}
    const editor = {
        updateOptions: vi.fn(),
        createDecorationsCollection: () => ({set, clear: vi.fn()}),
        onMouseDown: (handler: (event: unknown) => void) => {
            onMouseDown = handler
            return {dispose: vi.fn()}
        },
    }
    const click = (lineNumber: number, {shiftKey = false, type = GLYPH_MARGIN} = {}) =>
        onMouseDown({target: {type, position: {lineNumber}}, event: {shiftKey}})
    return {editor, set, click}
}

function setup({enabled = true} = {}) {
    const fake = fakeEditor()
    const enabledRef = ref(enabled)
    const monacoNamespace = {editor: {MouseTargetType: {GUTTER_GLYPH_MARGIN: GLYPH_MARGIN}}} as unknown as typeof monaco
    i18nMount(defineComponent({
        setup() {
            useRunTaskGlyphs({
                editor: shallowRef(fake.editor as unknown as monaco.editor.IStandaloneCodeEditor),
                monaco: () => monacoNamespace,
                enabled: enabledRef,
                source: ref("tasks"),
            })
            return () => null
        },
    }))
    const lastDecorations = () => fake.set.mock.lastCall?.[0] as {range: {startLineNumber: number}, options: {glyphMarginClassName: string}}[]
    return {...fake, enabledRef, lastDecorations}
}

describe("useRunTaskGlyphs", () => {
    beforeEach(() => {
        store.available = true
        store.readyToStart = true
        store.runUntilTask = vi.fn()
    })

    it("puts a run glyph on the first line of every task and turns the glyph margin on", () => {
        const {editor, lastDecorations} = setup()

        expect(lastDecorations().map(d => d.range.startLineNumber)).toEqual([2, 5])
        expect(lastDecorations()[0].options.glyphMarginClassName).toBe("run-task-glyph")
        expect(editor.updateOptions).toHaveBeenLastCalledWith({glyphMargin: true})
    })

    it("runs up to the task on click and with its downstream tasks on Shift+click", () => {
        const {click} = setup()

        click(5)
        click(2, {shiftKey: true})

        expect(store.runUntilTask).toHaveBeenNthCalledWith(1, "second", false)
        expect(store.runUntilTask).toHaveBeenNthCalledWith(2, "first", true)
    })

    it("ignores clicks outside the glyph margin or on a line that starts no task", () => {
        const {click} = setup()

        click(3)
        click(2, {type: 6})

        expect(store.runUntilTask).not.toHaveBeenCalled()
    })

    it("greys the glyphs out while a run is in progress", async () => {
        const {lastDecorations} = setup()

        store.readyToStart = false
        await nextTick()

        expect(lastDecorations()[0].options.glyphMarginClassName).toBe("run-task-glyph is-disabled")
    })

    it.each([
        ["the editor is not an editable flow", () => setup({enabled: false})],
        ["the playground is unavailable", () => {
            store.available = false
            return setup()
        }],
    ])("renders no glyph and no glyph margin when %s", (_, mount) => {
        const {editor, lastDecorations, click} = mount()

        click(2)

        expect(lastDecorations()).toEqual([])
        expect(editor.updateOptions).toHaveBeenLastCalledWith({glyphMargin: false})
        expect(store.runUntilTask).not.toHaveBeenCalled()
    })
})
