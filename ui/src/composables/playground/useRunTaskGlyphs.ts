import {computed, onBeforeUnmount, watch, type Ref} from "vue"
import {useI18n} from "vue-i18n"
import type * as monaco from "monaco-editor/editor/editor.api"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {usePlaygroundStore} from "../../stores/playground"

export const RUN_TASK_GLYPH_CLASS = "run-task-glyph"

interface RunTaskGlyphsOptions {
    editor: Ref<monaco.editor.IStandaloneCodeEditor | undefined>
    monaco: () => typeof monaco | undefined
    enabled: Ref<boolean>
    source: Ref<string>
}

export default function useRunTaskGlyphs({editor, monaco: getMonaco, enabled, source}: RunTaskGlyphsOptions) {
    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()

    const active = computed(() => enabled.value && playgroundStore.available)

    const taskIdByStartLine = computed(() => {
        if (!active.value) return new Map<number, string>()
        const lines = YAML_UTILS.getTasksLines(source.value)
        return new Map(Object.entries(lines).map(([taskId, {start}]) => [start, taskId]))
    })

    let decorations: monaco.editor.IEditorDecorationsCollection | undefined
    let mouseDown: monaco.IDisposable | undefined

    function render() {
        editor.value?.updateOptions({glyphMargin: active.value})
        const className = playgroundStore.readyToStart ? RUN_TASK_GLYPH_CLASS : `${RUN_TASK_GLYPH_CLASS} is-disabled`
        decorations?.set([...taskIdByStartLine.value.keys()].map(line => ({
            range: {startLineNumber: line, startColumn: 1, endLineNumber: line, endColumn: 1},
            options: {
                glyphMarginClassName: className,
                glyphMarginHoverMessage: {value: t("playground.run_task_glyph")},
            },
        })))
    }

    function detach() {
        decorations?.clear()
        mouseDown?.dispose()
        decorations = undefined
        mouseDown = undefined
    }

    watch(editor, (instance) => {
        detach()
        const m = getMonaco()
        if (!instance || !m) return

        decorations = instance.createDecorationsCollection()
        mouseDown = instance.onMouseDown((event) => {
            if (event.target.type !== m.editor.MouseTargetType.GUTTER_GLYPH_MARGIN) return
            const taskId = taskIdByStartLine.value.get(event.target.position?.lineNumber ?? -1)
            if (taskId) playgroundStore.runUntilTask(taskId, event.event.shiftKey)
        })
        render()
    }, {immediate: true})

    watch([taskIdByStartLine, () => playgroundStore.readyToStart], render)

    onBeforeUnmount(detach)
}
