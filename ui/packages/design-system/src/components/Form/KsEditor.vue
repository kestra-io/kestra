<template>
    <div class="ks-editor edit-flow-editor">
        <nav v-if="!isDiff && navbar" class="top-nav">
            <slot name="nav">
                <div class="top-nav-actions">
                    <KsButtonGroup>
                        <KsButton
                            data-test="ks-editor-auto-fold"
                            :tooltip="$t('Fold content lines')"
                            :icon="icon.UnfoldLessHorizontal"
                            @click="autoFold(true)"
                            size="small"
                        />
                        <KsButton
                            data-test="ks-editor-unfold-all"
                            :tooltip="$t('Unfold content lines')"
                            :icon="icon.UnfoldMoreHorizontal"
                            @click="unfoldAll"
                            size="small"
                        />
                    </KsButtonGroup>
                    <slot name="extends-navbar" />
                </div>
            </slot>
        </nav>
        <div class="editor-absolute-container">
            <slot name="absolute" />
        </div>
        <span v-if="label" class="label">{{ label }}</span>
        <div
            class="editor-container"
            ref="container"
            :class="[containerClass, {'has-label': label}]"
            :style="containerStyle"
        >
            <div ref="editorContainer" class="editor-wrapper">
                <div>
                    <div
                        data-testid="monaco-editor"
                        class="ks-monaco-editor"
                        ref="editorRef"
                        @dragover.prevent
                        @drop.prevent="onDrop"
                    />
                    <div ref="datePickerWrapper" v-show="datePickerShown">
                        <KsDatePicker
                            data-test="ks-editor-selected-date"
                            ref="datePicker"
                            type="datetime"
                            v-model="selectedDate"
                            :teleported="false"
                            :defaultValue="nowMoment.toDate()"
                            @change="datePickerCallback"
                            @keydown.esc.prevent="editorResolved?.focus()"
                            @keydown.enter.prevent="datePickerCallback"
                            :clearable="false"
                        />
                    </div>
                    <textarea
                        data-testid="monaco-editor-hidden-synced-textarea"
                        style="height: 0; width: 0; opacity: 0;"
                        v-model="textAreaValue"
                    />
                </div>
                <div
                    data-test="ks-editor-placeholder-click"
                    v-show="showPlaceholder"
                    class="placeholder"
                    @click="onPlaceholderClick"
                >
                    {{ placeholder }}
                </div>
                <div class="bottom-right">
                    <slot name="buttons" />
                </div>
                <div class="editor-footer-row">
                    <slot name="footer-row" />
                </div>
            </div>
        </div>

        <Teleport v-if="showWidgetContent" to=".editor-content-widget-content">
            <slot name="widget-content" />
        </Teleport>
    </div>
</template>

<script setup lang="ts">
    import type {NativeAttributes} from "../../utils/nativeAttributes"
    import {ref, watch, type HTMLAttributes} from "vue"
    import {useFormItem} from "element-plus"
    import KsDatePicker from "./KsDatePicker.vue"
    import KsButton from "../Basic/KsButton/KsButton.vue"
    import KsButtonGroup from "../Basic/KsButton/KsButtonGroup.vue"
    import * as monaco from "monaco-editor/editor/editor.api"
    import {useKsEditor} from "../../composables/useKsEditor"
    import type {KsEditorExposes, KsEditorProps} from "../../utils/editorTypes"

    defineOptions({name: "KsEditor"})

    const props = withDefaults(defineProps<KsEditorProps & /* @vue-ignore */ Omit<NativeAttributes<HTMLAttributes>, keyof KsEditorProps>>(), {
        modelValue: "",
        original: undefined,
        lang: undefined,
        path: "",
        schemaType: undefined,
        theme: "dark",
        placeholder: "",
        label: undefined,
        readOnly: false,
        inline: false,
        navbar: true,
        configureLanguage: undefined,
        loadTaskIcon: undefined,
        options: undefined,
        runGlyphs: undefined,
        runLines: undefined,
    })

    const emit = defineEmits<{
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
    }>()

    const editorRef = ref<HTMLDivElement | null>(null)
    const container = ref<HTMLDivElement>()
    const datePickerWrapper = ref<HTMLElement>()
    const datePicker = ref()

    const {
        icon,
        containerClass,
        containerStyle,
        showPlaceholder,
        textAreaValue,
        showWidgetContent,
        isDiff,
        editorResolved,
        selectedDate,
        datePickerShown,
        nowMoment,
        datePickerCallback,
        autoFold,
        unfoldAll,
        onPlaceholderClick,
        onDrop,
        focus,
        destroy,
        highlightLinesRange,
        clearLinesRangeHighlights,
        addContentWidget,
        removeContentWidget,
        insertTextAtCursor,
        getEditor,
    } = useKsEditor(props, emit, {editorRef, container, datePickerWrapper, datePicker})

    const {formItem} = useFormItem()
    watch(() => props.modelValue, () => formItem?.validate("change").catch(() => {}))

    defineExpose<KsEditorExposes>({
        focus,
        destroy,
        highlightLinesRange,
        clearLinesRangeHighlights,
        addContentWidget,
        removeContentWidget,
        insertTextAtCursor,
        monaco,
        getEditor,
    })
</script>

<style>
    .highlight-lines {
        background-color: color-mix(in srgb, var(--ks-status-info) 20%, transparent);
    }

    .ks-editor-run-lines-running {
        background-color: color-mix(in srgb, var(--ks-status-running) 12%, transparent);
    }

    .ks-editor-run-lines-breakpoint {
        background-color: color-mix(in srgb, var(--ks-status-breakpoint) 12%, transparent);
    }

    .ks-editor-run-lines-paused {
        background-color: color-mix(in srgb, var(--ks-status-paused) 12%, transparent);
    }

    /* Lines a consumer has locked via useReadOnlyYamlKeys. Styled here because the
       selector reaches into Monaco's own DOM, which a scoped feature style cannot. */

    .ks-readonly-yaml-line {
        background-color: var(--ks-bg-inactive);
        z-index: -1;
    }

    .monaco-editor .view-overlays .current-line {
        z-index: -2;
    }

    .monaco-editor .monaco-resizable-hover:has(.hover-row:only-child .rendered-markdown .codicon-lock) > .monaco-sash {
        display: none;
    }

    .monaco-editor .monaco-hover .hover-row.hover-row-with-copy:has(.rendered-markdown .codicon-lock) {
        padding-right: 0;
    }

    .monaco-editor .monaco-hover .hover-row:has(.rendered-markdown .codicon-lock) > .hover-copy-button {
        display: none;
    }

    /* The run marks of useEditorRunGlyphs, unscoped because Monaco writes them inside its own lines. */

    .ks-editor .monaco-editor .ks-editor-run-mark {
        margin-inline-start: var(--ks-spacing-6);
        font-family: var(--ks-font-family-sans);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
        padding: 0 var(--ks-spacing-2);
        border-radius: var(--ks-radius-xs);
        background: var(--ks-bg-tag);
    }

    .ks-editor .monaco-editor .ks-editor-run-mark-ran {
        color: var(--ks-text-success);
        background: var(--ks-bg-success);
    }

    .ks-editor .monaco-editor .ks-editor-run-mark-failed {
        color: var(--ks-text-error);
        background: var(--ks-bg-error);
    }

    .ks-editor .monaco-editor .ks-editor-run-mark-running {
        color: var(--ks-status-running);
        background: color-mix(in srgb, var(--ks-status-running) 12%, transparent);
    }

    .editor-content-widget-content {
        display: flex;
        align-items: center;
        justify-content: center;

        & .kel-button-group {
            display: inline-flex;
        }
    }

    :not(.namespace-defaults, .kel-drawer__body) > .ks-editor {
        flex-direction: column;
        height: 100%;
        z-index: calc(var(--ks-z-dropdown) + 1);
    }

    :not(.blueprint-container) .ks-editor {
        z-index: 1;
    }

    .ks-editor:has(.context-view > .workbench-hover-container) {
        z-index: auto;
    }

    .ks-editor .context-view:has(> .workbench-hover-container) {
        position: fixed !important;
    }

    /* Monaco 0.57+ mounts the context menu outside the elements that declare its theme variables (microsoft/monaco-editor#5511). */
    .ks-editor .shadow-root-host {
        --vscode-menu-background: var(--ks-bg-elevated);
        --vscode-menu-foreground: var(--ks-text-primary);
        --vscode-menu-border: var(--ks-border-default);
        --vscode-menu-separatorBackground: var(--ks-border-default);
        --vscode-list-hoverBackground: var(--ks-bg-hover-elevated);
        --vscode-list-hoverForeground: var(--ks-text-primary);
        --vscode-strokeThickness: 1px;
        --vscode-disabledForeground: var(--ks-text-inactive);
        --vscode-widget-shadow: var(--ks-shadow-elevated);
    }

    .kel-form .ks-editor {
        display: flex;
        width: 100%;
    }

    .ks-editor {
        display: flex;
        overflow: hidden;

        & .top-nav {
            background-color: var(--ks-bg-surface);
            padding: 0.5rem;
            border-radius: var(--kel-border-radius-round);
            border-bottom-left-radius: 0;
            border-bottom-right-radius: 0;
        }

        & .editor-absolute-container {
            position: absolute;
            top: 8px;
            right: var(--ks-font-size-lg);
            z-index: 10;
            color: var(--ks-text-secondary);
            cursor: pointer;
        }

        & .editor-absolute-container > * {
            pointer-events: auto;
        }

        & .editor-container {
            display: flex;
            flex-grow: 1;
            height: var(--ks-editor-height, auto);
            max-height: var(--ks-editor-max-height, none);

            &:not(.single-line) .editor-wrapper {
                padding-bottom: 4rem;
            }

            &.single-line {
                min-height: var(--kel-component-size);
                padding: 7px 11px;
                background-color: var(--ks-bg-input);
                border-radius: var(--kel-input-border-radius, var(--kel-border-radius-base));
                transition: var(--kel-transition-box-shadow);
                box-shadow: 0 0 0 1px var(--ks-editor-single-line-border-color, var(--ks-border-default)) inset;

                &.custom-dark-vs-theme {
                    background-color: var(--ks-bg-input);
                }
            }

            & .placeholder {
                position: absolute;
                top: var(--ks-editor-placeholder-top, -3px);
                overflow: hidden;
                padding-left: inherit;
                padding-right: inherit;
                cursor: text;
                user-select: none;
                color: var(--ks-placeholder-color);
            }

            & .editor-wrapper {
                min-width: 75%;
                width: 100%;

                & .monaco-hover-content {
                    & h4 {
                        font-size: var(--ks-font-size-base);
                        font-weight: bold;
                        line-height: var(--ks-line-height-base);
                    }

                    & p {
                        margin-bottom: 0.5rem;

                        &:last-child {
                            display: none;
                        }
                    }

                    & *:nth-last-child(2n) {
                        margin-bottom: 0;
                    }
                }
            }

            & .bottom-right {
                bottom: 0px;
                right: 0px;

                & ul {
                    display: flex;
                    list-style: none;
                    padding: 0;
                    margin: 0;
                }
            }

            & .editor-footer-row {
                position: absolute;
                left: 0;
                right: 0;
                bottom: 0;
                z-index: 1100;
                pointer-events: none;
                display: flex;
                justify-content: center;

                & > * {
                    pointer-events: auto;
                    width: 100%;
                }
            }
        }
    }

    .custom-dark-vs-theme {
        & .monaco-editor,
        & .monaco-editor-background {
            outline: none;
            background-color: var(--code-background, var(--ks-bg-input));
            --vscode-editor-background: var(--code-background, var(--ks-bg-input));
            --vscode-breadcrumb-background: var(--code-background, var(--ks-bg-input));
            --vscode-editorGutter-background: var(--code-background, var(--ks-bg-input));
            --vscode-editorStickyScrollGutter-background: var(--code-background, var(--ks-bg-input));
            --vscode-editorStickyScroll-background: var(--code-background, var(--ks-bg-input));
        }

        & .monaco-editor .margin {
            background-color: var(--code-background, var(--ks-bg-input));
            --vscode-editorGutter-background: var(--code-background, var(--ks-bg-input));
            --vscode-editorLineNumber-activeForeground: var(--ks-text-secondary);
            --vscode-editorLineNumber-foreground: var(--ks-text-secondary);
            --vscode-editorLineNumber-rangeHighlightBackground: var(--ks-text-secondary);
        }
    }

    .highlight-text {
        cursor: pointer;
        font-weight: 700;
        box-shadow: 0 19px 44px var(--ks-shadow-elevated);

        html.dark & {
            background-color: color-mix(in srgb, var(--ks-text-primary) 20%, transparent);
        }
    }

    .highlight-pebble-pebble {
        color: var(--code-pebble) !important;
    }

    .highlight-pebble-pebbleVariable {
        color: var(--code-pebbleVariable) !important;
    }

    .highlight-pebble-keyword {
        color: var(--code-keyword) !important;
    }

    .highlight-pebble-constant {
        color: var(--code-constant) !important;
    }

    .highlight-pebble-string {
        color: var(--code-string) !important;
    }

    .highlight-pebble-number {
        color: var(--code-number) !important;
    }

    .highlight-pebble-function {
        color: var(--code-function) !important;
    }

    .highlight-pebble-operator {
        color: var(--code-operator) !important;
    }

    .highlight-pebble-punctuation {
        color: var(--code-punctuation) !important;
    }

    .disable-text {
        color: var(--ks-text-inactive) !important;
    }

    .monaco-editor .codelens-decoration > a:hover,
    .monaco-editor .codelens-decoration > a:hover .codicon {
        color: var(--ks-text-link) !important;
    }

    .ks-monaco-editor {
        position: absolute;
        width: 100%;
        height: 100%;
        outline: none;
        overflow-x: var(--ks-editor-overflow-x, visible);
    }

    .main-editor > #flowFileEditorTab .monaco-editor {
        padding: 1rem 0 0 1rem;
    }

    .custom-dark-vs-theme .ks-monaco-editor .sticky-widget {
        background-color: var(--code-background, var(--ks-bg-input));
    }

    .monaco-editor {
        & .monaco-scrollable-element {
            & > .scrollbar {
                & .slider {
                    width: 13px !important;
                    background: var(--ks-border-default) !important;
                    border-radius: 8px !important;
                    border: 4px solid var(--ks-bg-base) !important;
                }
            }

            & .monaco-list-row[aria-label^="_DATE_PICKER_"] {
                display: none;
            }
        }
    }

    .kestra-icon-wrapper {
        display: flex;
        align-items: center;
        margin-right: var(--ks-spacing-1);
        flex-shrink: 0;
        width: 1em;
        height: 1em;
    }
</style>

<style scoped>
    .top-nav-actions {
        white-space: nowrap;
    }

    .editor-absolute-container {
        pointer-events: none;
    }

    .editor-container.has-label {
        margin-bottom: var(--ks-spacing-2);
    }

    .editor-wrapper {
        position: relative;
    }

    .bottom-right {
        position: absolute;
    }
</style>
