import {getCurrentInstance, getCurrentScope, h, onScopeDispose, render, watch, type Ref} from "vue"
import * as monaco from "monaco-editor/editor/editor.api"
import EditorRunGlyph from "../components/Form/EditorRunGlyph.vue"
import type {KsEditorRunGlyph} from "../utils/editorTypes"

type CodeEditor = monaco.editor.IStandaloneCodeEditor

/** Room for the run badge, which overflows its lane, before a three-digit line number; Monaco defaults to five. */
const RUN_GLYPH_LINE_NUMBERS_MIN_CHARS = 4

interface MountedGlyph {
    node: HTMLElement
    widget: monaco.editor.IGlyphMarginWidget
    line: number
}

export interface EditorRunGlyphsContext {
    glyphs: Ref<KsEditorRunGlyph[] | undefined>
    onRun: (payload: {id: string, shiftKey: boolean}) => void
}

/** Writes each marked glyph's `markLabel` after the code of its line. */
function markDecorations(glyphs: KsEditorRunGlyph[]): monaco.editor.IModelDeltaDecoration[] {
    return glyphs.flatMap(({line, mark, markLabel}) => mark && markLabel ? [{
        range: new monaco.Range(line, 1, line, Number.MAX_SAFE_INTEGER),
        options: {after: {content: markLabel, inlineClassName: `ks-editor-run-mark ks-editor-run-mark-${mark}`, inlineClassNameAffectsLetterSpacing: true}},
    }] : [])
}

/** Renders `glyphs` as buttons in the glyph margin, which is only shown while `glyphs` is defined. */
export function useEditorRunGlyphs(ctx: EditorRunGlyphsContext) {
    let editor: CodeEditor | undefined
    const appContext = getCurrentInstance()?.appContext ?? null
    let marks: monaco.editor.IEditorDecorationsCollection | undefined
    let marginShown: boolean | undefined
    let lineNumbersMinChars: number | undefined
    const mounted = new Map<string, MountedGlyph>()

    function unmount(id: string) {
        const glyph = mounted.get(id)
        if (!glyph) return
        editor?.removeGlyphMarginWidget(glyph.widget)
        render(null, glyph.node)
        mounted.delete(id)
    }

    /** Only on a show or hide, so an option a consumer sets in between is not overwritten. */
    function showMargin(codeEditor: CodeEditor, shown: boolean) {
        if (shown === marginShown) return
        if (shown) {
            lineNumbersMinChars = codeEditor.getOption(monaco.editor.EditorOption.lineNumbersMinChars)
            codeEditor.updateOptions({glyphMargin: true, lineNumbersMinChars: RUN_GLYPH_LINE_NUMBERS_MIN_CHARS})
        } else {
            codeEditor.updateOptions(marginShown ? {glyphMargin: false, lineNumbersMinChars} : {glyphMargin: false})
        }
        marginShown = shown
    }

    function sync() {
        if (!editor) return
        const glyphs = ctx.glyphs.value
        showMargin(editor, glyphs !== undefined)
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
            const vnode = h(EditorRunGlyph, {
                label: glyph.label,
                "data-value": glyph.id,
                disabled: glyph.disabled,
                mark: glyph.mark,
                markLabel: glyph.markLabel,
                onRun: ({shiftKey}: {shiftKey: boolean}) => ctx.onRun({id: glyph.id, shiftKey}),
            })
            // render() mounts outside the app, so globally registered components need its context.
            vnode.appContext = appContext
            render(vnode, entry.node)
        }
    }

    function attach(codeEditor: CodeEditor) {
        for (const id of [...mounted.keys()]) unmount(id)
        marks?.clear()
        editor = codeEditor
        marginShown = undefined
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
