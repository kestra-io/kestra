import {describe, test, expect, vi} from "vitest"
import {ref, effectScope, nextTick} from "vue"
import * as monaco from "monaco-editor/editor/editor.api"
import {useEditorDecorations, type EditorDecorationsContext} from "./useEditorDecorations"
import type {KsEditorRunLines} from "../utils/editorTypes"

interface MockEditorHarness {
    editor: monaco.editor.IStandaloneCodeEditor
    collection: {
        clear: ReturnType<typeof vi.fn>
        append: ReturnType<typeof vi.fn>
        length: number
        decorations: monaco.editor.IModelDeltaDecoration[]
    }
    setText: (text: string) => void
    setModel: (model: ReturnType<typeof createMockModel> | undefined) => void
    getCreateCollectionCalls: () => number
}

function createMockModel(initialText: string) {
    let text = initialText
    return {
        getValue: () => text,
        setValue: (newText: string) => { text = newText },
        getPositionAt: (offset: number) => {
            const lines = text.slice(0, offset).split("\n")
            const lineNumber = lines.length
            const column = lines[lines.length - 1].length + 1
            return {lineNumber, column}
        },
        getLinesContent: () => text.split("\n"),
        getLineMaxColumn: (line: number) => {
            const lines = text.split("\n")
            return (lines[line - 1] ?? "").length + 1
        },
    }
}

function createEditorHarness(initialText = ""): MockEditorHarness {
    let currentModel: ReturnType<typeof createMockModel> | undefined = createMockModel(initialText)
    const currentDecorations: monaco.editor.IModelDeltaDecoration[] = []
    let createCollectionCalls = 0

    const collection = {
        clear: vi.fn(() => {
            currentDecorations.length = 0
        }),
        append: vi.fn((items: monaco.editor.IModelDeltaDecoration[]) => {
            currentDecorations.push(...items)
            return []
        }),
        get length() {
            return currentDecorations.length
        },
        get decorations() {
            return [...currentDecorations]
        },
    }

    const editor = {
        getModel: () => currentModel,
        createDecorationsCollection: vi.fn((initial: monaco.editor.IModelDeltaDecoration[] = []) => {
            createCollectionCalls++
            currentDecorations.push(...initial)
            return collection as unknown as monaco.editor.IEditorDecorationsCollection
        }),
        focus: vi.fn(),
        setSelection: vi.fn(),
        revealLineInCenter: vi.fn(),
    }

    return {
        editor: editor as unknown as monaco.editor.IStandaloneCodeEditor,
        collection,
        setText: (newText: string) => {
            currentModel?.setValue(newText)
        },
        setModel: (model: ReturnType<typeof createMockModel> | undefined) => {
            currentModel = model
        },
        getCreateCollectionCalls: () => createCollectionCalls,
    }
}

function createHarnessContext(harness: MockEditorHarness, overrides: Partial<EditorDecorationsContext> = {}): EditorDecorationsContext {
    return {
        pebbleEnabled: ref(true),
        highlightLine: ref(undefined),
        initialHighlight: ref(undefined),
        runLines: ref(undefined),
        codeEditor: () => harness.editor,
        modifiedEditor: () => harness.editor,
        ...overrides,
    }
}

describe("useEditorDecorations", () => {
    test("applying decorations creates a collection with one entry per Pebble token", () => {
        const text = "tasks:\n  - id: {{ task.id }}\n    message: {% if enabled %}yes{% endif %}"
        const harness = createEditorHarness(text)
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightPebble()

        expect(harness.collection.decorations.map(({options, range}) => [options.inlineClassName, range.startLineNumber, range.startColumn, range.endColumn])).toEqual([
            ["highlight-pebble-pebble", 2, 9, 12],
            ["highlight-pebble-pebbleVariable", 2, 12, 19],
            ["highlight-pebble-pebble", 2, 19, 22],
            ["highlight-pebble-pebble", 3, 14, 17],
            ["highlight-pebble-keyword", 3, 17, 19],
            ["highlight-pebble-pebble", 3, 19, 20],
            ["highlight-pebble-pebbleVariable", 3, 20, 27],
            ["highlight-pebble-pebble", 3, 27, 30],
            ["highlight-pebble-pebble", 3, 33, 36],
            ["highlight-pebble-keyword", 3, 36, 41],
            ["highlight-pebble-pebble", 3, 41, 44],
        ])
    })

    test("an unchanged model version keeps its decorations instead of rebuilding them on every cursor move", () => {
        const harness = createEditorHarness("{{ first }} and {{ second }}")
        let version = 1
        const model = harness.editor.getModel() as unknown as {getVersionId?: () => number}
        model.getVersionId = () => version
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightPebble()
        dec.highlightPebble()
        expect(harness.collection.clear).toHaveBeenCalledTimes(1)
        expect(harness.collection.length).toBe(6)

        version = 2
        harness.setText("only {{ single }}")
        dec.highlightPebble()
        expect(harness.collection.clear).toHaveBeenCalledTimes(2)
        expect(harness.collection.length).toBe(3)
    })

    test("applying lines range creates a collection entry for the specified range", () => {
        const harness = createEditorHarness("line 1\nline 2\nline 3\nline 4")
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightLinesRange({start: 2, end: 3})

        expect(harness.collection.length).toBe(1)
        expect(harness.collection.decorations[0].options.className).toBe("highlight-lines")
        expect(harness.collection.decorations[0].options.isWholeLine).toBe(true)
        expect(harness.collection.decorations[0].range).toEqual(new monaco.Range(2, 1, 3, 1))
    })

    test("run lines are painted when the editor mounts, follow their list and keep the other decorations", async () => {
        const harness = createEditorHarness("line 1\nline 2\nline 3\nline 4")
        const runLines = ref<KsEditorRunLines[] | undefined>([{start: 2, end: 3, status: "running"}])
        const dec = useEditorDecorations(createHarnessContext(harness, {runLines}))

        dec.attach(harness.editor)
        expect(harness.collection.decorations.map(({options, range}) => [options.className, options.isWholeLine, range.startLineNumber, range.endLineNumber]))
            .toEqual([["ks-editor-run-lines-running", true, 2, 3]])

        dec.highlightLinesRange({start: 1, end: 1})
        runLines.value = [{start: 4, end: 4, status: "breakpoint"}]
        await nextTick()
        expect(harness.collection.decorations.map(({options}) => options.className)).toEqual(["ks-editor-run-lines-breakpoint", "highlight-lines"])

        runLines.value = undefined
        await nextTick()
        expect(harness.collection.decorations.map(({options}) => options.className)).toEqual(["highlight-lines"])
    })

    test("applying again replaces the previous set rather than adding to it", () => {
        const harness = createEditorHarness("{{ first }} and {{ second }}")
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightPebble()
        expect(harness.collection.length).toBe(6)

        harness.setText("only {{ single }}")
        dec.highlightPebble()

        expect(harness.collection.clear).toHaveBeenCalled()
        expect(harness.collection.decorations.map(({range}) => [range.startColumn, range.endColumn])).toEqual([[6, 9], [9, 15], [15, 18]])
    })

    test("applying line range again replaces previous line range rather than adding to it", () => {
        const harness = createEditorHarness("line 1\nline 2\nline 3\nline 4\nline 5")
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightLinesRange({start: 1, end: 2})
        expect(harness.collection.length).toBe(1)

        dec.highlightLinesRange({start: 4, end: 5})

        expect(harness.collection.length).toBe(1)
        expect(harness.collection.decorations[0].range).toEqual(new monaco.Range(4, 1, 5, 1))
    })

    test("clearing removes everything", () => {
        const harness = createEditorHarness("{{ value }}")
        const pebbleEnabled = ref(true)
        const dec = useEditorDecorations(createHarnessContext(harness, {pebbleEnabled}))

        dec.attach(harness.editor)
        dec.highlightPebble()
        dec.highlightLinesRange({start: 1, end: 1})
        expect(harness.collection.length).toBe(4)

        dec.clearLinesRangeHighlights()
        expect(harness.collection.length).toBe(3)
        expect(harness.collection.decorations[0].options.inlineClassName).toBe("highlight-pebble-pebble")

        pebbleEnabled.value = false
        dec.highlightPebble()
        expect(harness.collection.length).toBe(0)
    })

    test("an empty range list clears rather than creating an empty collection", () => {
        const harness = createEditorHarness("{{ has_pebble }}")
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)
        dec.highlightPebble()
        expect(harness.collection.length).toBe(3)
        expect(harness.getCreateCollectionCalls()).toBe(1)

        harness.setText("plain text with no block")
        dec.highlightPebble()

        expect(harness.collection.length).toBe(0)
        expect(harness.collection.clear).toHaveBeenCalled()
        expect(harness.getCreateCollectionCalls()).toBe(1)
    })

    test("disposal clears the collection", () => {
        const harness = createEditorHarness("{{ pebble }}")
        const scope = effectScope()
        let dec!: ReturnType<typeof useEditorDecorations>

        scope.run(() => {
            dec = useEditorDecorations(createHarnessContext(harness))
        })

        dec.attach(harness.editor)
        dec.highlightPebble()
        expect(harness.collection.length).toBe(3)

        scope.stop()

        expect(harness.collection.clear).toHaveBeenCalled()
        expect(harness.collection.length).toBe(0)
    })

    test("no editor or no model is a no-op", () => {
        const dec = useEditorDecorations({
            pebbleEnabled: ref(true),
            highlightLine: ref(undefined),
            initialHighlight: ref(undefined),
            codeEditor: () => undefined,
            modifiedEditor: () => undefined,
        })

        expect(() => {
            dec.highlightPebble()
            dec.highlightLinesRange({start: 1, end: 2})
            dec.clearLinesRangeHighlights()
            dec.highlightInitial()
        }).not.toThrow()
    })

    test("editor without a model is a no-op", () => {
        const harness = createEditorHarness("{{ pebble }}")
        harness.setModel(undefined)
        const dec = useEditorDecorations(createHarnessContext(harness))

        dec.attach(harness.editor)

        expect(() => {
            dec.highlightPebble()
        }).not.toThrow()
        expect(harness.collection.length).toBe(0)
    })

    test("calling methods before attach is a safe no-op", () => {
        const harness = createEditorHarness("{{ pebble }}")
        const dec = useEditorDecorations(createHarnessContext(harness))

        expect(() => {
            dec.highlightPebble()
            dec.highlightLinesRange({start: 1, end: 2})
            dec.clearLinesRangeHighlights()
        }).not.toThrow()
    })

    test("highlightLine selection and initial highlight navigation", () => {
        const harness = createEditorHarness("first line\ntarget needle here\nthird line")
        const highlightLine = ref<number | undefined>(undefined)
        const initialHighlight = ref<string | undefined>("target needle")
        const dec = useEditorDecorations(createHarnessContext(harness, {
            highlightLine,
            initialHighlight,
        }))

        dec.highlightInitial()

        expect(harness.editor.focus).toHaveBeenCalled()
        expect(harness.editor.setSelection).toHaveBeenCalledWith(new monaco.Range(2, 0, 2, 19))
        expect(harness.editor.revealLineInCenter).toHaveBeenCalledWith(2)
    })
})
