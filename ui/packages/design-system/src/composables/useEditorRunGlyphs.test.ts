import {describe, expect, test, vi} from "vitest"
import {createApp, defineComponent, effectScope, nextTick, ref} from "vue"
import type * as monaco from "monaco-editor/editor/editor.api"
import {useEditorRunGlyphs} from "./useEditorRunGlyphs"
import type {KsEditorRunGlyph} from "../utils/editorTypes"

function fakeEditor() {
    const widgets = new Map<string, monaco.editor.IGlyphMarginWidget>()
    const editor = {
        updateOptions: vi.fn(),
        getOption: vi.fn(() => 5),
        addGlyphMarginWidget: vi.fn((w: monaco.editor.IGlyphMarginWidget) => widgets.set(w.getId(), w)),
        removeGlyphMarginWidget: vi.fn((w: monaco.editor.IGlyphMarginWidget) => widgets.delete(w.getId())),
        layoutGlyphMarginWidget: vi.fn(),
        onDidDispose: vi.fn(),
        createDecorationsCollection: vi.fn(() => ({set: vi.fn(), clear: vi.fn()})),
    }
    const lineOf = (id: string) => widgets.get(`ks-run-glyph-${id}`)?.getPosition().range.startLineNumber
    return {editor: editor as unknown as monaco.editor.IStandaloneCodeEditor, mock: editor, widgets, lineOf}
}

function setup(initial: KsEditorRunGlyph[] | undefined) {
    const glyphs = ref(initial)
    const {editor, mock, widgets, lineOf} = fakeEditor()
    const scope = effectScope()
    scope.run(() => useEditorRunGlyphs({glyphs, onRun: vi.fn()}).attach(editor))
    return {glyphs, mock, widgets, lineOf, scope}
}

const glyph = (id: string, line: number): KsEditorRunGlyph => ({id, line, label: "Run"})

describe("useEditorRunGlyphs", () => {
    test("narrows the line numbers while glyphs are shown and restores them once hidden", async () => {
        const {glyphs, mock} = setup(undefined)
        expect(mock.updateOptions).toHaveBeenLastCalledWith({glyphMargin: false})

        glyphs.value = []
        await nextTick()
        expect(mock.updateOptions).toHaveBeenLastCalledWith({glyphMargin: true, lineNumbersMinChars: 3})

        glyphs.value = undefined
        await nextTick()
        expect(mock.updateOptions).toHaveBeenLastCalledWith({glyphMargin: false, lineNumbersMinChars: 5})
    })

    test("leaves the editor options alone while the glyphs change but stay shown", async () => {
        const {glyphs, mock} = setup([glyph("a", 2)])
        mock.updateOptions.mockClear()

        glyphs.value = [glyph("a", 4), glyph("b", 6)]
        await nextTick()

        expect(mock.updateOptions).not.toHaveBeenCalled()
    })

    test("moves a glyph whose line changed instead of recreating it", async () => {
        const {glyphs, mock, lineOf} = setup([glyph("a", 2)])

        glyphs.value = [glyph("a", 7)]
        await nextTick()

        expect(lineOf("a")).toBe(7)
        expect(mock.addGlyphMarginWidget).toHaveBeenCalledOnce()
        expect(mock.layoutGlyphMarginWidget).toHaveBeenCalledOnce()
    })

    test("removes the glyphs that are no longer listed, and all of them when the scope ends", async () => {
        const {glyphs, widgets, scope} = setup([glyph("a", 2), glyph("b", 5)])

        glyphs.value = [glyph("b", 5)]
        await nextTick()
        expect([...widgets.keys()]).toEqual(["ks-run-glyph-b"])

        scope.stop()
        expect(widgets.size).toBe(0)
    })

    test("resolves the app's global components inside a glyph", () => {
        const warn = vi.spyOn(console, "warn")
        const {editor} = fakeEditor()
        const app = createApp(defineComponent({
            setup() {
                useEditorRunGlyphs({glyphs: ref([glyph("a", 1)]), onRun: vi.fn()}).attach(editor)
                return () => null
            },
        }))
        app.component("KsTooltip", {setup: (_, {slots}) => () => slots.default?.()})
        app.mount(document.createElement("div"))

        expect(warn.mock.calls.flat().join(" ")).not.toContain("Failed to resolve component")
        app.unmount()
        warn.mockRestore()
    })
})
