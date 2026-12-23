import type {Meta, StoryObj} from "@storybook/vue3-vite"
import {ref, watchEffect} from "vue"
import {themes} from "@kestra-io/plumage"
import {expect, waitFor, within} from "storybook/test"
import KsEditor from "./KsEditor.vue"
import KsForm from "./KsForm/KsForm.vue"
import KsFormItem from "./KsForm/KsFormItem.vue"
import KsButton from "../Basic/KsButton/KsButton.vue"
import {useTheme} from "../../composables/useTheme"
import type {KsEditorRunGlyph, KsEditorRunLines} from "../../utils/editorTypes"

const meta: Meta<typeof KsEditor> = {
    title: "Components/Form/KsEditor",
    component: KsEditor,
    tags: ["autodocs"],
    argTypes: {
        lang: {control: "select", options: ["yaml", "json", "python", "javascript", "typescript", "shell", "markdown", "plaintext", "yaml-pebble"]},
        schemaType: {control: "select", options: [undefined, "flow", "dashboard", "app", "testsuites", "section"]},
        theme: {control: "select", options: themes.map(theme => theme.name)},
        inline: {control: "boolean"},
        readOnly: {control: "boolean"},
        navbar: {control: "boolean"},
        options: {control: "object"},
    },
    parameters: {
        docs: {description: {component: "KsEditor is the unified Monaco-based code editor for the Kestra UI. It replaces the legacy `Editor.vue` and `MonacoEditor.vue` wrappers and exposes a single prop surface for every use-case (yaml/json/python/etc., inline single-line, diff, flow schema autocompletion, dashboard, app, testsuites, plaintext file preview, ...)."}},
    },
}
export default meta
type Story = StoryObj<typeof KsEditor>

const YAML_SAMPLE = `id: hello-world
namespace: company.team
tasks:
  - id: hello
    type: io.kestra.plugin.core.log.Log
    message: "Hello, {{ flow.id }}!"
`

const RUN_MARKS_SAMPLE = `id: orders_pipeline
namespace: company.analytics
tasks:
  - id: extract
    type: io.kestra.plugin.core.http.Download
    uri: https://example.com/orders.csv
  - id: transform
    type: io.kestra.plugin.scripts.python.Script
    script: |
      print("transform")
  - id: checks
    type: io.kestra.plugin.core.flow.If
    condition: "{{ outputs.transform.vars.valid }}"
    then:
      - id: load
        type: io.kestra.plugin.core.log.Log
        message: Loading
    else:
      - id: alert
        type: io.kestra.plugin.core.log.Log
        message: Invalid orders
  - id: report
    type: io.kestra.plugin.core.log.Log
    message: Done
`

const PEBBLE_SAMPLE = `id: pebble
namespace: company.team
inputs:
  - id: name
    type: STRING
    defaults: World
variables:
  greeting: "{{ 'Hello, ' ~ inputs.name | upper }}"
  when: "{{ now() | date('yyyy-MM-dd', timeZone='Europe/Paris') }}"
tasks:
  - id: hello
    type: io.kestra.plugin.core.log.Log
    message: |
      {% for row in outputs.fetch.rows %}
      {{ loop.index }}: {{ row['id'] ?? 0 }} {{ row.value | json }}
      {% endfor %}
  - id: files
    type: io.kestra.plugin.scripts.shell.Commands
    commands:
      - echo "{{ secret('API_KEY') }}" > {{ workingDir }}/key.txt
`

const JSON_SAMPLE = `{
  "name": "kestra",
  "version": "1.0.0",
  "tags": ["{{ env }}", "{{ flow.id }}"]
}
`

export const Default: Story = {
    render: (args) => ({
        components: {KsEditor},
        setup() {
            const value = ref(YAML_SAMPLE)
            return {args, value}
        },
        template: "<div style=\"padding:24px;height:360px\"><ks-editor v-model=\"value\" v-bind=\"args\" /></div>",
    }),
    args: {
        lang: "yaml",
        theme: "dark",
        path: "",
        placeholder: "",
        label: "",
        readOnly: false,
        inline: false,
        navbar: true,
    },
}

export const FlowSchema: Story = {
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref(PEBBLE_SAMPLE)} },
        template: "<div style=\"padding:24px;height:420px\"><ks-editor v-model=\"value\" lang=\"yaml\" schemaType=\"flow\" /></div>",
    }),
    parameters: {controls: {disable: true}, docs: {description: {story: "With `schemaType=flow`, pebble `{{ }}` highlighting is auto-enabled, with keywords, strings, numbers, functions and filters inside a block in the theme's code colors, and duplicate task-id markers are added on parse errors. Autocompletion is wired by the consumer via `configureLanguage` prop."}}},
}

export const Inline: Story = {
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref("hello = {{ flow.id }}")} },
        template: "<div style=\"padding:24px;width:480px\"><ks-editor v-model=\"value\" lang=\"yaml-pebble\" :inline=\"true\" /></div>",
    }),
    parameters: {controls: {disable: true}, docs: {description: {story: "Single-line variant — navbar suppressed, height clamped to one line, no minimap, no line numbers."}}},
}

export const Diff: Story = {
    render: () => ({
        components: {KsEditor},
        setup() {
            const original = ref(YAML_SAMPLE)
            const modified = ref(YAML_SAMPLE.replace("hello", "world"))
            return {original, modified}
        },
        template: "<div style=\"padding:24px;height:420px\"><ks-editor v-model=\"modified\" :original=\"original\" lang=\"yaml\" /></div>",
    }),
    parameters: {controls: {disable: true}, docs: {description: {story: "Passing `original` mounts the diff editor. Toggle `options.diffSideBySide` for inline vs side-by-side."}}},
}

export const Json: Story = {
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref(JSON_SAMPLE)} },
        template: "<div style=\"padding:24px;height:360px\"><ks-editor v-model=\"value\" lang=\"json\" /></div>",
    }),
    parameters: {controls: {disable: true}, docs: {description: {story: "JSON mode. Pebble highlighting is OFF by default (no flow-class schemaType)."}}},
}

export const ReadOnly: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref(YAML_SAMPLE)} },
        template: "<div style=\"padding:24px;height:360px\"><ks-editor v-model=\"value\" lang=\"yaml\" :readOnly=\"true\" /></div>",
    }),
}

export const LightTheme: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref(PEBBLE_SAMPLE)} },
        template: "<div style=\"padding:24px;height:420px;background:#fff\"><ks-editor v-model=\"value\" lang=\"yaml\" theme=\"light\" schemaType=\"flow\" /></div>",
    }),
}

export const Plaintext: Story = {
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref("Plain text with {{ pebble }} that should NOT highlight (no schemaType).")} },
        template: "<div style=\"padding:24px;height:200px\"><ks-editor v-model=\"value\" lang=\"plaintext\" /></div>",
    }),
    parameters: {controls: {disable: true}, docs: {description: {story: "Plaintext (e.g. file preview, audit log content). Pebble highlight off by default — flow-only feature."}}},
}

export const WithPlaceholder: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref("")} },
        template: "<div style=\"padding:24px;height:200px\"><ks-editor v-model=\"value\" lang=\"yaml\" placeholder=\"Type your flow YAML here...\" /></div>",
    }),
}

export const WithLabel: Story = {
    parameters: {controls: {disable: true}},
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref(YAML_SAMPLE)} },
        template: "<div style=\"padding:24px;height:360px\"><ks-editor v-model=\"value\" lang=\"yaml\" label=\"Flow YAML\" /></div>",
    }),
}

type EditorHandle = {
    focus: () => void
    destroy: () => void
    highlightLinesRange: (range: {start: number; end: number}) => void
    clearLinesRangeHighlights: () => void
    addContentWidget: (widget: {id: string; position: {lineNumber: number; column: number}; height: number; right: string}) => Promise<void>
    removeContentWidget: (id: string) => void
    insertTextAtCursor: (text: string) => void
    monaco: unknown
    getEditor: () => {
        getValue?: () => string
        getOriginalEditor?: () => unknown
        setPosition?: (position: {lineNumber: number; column: number}) => void
        setSelection?: (range: {startLineNumber: number; startColumn: number; endLineNumber: number; endColumn: number}) => void
        createDecorationsCollection?: (decorations: {range: {startLineNumber: number; startColumn: number; endLineNumber: number; endColumn: number}; options: {isWholeLine: boolean; className: string; hoverMessage?: {value: string; supportThemeIcons?: boolean}}}[]) => unknown
        trigger?: (source: string, handlerId: string, payload: unknown) => void
    } | undefined
}

const handles: Record<string, EditorHandle | undefined> = {}

function handleStory(key: string, template: string, value = YAML_SAMPLE) {
    return () => ({
        components: {KsEditor},
        setup() {
            const editor = ref<EditorHandle>()
            watchEffect(() => { handles[key] = editor.value })
            return {value: ref(value), editor}
        },
        template,
    })
}

/**
 * Waits for a story's editor to mount. Monaco is loaded on demand, so a fixed
 * delay is not enough on a cold module cache.
 */
async function settled(key: string): Promise<void> {
    const deadline = Date.now() + 15000
    while (Date.now() < deadline) {
        await new Promise(resolve => setTimeout(resolve, 50))
        if (handles[key]?.getEditor() !== undefined) return
    }
    throw new Error(`the '${key}' editor did not mount within 15s`)
}

async function hoverOnLine(handle: EditorHandle, lineNumber: number, text: string): Promise<HTMLElement> {
    const editor = handle.getEditor()!
    handle.focus()
    editor.trigger?.("story", "editor.action.hideHover", {})
    editor.setPosition?.({lineNumber, column: 1})
    editor.trigger?.("story", "editor.action.showHover", {})

    return waitFor(() => {
        const hover = [...document.querySelectorAll<HTMLElement>(".monaco-resizable-hover")]
            .find(candidate => candidate.querySelector(".monaco-hover:not(.hidden) .rendered-markdown")?.textContent?.includes(text))
        expect(hover).toBeTruthy()
        return hover!
    })
}

async function settledHoverRow(hover: HTMLElement, text: string): Promise<{row: HTMLElement; copyButton: HTMLElement}> {
    let previous: HTMLElement | undefined
    const deadline = Date.now() + 5000
    while (Date.now() < deadline) {
        const row = [...hover.querySelectorAll<HTMLElement>(".hover-row")].find(candidate => candidate.textContent?.includes(text))
        const copyButton = row?.querySelector<HTMLElement>(".hover-copy-button") ?? undefined
        if (row && copyButton && copyButton === previous) return {row, copyButton}
        previous = copyButton
        await new Promise(resolve => setTimeout(resolve, 100))
    }
    throw new Error(`the hover kept re-rendering its '${text}' row for 5s`)
}

async function toleratingMonacoCancelledOnDispose(run: () => void): Promise<void> {
    const swallowCancelled = (event: PromiseRejectionEvent) => {
        const reason = event.reason as {name?: string} | undefined
        if ((reason?.name ?? String(event.reason)).includes("Canceled")) event.preventDefault()
    }
    window.addEventListener("unhandledrejection", swallowCancelled)
    try {
        run()
        await new Promise(resolve => setTimeout(resolve, 100))
    } finally {
        window.removeEventListener("unhandledrejection", swallowCancelled)
    }
}

export const ExposedApi: Story = {
    parameters: {controls: {disable: true}},
    render: handleStory("api", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async () => {
        await settled("api")
        const api = handles["api"]!

        for (const method of ["focus", "destroy", "highlightLinesRange", "clearLinesRangeHighlights", "addContentWidget", "removeContentWidget", "insertTextAtCursor", "getEditor"] as const) {
            if (typeof api[method] !== "function") throw new Error(`KsEditor no longer exposes ${method}`)
        }
        if (!api.monaco) throw new Error("KsEditor no longer exposes monaco")

        const editor = api.getEditor()
        if (!editor) throw new Error("getEditor() returned nothing after mount")
        if (editor.getValue?.() !== YAML_SAMPLE) throw new Error("the mounted editor does not hold the bound model value")
    },
}

export const HighlightsAndDestroy: Story = {
    parameters: {controls: {disable: true}},
    render: handleStory("lifecycle", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async () => {
        await settled("lifecycle")
        const api = handles["lifecycle"]!

        api.highlightLinesRange({start: 1, end: 2})
        api.clearLinesRangeHighlights()
        api.focus()

        await toleratingMonacoCancelledOnDispose(() => {
            api.destroy()
            api.destroy()
        })
        if (api.getEditor() !== undefined) throw new Error("getEditor() still resolves after destroy()")
    },
}

export const EmitsFocusEvent: Story = {
    render: () => ({
        components: {KsEditor},
        setup() {
            const value = ref(YAML_SAMPLE)
            const editor = ref<EditorHandle>()
            const focusCount = ref(0)
            watchEffect(() => { handles["focus-event"] = editor.value })
            return {value, editor, focusCount, onFocus: () => { focusCount.value++ }}
        },
        template: "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" @focus=\"onFocus\" /><span data-testid=\"focus-count\">{{ focusCount }}</span></div>",
    }),
    play: async ({canvasElement}) => {
        await settled("focus-event")
        handles["focus-event"]!.focus()
        await new Promise(resolve => setTimeout(resolve, 100))

        const count = canvasElement.querySelector("[data-testid='focus-count']")?.textContent
        if (count !== "1") throw new Error("KsEditor did not emit 'focus' when the editor gained focus")
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "The 'focus' event fires whenever the Monaco editor gains focus — consumers (e.g. the block editor's Inputs chip panel) use it to know which expression field to insert a clicked chip into."}}},
}

export const InsertTextAtCursor: Story = {
    render: handleStory("insert-at-cursor", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>", "id: hello-world\n"),
    play: async () => {
        await settled("insert-at-cursor")
        const api = handles["insert-at-cursor"]!
        const editor = api.getEditor()

        editor?.setPosition?.({lineNumber: 1, column: 1})
        api.insertTextAtCursor("{{ flow.id }} ")

        if (editor?.getValue?.() !== "{{ flow.id }} id: hello-world\n") {
            throw new Error("insertTextAtCursor did not insert the text at the cursor position")
        }
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "insertTextAtCursor() inserts arbitrary text at the current cursor position — used to insert an Inputs-panel chip into a focused expression field via click, mirroring the existing drag-and-drop insertion."}}},
}

export const InsertTextAtCursorReplacesSelection: Story = {
    render: handleStory("insert-replaces-selection", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>", "id: hello-world\n"),
    play: async () => {
        await settled("insert-replaces-selection")
        const api = handles["insert-replaces-selection"]!
        const editor = api.getEditor()

        editor?.setSelection?.({startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 3})
        api.insertTextAtCursor("{{ flow.id }}")

        if (editor?.getValue?.() !== "{{ flow.id }}: hello-world\n") {
            throw new Error("insertTextAtCursor did not replace the active selection")
        }
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "insertTextAtCursor() replaces an active selection instead of inserting at its collapsed position, matching the plain-field chip-insertion behavior (insertAtCaret)."}}},
}

export const DiffResolvesDiffEditor: Story = {
    parameters: {controls: {disable: true}},
    render: handleStory("diff", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" original=\"id: before\" lang=\"yaml\" /></div>"),
    play: async () => {
        await settled("diff")
        const editor = handles["diff"]!.getEditor()
        if (typeof editor?.getOriginalEditor !== "function") throw new Error("an original prop no longer resolves a diff editor")
    },
}

export const InstallsWindowHelpers: Story = {
    parameters: {controls: {disable: true}},
    render: handleStory("helpers", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async () => {
        await settled("helpers")
        const w = window as unknown as Record<string, unknown>
        for (const helper of ["pasteToEditor", "clearEditor", "acceptSuggestion", "nextSuggestion"]) {
            if (typeof w[helper] !== "function") throw new Error(`window.${helper} is no longer installed on mount`)
        }
    },
}

/** Height: `--ks-editor-height` and `--ks-editor-max-height` size the editor area, set on the editor or an ancestor */
export const Height: Story = {
    render: () => ({
        components: {KsEditor},
        setup() { return {value: ref("{\n  \"name\": \"kestra\"\n}")} },
        template: "<div style=\"padding:24px;width:480px;--ks-editor-height:3.125rem;--ks-editor-max-height:7.5rem\"><ks-editor v-model=\"value\" lang=\"json\" :inline=\"true\" :navbar=\"false\" /></div>",
    }),
    parameters: {controls: {disable: true}},
    async play({canvasElement}) {
        const container = canvasElement.querySelector<HTMLElement>(".editor-container")!
        await expect(getComputedStyle(container).height).toBe("50px")
        await expect(getComputedStyle(container).maxHeight).toBe("120px")
    },
}

export const RevalidatesFormItemOnEdit: Story = {
    render: () => ({
        components: {KsEditor, KsForm, KsFormItem, KsButton},
        setup() {
            const model = ref({reason: ""})
            const form = ref<{validate: (callback: (valid: boolean) => void) => void}>()
            const editor = ref<EditorHandle>()
            watchEffect(() => { handles["form-item"] = editor.value })
            const rules = {reason: [{required: true, message: "reason is required"}]}
            return {model, form, editor, rules, validate: () => form.value?.validate(() => {})}
        },
        template: `<div style="padding:24px;height:200px">
            <ks-form ref="form" :model="model" :rules="rules">
                <ks-form-item prop="reason" label="Reason">
                    <ks-editor ref="editor" v-model="model.reason" :inline="true" :navbar="false" lang="plaintext" />
                </ks-form-item>
            </ks-form>
            <ks-button data-test="validate" @click="validate">validate</ks-button>
        </div>`,
    }),
    play: async ({canvasElement}) => {
        await settled("form-item")
        canvasElement.querySelector<HTMLButtonElement>("[data-test='validate']")!.click()
        await waitFor(() => expect(canvasElement.textContent).toContain("reason is required"))

        handles["form-item"]!.insertTextAtCursor("because")
        await waitFor(() => expect(canvasElement.textContent).not.toContain("reason is required"))
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "An edit re-runs the enclosing KsFormItem's change rules, like the Element Plus inputs do, so a required error clears as soon as a value is typed."}}},
}

export const SelectionVisibleOnReadOnlyLine: Story = {
    render: handleStory("readonly-selection", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async ({canvasElement}) => {
        await settled("readonly-selection")
        const editor = handles["readonly-selection"]!.getEditor()!

        editor.createDecorationsCollection?.([{
            range: {startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1},
            options: {isWholeLine: true, className: "ks-readonly-yaml-line"},
        }])
        editor.setSelection?.({startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 16})

        const selection = await waitFor(() => {
            const element = canvasElement.querySelector<HTMLElement>(".view-overlays .selected-text")
            expect(element).toBeTruthy()
            expect(canvasElement.querySelector(".view-overlays .ks-readonly-yaml-line")).toBeTruthy()
            return element!
        })

        const box = selection.getBoundingClientRect()
        const stack = document.elementsFromPoint(box.left + box.width / 2, box.top + box.height / 2)
        const lockedLine = stack.findIndex(element => element.classList.contains("ks-readonly-yaml-line"))
        const selected = stack.findIndex(element => element.classList.contains("selected-text"))
        const editorBackground = stack.findIndex(element => element.classList.contains("monaco-editor-background"))

        await expect(selected).toBeGreaterThanOrEqual(0)
        await expect(lockedLine).toBeGreaterThan(selected)
        await expect(lockedLine).toBeLessThan(editorBackground)
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "A selection on a line locked by useReadOnlyYamlKeys paints above the locked-line background, so the id and namespace lines show their selection like any other line."}}},
}

export const CaretLineKeepsLockBackground: Story = {
    render: handleStory("readonly-caret", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async ({canvasElement}) => {
        await settled("readonly-caret")
        const editor = handles["readonly-caret"]!.getEditor()!

        editor.createDecorationsCollection?.([{
            range: {startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1},
            options: {isWholeLine: true, className: "ks-readonly-yaml-line"},
        }])
        editor.setPosition?.({lineNumber: 1, column: 3})

        const currentLine = await waitFor(() => {
            const element = canvasElement.querySelector<HTMLElement>(".view-overlays .current-line")
            expect(element).toBeTruthy()
            expect(canvasElement.querySelector(".view-overlays .ks-readonly-yaml-line")).toBeTruthy()
            return element!
        })

        const box = currentLine.getBoundingClientRect()
        const stack = document.elementsFromPoint(box.left + box.width / 2, box.top + box.height / 2)
        const lockedLine = stack.findIndex(element => element.classList.contains("ks-readonly-yaml-line"))
        const current = stack.findIndex(element => element.classList.contains("current-line"))

        await expect(current).toBeGreaterThanOrEqual(0)
        await expect(lockedLine).toBeGreaterThanOrEqual(0)
        await expect(lockedLine).toBeLessThan(current)
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "A caret parked on a line locked by useReadOnlyYamlKeys keeps the lock background visible: Monaco's current-line highlight sits beneath it."}}},
}

export const LockedLineHoverIsPlainNotice: Story = {
    render: handleStory("readonly-hover", "<div style=\"padding:24px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" /></div>"),
    play: async () => {
        await settled("readonly-hover")
        const handle = handles["readonly-hover"]!
        const editor = handle.getEditor()!
        const wholeLine = (lineNumber: number) => ({startLineNumber: lineNumber, startColumn: 1, endLineNumber: lineNumber, endColumn: 1})

        editor.createDecorationsCollection?.([
            {
                range: wholeLine(2),
                options: {
                    isWholeLine: true,
                    className: "ks-readonly-yaml-line",
                    hoverMessage: {value: "$(lock) `namespace` cannot be changed after a flow is created.", supportThemeIcons: true},
                },
            },
            {
                range: wholeLine(4),
                options: {isWholeLine: true, className: "highlight-lines", hoverMessage: {value: "An ordinary hover."}},
            },
            {
                range: wholeLine(6),
                options: {
                    isWholeLine: true,
                    className: "ks-readonly-yaml-line",
                    hoverMessage: {value: "$(lock) A locked notice sharing its hover.", supportThemeIcons: true},
                },
            },
            {
                range: wholeLine(6),
                options: {isWholeLine: true, className: "highlight-lines", hoverMessage: {value: "A second row sharing its hover."}},
            },
        ])

        const display = (element: Element) => getComputedStyle(element).display
        const visibleSashes = (hover: HTMLElement) => [...hover.querySelectorAll(":scope > .monaco-sash")].filter(sash => display(sash) !== "none")

        const ordinary = await hoverOnLine(handle, 4, "An ordinary hover.")
        const ordinaryRow = await settledHoverRow(ordinary, "An ordinary hover.")
        await expect(display(ordinaryRow.copyButton)).not.toBe("none")
        await expect(visibleSashes(ordinary).length).toBeGreaterThan(0)

        const locked = await hoverOnLine(handle, 2, "cannot be changed")
        const lockedRow = await settledHoverRow(locked, "cannot be changed")
        await expect(lockedRow.row.querySelector(".rendered-markdown .codicon-lock")).toBeTruthy()
        await expect(display(lockedRow.copyButton)).toBe("none")
        await expect(getComputedStyle(lockedRow.row).paddingRight).toBe("0px")
        await expect(visibleSashes(locked)).toHaveLength(0)

        const shared = await hoverOnLine(handle, 6, "sharing its hover")
        const sharedLockedRow = await settledHoverRow(shared, "A locked notice")
        const sharedSecondRow = await settledHoverRow(shared, "A second row")
        await expect(display(sharedLockedRow.copyButton)).toBe("none")
        await expect(display(sharedSecondRow.copyButton)).not.toBe("none")
        await expect(visibleSashes(shared).length).toBeGreaterThan(0)
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "The hover of a line locked by useReadOnlyYamlKeys opens with a lock icon and is a plain notice: no copy button, no room reserved for one, no resize handles. Any other hover keeps Monaco's copy button and handles, and so does a row that shares its hover with a locked notice."}}},
}

export const HoverButtonLabelIsNotClipped: Story = {
    render: handleStory("hover-label", `<div style="display:flex;padding:24px;height:300px">
        <div data-testid="editor-column" style="display:flex;flex-direction:column;width:12rem"><ks-editor ref="editor" v-model="value" lang="yaml" /></div>
        <div style="position:relative;z-index:10;flex:1">A neighbouring panel</div>
    </div>`),
    play: async ({canvasElement}) => {
        await settled("hover-label")
        const handle = handles["hover-label"]!
        const editor = handle.getEditor()!
        const message = "A hover wide enough to carry its copy button past the right edge of this narrow editor."

        editor.createDecorationsCollection?.([{
            range: {startLineNumber: 5, startColumn: 1, endLineNumber: 5, endColumn: 1},
            options: {isWholeLine: true, className: "highlight-lines", hoverMessage: {value: message}},
        }])

        const hover = await hoverOnLine(handle, 5, message)
        const {copyButton} = await settledHoverRow(hover, message)
        const editorBox = within(canvasElement).getByTestId("editor-column").getBoundingClientRect()
        await expect(copyButton.getBoundingClientRect().left).toBeGreaterThan(editorBox.right)

        copyButton.dispatchEvent(new MouseEvent("mouseover"))
        const label = await waitFor(() => {
            const found = document.querySelector<HTMLElement>(".workbench-hover-container")
            expect(found?.textContent).toBe("Copy")
            return found!
        }, {timeout: 5000})

        const box = label.getBoundingClientRect()
        await expect(box.left).toBeGreaterThan(editorBox.right)
        await expect(label.contains(document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2))).toBe(true)

        editor.trigger?.("story", "editor.action.hideHover", {})
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "The label of a button inside a hover, such as Copy, stays readable where the hover reaches past the editor: neither the editor's own bounds nor a neighbouring panel stacked above the editor hides it."}}},
}

export const RunGlyphs: Story = {
    render: () => ({
        components: {KsEditor},
        setup() {
            const runs = ref<string[]>([])
            const glyphs = [
                {id: "hello", line: 4, label: "Run task", mark: "reused", markLabel: "Outputs reused from execution 3fRt9BqL (FAILED)"},
                {id: "locked", line: 1, label: "Run task", disabled: true},
            ] satisfies KsEditorRunGlyph[]
            const onRun = ({id, shiftKey}: {id: string, shiftKey: boolean}) => runs.value.push(`${id}${shiftKey ? "+shift" : ""}`)
            return {value: ref(YAML_SAMPLE), glyphs, runs, onRun}
        },
        template: `<div style="padding:24px;height:300px">
            <ks-editor v-model="value" lang="yaml" :runGlyphs="glyphs" @run-glyph="onRun" />
            <span data-testid="runs">{{ runs.join(",") }}</span>
        </div>`,
    }),
    play: async ({canvasElement}) => {
        const buttons = await waitFor(() => {
            const found = [...canvasElement.querySelectorAll<HTMLButtonElement>("[data-test='ks-editor-run-glyph']")]
            expect(found).toHaveLength(2)
            return found
        }, {timeout: 15000})
        const [enabled, disabled] = buttons.sort((a, b) => Number(a.disabled) - Number(b.disabled))
        await expect(enabled).toHaveAccessibleName("Run task")
        await expect(enabled).toHaveAccessibleDescription(/Outputs reused from execution 3fRt9BqL \(FAILED\)/)
        await expect(disabled).toBeDisabled()

        enabled.click()
        enabled.dispatchEvent(new MouseEvent("click", {bubbles: true, shiftKey: true}))
        disabled.click()

        const runs = canvasElement.querySelector("[data-testid='runs']")!
        await waitFor(() => expect(runs.textContent).toBe("hello,hello+shift"))
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "`runGlyphs` puts a run button in the glyph margin on each given line; a click emits `run-glyph` with the glyph id and whether Shift was held. `markLabel` describes how the line last ran, in the button's tooltip. Leaving the prop undefined hides the glyph margin."}}},
}

const REUSED_LABEL = "Reused from 3fRt9BqL"
const RAN_LABEL = "Ran"
const FAILED_LABEL = "Failed"
const RUNNING_LABEL = "Running"
const SKIPPED_LABEL = "Skipped"

export const RunGlyphMarks: Story = {
    render: () => ({
        components: {KsEditor},
        setup() {
            const {isDark} = useTheme()
            const glyphs = [
                {id: "extract", line: 4, label: "Run task", mark: "reused", markLabel: REUSED_LABEL},
                {id: "transform", line: 7, label: "Run task", mark: "ran", markLabel: RAN_LABEL},
                {id: "checks", line: 11, label: "Run task", mark: "failed", markLabel: FAILED_LABEL},
                {id: "load", line: 15, label: "Run task", mark: "skipped", markLabel: SKIPPED_LABEL},
                {id: "alert", line: 19, label: "Run task"},
                {id: "report", line: 22, label: "Run task", mark: "running", markLabel: RUNNING_LABEL},
            ] satisfies KsEditorRunGlyph[]
            return {value: ref(RUN_MARKS_SAMPLE), glyphs, isDark}
        },
        template: `<div style="padding:24px;height:560px">
            <ks-editor v-model="value" lang="yaml" :theme="isDark ? 'dark' : 'light'" :runGlyphs="glyphs" />
        </div>`,
    }),
    play: async ({canvasElement}) => {
        const linesEndingWith = (label: string) => [...canvasElement.querySelectorAll(".view-line")]
            .map(line => (line.textContent ?? "").replaceAll("\u00a0", " "))
            .filter(text => text.endsWith(label))
            .map(text => text.slice(0, -label.length).trim())
        await waitFor(() => expect(linesEndingWith(REUSED_LABEL)).toEqual(["- id: extract"]), {timeout: 15000})
        await expect(linesEndingWith(RAN_LABEL)).toEqual(["- id: transform"])
        await expect(linesEndingWith(FAILED_LABEL)).toEqual(["- id: checks"])
        await expect(linesEndingWith(SKIPPED_LABEL)).toEqual(["- id: load"])
        await expect(linesEndingWith(RUNNING_LABEL)).toEqual(["- id: report"])
        await expect(canvasElement.querySelectorAll("[data-test='ks-editor-run-glyph-mark']")).toHaveLength(4)

        const margin = canvasElement.querySelector(".glyph-margin")!.getBoundingClientRect()
        const numbers = [...canvasElement.querySelectorAll(".line-numbers")]
        for (const glyph of canvasElement.querySelectorAll("[data-test='ks-editor-run-glyph']")) {
            const badge = (glyph.querySelector("[data-test='ks-editor-run-glyph-mark']") ?? glyph.firstElementChild)!.getBoundingClientRect()
            const number = numbers.find(line => Math.abs(line.getBoundingClientRect().top - badge.top) < 1)!
            const digits = document.createRange()
            digits.selectNodeContents(number)
            const digitWidth = digits.getBoundingClientRect().width / (number.textContent ?? "").trim().length
            await expect(badge.left - margin.left).toBeCloseTo(4, 0)
            await expect(badge.right).toBeLessThanOrEqual(number.getBoundingClientRect().right - 3 * digitWidth)
        }
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "A glyph with a `mark` has its `markLabel` written after the code of its line, in the tone of the mark, and its run button shows that state: a reused, failed, skipped or running task gets its own icon and tint, a task that ran or never did keeps the play button. The badge is inset from the editor's edge and leaves room for a three-digit line number."}}},
}

const RUN_SAMPLE = `id: orders
namespace: company.team
tasks:
  - id: extract
    type: io.kestra.plugin.core.log.Log
    message: Extracting orders
  - id: approve
    type: io.kestra.plugin.core.flow.Pause
  - id: load
    type: io.kestra.plugin.core.log.Log
    message: Loading orders
`

export const RunLines: Story = {
    render: () => ({
        components: {KsEditor, KsButton},
        setup() {
            const lines = ref<KsEditorRunLines[]>([
                {start: 4, end: 6, status: "running"},
                {start: 7, end: 8, status: "paused"},
                {start: 9, end: 11, status: "breakpoint"},
            ])
            return {value: ref(RUN_SAMPLE), lines, end: () => { lines.value = [] }}
        },
        template: `<div style="padding:24px;height:300px">
            <ks-editor v-model="value" lang="yaml" :runLines="lines" />
            <ks-button data-test="end-run" @click="end">End the run</ks-button>
        </div>`,
    }),
    play: async ({canvasElement}) => {
        const tinted = (status: KsEditorRunLines["status"]) =>
            [...canvasElement.querySelectorAll<HTMLElement>(`.view-overlays .ks-editor-run-lines-${status}`)]

        await waitFor(() => expect(tinted("running")).toHaveLength(3), {timeout: 15000})
        await expect(tinted("paused")).toHaveLength(2)
        await expect(tinted("breakpoint")).toHaveLength(3)

        const tint = (status: KsEditorRunLines["status"]) => getComputedStyle(tinted(status)[0]).backgroundColor
        for (const status of ["running", "paused", "breakpoint"] as const) {
            await expect(tint(status)).not.toBe("rgba(0, 0, 0, 0)")
        }
        await expect(tint("paused")).not.toBe(tint("running"))

        canvasElement.querySelector<HTMLButtonElement>("[data-test='end-run']")!.click()
        await waitFor(() => expect(canvasElement.querySelector("[class*='ks-editor-run-lines']")).toBeNull())
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "`runLines` tints every line of what a run is on with the colour of its status, the one the Gantt gives that task: `running`, `breakpoint` for a task the run stopped before, `paused` for a task that paused it. An empty or undefined list clears the tint. Colour is the only thing it adds, so say the same in words nearby, as the Playground does on the task's run glyph."}}},
}

type FindWidgetEditor = {trigger: (source: string, handlerId: string, payload: unknown) => void}

async function hoverFindWidgetControl(canvasElement: HTMLElement, selector: string, label: string): Promise<{control: HTMLElement, tooltip: HTMLElement}> {
    const control = await waitFor(() => {
        const found = canvasElement.querySelector<HTMLElement>(`.find-widget.visible ${selector}`)
        expect(found).toBeTruthy()
        return found!
    }, {timeout: 5000})
    control.dispatchEvent(new MouseEvent("mouseover"))
    const tooltip = await waitFor(() => {
        const found = [...document.querySelectorAll<HTMLElement>(".workbench-hover-container")]
            .find(candidate => candidate.textContent?.startsWith(label))
        expect(found).toBeTruthy()
        return found!
    }, {timeout: 5000})
    return {control, tooltip}
}

async function openFindWidget(canvasElement: HTMLElement, key: string) {
    await settled(key)
    const handle = handles[key]!
    handle.focus()
    ;(handle.getEditor() as unknown as FindWidgetEditor).trigger("story", "actions.find", {})

    let previousTop: number | undefined
    await waitFor(() => {
        const widget = canvasElement.querySelector(".find-widget.visible")
        expect(widget).toBeTruthy()
        const top = widget!.getBoundingClientRect().top
        const isStable = top === previousTop
        previousTop = top
        expect(isStable).toBe(true)
    }, {interval: 100, timeout: 5000})
}

const findWidgetTemplate = "<div style=\"margin:120px 0 0 240px;width:600px;height:300px\"><ks-editor ref=\"editor\" v-model=\"value\" lang=\"yaml\" :navbar=\"false\" /></div>"

export const FindWidgetTooltipIsNotClipped: Story = {
    render: handleStory("find-widget-clipping", findWidgetTemplate),
    play: async ({canvasElement}) => {
        await openFindWidget(canvasElement, "find-widget-clipping")

        const {tooltip} = await hoverFindWidgetControl(canvasElement, ".codicon-case-sensitive", "Match Case")

        await waitFor(() => {
            const box = tooltip.getBoundingClientRect()
            const insetCorners = [[box.left + 1, box.top + 1], [box.right - 1, box.top + 1], [box.left + 1, box.bottom - 1], [box.right - 1, box.bottom - 1]]
            for (const [x, y] of insetCorners) {
                expect(tooltip.contains(document.elementFromPoint(x!, y!))).toBe(true)
            }
        })
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "A tooltip on the find widget is drawn whole instead of being clipped by the editor's edge."}}},
}

export const FindWidgetCloseTooltipLeavesButtonReachable: Story = {
    render: handleStory("find-widget-close", findWidgetTemplate),
    play: async ({canvasElement}) => {
        await openFindWidget(canvasElement, "find-widget-close")

        const {control} = await hoverFindWidgetControl(canvasElement, ".codicon-widget-close", "Close")

        await waitFor(() => {
            const box = control.getBoundingClientRect()
            const topmost = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2)
            expect(control.contains(topmost)).toBe(true)
        })
    },
    parameters: {controls: {disable: true}, docs: {description: {story: "The tooltip of the find widget's Close button does not cover the button it describes."}}},
}
