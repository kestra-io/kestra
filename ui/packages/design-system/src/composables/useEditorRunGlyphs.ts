import {getCurrentScope, h, onScopeDispose, render, watch, type Ref} from "vue"
import * as monaco from "monaco-editor/editor/editor.api"
import EditorRunGlyph from "../components/Form/EditorRunGlyph.vue"
import type {KsEditorRunGlyph} from "../utils/editorTypes"

type CodeEditor = monaco.editor.IStandaloneCodeEditor

interface MountedGlyph {
    node: HTMLElement
    widget: monaco.editor.IGlyphMarginWidget
    line: number
}

export interface EditorRunGlyphsContext {
    glyphs: Ref<KsEditorRunGlyph[] | undefined>
    onRun: (payload: {id: string, shiftKey: boolean}) => void
}

/** One decoration per marked line; the lines of a nested glyph take its mark, or none, over its parent's. */
function markDecorations(glyphs: KsEditorRunGlyph[]): monaco.editor.IModelDeltaDecoration[] {
    const byLine = new Map<number, KsEditorRunGlyph>()
    for (const glyph of [...glyphs].sort((a, b) => a.line - b.line)) {
        for (let line = glyph.line; line <= (glyph.endLine ?? glyph.line); line++) byLine.set(line, glyph)
    }
    return [...byLine].filter(([, glyph]) => glyph.mark).map(([line, glyph]) => ({
        range: new monaco.Range(line, 1, line, 1),
        options: {marginClassName: `ks-editor-run-mark ks-editor-run-mark-${glyph.mark}`},
    }))
}

/** Renders `glyphs` as buttons in the glyph margin, which is only shown while `glyphs` is defined. */
export function useEditorRunGlyphs(ctx: EditorRunGlyphsContext) {
    let editor: CodeEditor | undefined
    let marks: monaco.editor.IEditorDecorationsCollection | undefined
    const mounted = new Map<string, MountedGlyph>()

    function unmount(id: string) {
        const glyph = mounted.get(id)
        if (!glyph) return
        editor?.removeGlyphMarginWidget(glyph.widget)
        render(null, glyph.node)
        mounted.delete(id)
    }

    function sync() {
        if (!editor) return
        const glyphs = ctx.glyphs.value
        editor.updateOptions({glyphMargin: glyphs !== undefined})
        marks?.set(markDecorations(glyphs ?? []))

        const wanted = new Set((glyphs ?? []).map(glyph => glyph.id))
        for (const id of [...mounted.keys()]) {
            if (!wanted.has(id)) unmount(id)
        }

        for (const glyph of glyphs ?? []) {
            let entry = mounted.get(glyph.id)
            if (!entry) {
                const node = document.createElement("div")
                const created: MountedGlyph = {node, line: glyph.line, widget: {
                    getId: () => `ks-run-glyph-${glyph.id}`,
                    getDomNode: () => node,
                    getPosition: () => ({
                        lane: monaco.editor.GlyphMarginLane.Center,
                        zIndex: 1,
                        range: new monaco.Range(created.line, 1, created.line, 1),
                    }),
                }}
                entry = created
                mounted.set(glyph.id, entry)
                editor.addGlyphMarginWidget(entry.widget)
            } else if (entry.line !== glyph.line) {
                entry.line = glyph.line
                editor.layoutGlyphMarginWidget(entry.widget)
            }
            render(h(EditorRunGlyph, {
                label: glyph.label,
                disabled: glyph.disabled,
                markLabel: glyph.markLabel,
                onRun: ({shiftKey}: {shiftKey: boolean}) => ctx.onRun({id: glyph.id, shiftKey}),
            }), entry.node)
        }
    }

    function attach(codeEditor: CodeEditor) {
        for (const id of [...mounted.keys()]) unmount(id)
        marks?.clear()
        editor = codeEditor
        marks = codeEditor.createDecorationsCollection()
        codeEditor.onDidDispose?.(() => {
            if (editor !== codeEditor) return
            editor = undefined
            marks = undefined
            for (const id of [...mounted.keys()]) unmount(id)
        })
        sync()
    }

    watch(ctx.glyphs, sync)

    if (getCurrentScope()) {
        onScopeDispose(() => {
            marks?.clear()
            for (const id of [...mounted.keys()]) unmount(id)
        })
    }

    return {attach}
}
