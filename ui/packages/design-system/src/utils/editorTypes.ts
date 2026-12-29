import type * as monaco from "monaco-editor/editor/editor.api"
import type {TaskIconProps} from "../composables/taskIcon"
import type {DatePickerInstance} from "../composables/useEditorDatePicker"

export type EditorOptions = monaco.editor.IStandaloneEditorConstructionOptions & {
    renderSideBySide?: boolean
    useInlineViewWhenSpaceIsLimited?: boolean
    renderOverviewRuler?: boolean
    hideUnchangedRegions?: monaco.editor.IDiffEditorBaseOptions["hideUnchangedRegions"]
}

export type KsEditorOptions = {
    keepFocused?: boolean
    largeSuggestions?: boolean
    fullHeight?: boolean
    customHeight?: number
    diffSideBySide?: boolean
    wordWrap?: boolean
    lineNumbers?: boolean
    minimap?: boolean
    creating?: boolean
    shouldFocus?: boolean
    showScroll?: boolean
    diffOverviewBar?: boolean
    scrollKey?: string
    suggestionsOnFocus?: boolean
    pebble?: boolean
    duplicateTaskIdMarkers?: boolean
    highlightLine?: number
    initialHighlight?: string
    editor?: EditorOptions
}

export type KsEditorSchemaType = "flow" | "dashboard" | "app" | "testsuites" | "section" | string

export interface KsEditorExposes {
    focus: () => void
    destroy: () => void
    highlightLinesRange: (range: {start: number, end: number}) => void
    clearLinesRangeHighlights: () => void
    addContentWidget: (widget: {id: string, position: monaco.IPosition, height: number, right: string}) => Promise<void>
    removeContentWidget: (id: string) => void
    insertTextAtCursor: (text: string) => void
    monaco: typeof monaco
    getEditor: () => monaco.editor.IStandaloneCodeEditor | monaco.editor.IStandaloneDiffEditor | undefined
}

/** A run button in the glyph margin, on the first line of what it runs. */
export interface KsEditorRunGlyph {
    id: string
    line: number
    label: string
    disabled?: boolean
    /** How the last run went: sets the icon beside the run button and the tone of `markLabel`, which is written after the code of the line. */
    mark?: "ran" | "reused" | "failed" | "running" | "skipped"
    markLabel?: string
}

/** The lines of what a run is on, tinted with the colour of that status. */
export interface KsEditorRunLines {
    start: number
    end: number
    status: "running" | "breakpoint" | "paused"
}

export interface KsEditorProps {
    modelValue?: string
    original?: string
    lang?: string
    path?: string
    schemaType?: KsEditorSchemaType
    /** A theme name from `@kestra-io/plumage`; `light` and `dark` map to Kestra Light and Kestra Dark. */
    theme?: string
    placeholder?: string | number
    label?: string
    readOnly?: boolean
    inline?: boolean
    navbar?: boolean
    configureLanguage?: (editor: monaco.editor.ICodeEditor | undefined, language: string, schemaType?: string) => Promise<void>
    loadTaskIcon?: TaskIconProps["loadIcon"]
    options?: KsEditorOptions
    /** Undefined hides the glyph margin; an empty list keeps it, so it does not jump while the source is being typed. */
    runGlyphs?: KsEditorRunGlyph[]
    runLines?: KsEditorRunLines[]
}

export type ResolvedKsEditorProps = KsEditorProps & Required<Pick<KsEditorProps,
    "modelValue" | "path" | "theme" | "placeholder" | "readOnly" | "inline" | "navbar"
>>

export interface KsEditorEmit {
    (e: "save", value?: string): void
    (e: "execute", value?: string): void
    (e: "focus"): void
    (e: "focusout", value?: string): void
    (e: "update:modelValue", value: string): void
    (e: "cursor", payload: {position: monaco.Position, model: monaco.editor.ITextModel}): void
    (e: "confirm", value?: string): void
    (e: "mouse-move", event: monaco.editor.IEditorMouseEvent): void
    (e: "mouse-leave", event: monaco.editor.IPartialEditorMouseEvent): void
    (e: "editorMounted", editor: monaco.editor.IStandaloneCodeEditor | monaco.editor.IStandaloneDiffEditor | undefined): void
    (e: "editor-warnings", warnings: {line: number, message: string}[]): void
    (e: "run-glyph", payload: {id: string, shiftKey: boolean}): void
}

export interface KsEditorTemplateRefs {
    editorRef: import("vue").Ref<HTMLDivElement | null>
    container: import("vue").Ref<HTMLDivElement | undefined>
    datePickerWrapper: import("vue").Ref<HTMLElement | undefined>
    datePicker: import("vue").Ref<DatePickerInstance | undefined>
}
