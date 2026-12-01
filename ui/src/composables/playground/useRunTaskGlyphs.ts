import {computed, onBeforeUnmount, watch, type Ref} from "vue"
import {useI18n} from "vue-i18n"
import type * as monaco from "monaco-editor/editor/editor.api"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {usePlaygroundStore} from "../../stores/playground"
import {useExecutionsStore} from "../../stores/executions"
import {taskMarks, TaskMark} from "../../stores/playgroundReuse"

export const RUN_TASK_GLYPH_CLASS = "run-task-glyph"
export const TASK_MARK_CLASS = "playground-task-mark"

interface RunTaskGlyphsOptions {
    editor: Ref<monaco.editor.IStandaloneCodeEditor | undefined>
    monaco: () => typeof monaco | undefined
    enabled: Ref<boolean>
    source: Ref<string>
}

export default function useRunTaskGlyphs({editor, monaco: getMonaco, enabled, source}: RunTaskGlyphsOptions) {
    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()
    const executionsStore = useExecutionsStore()

    const taskIdByStartLine = computed(() => {
        if (!enabled.value || !playgroundStore.available) return new Map<number, string>()
        const lines = YAML_UTILS.getTasksLines(source.value)
        return new Map(Object.entries(lines).map(([taskId, {start}]) => [start, taskId]))
    })

    /** How each task got its result in the latest playground run, shown beside the task in the gutter. */
    const marks = computed(() => {
        const latest = playgroundStore.latestExecution
        return taskMarks(latest, executionsStore.reusedTaskRunIdsOf(latest?.id))
    })

    function markHover(mark: TaskMark | undefined): string | undefined {
        if (mark === TaskMark.RAN) return t("playground.reuse.mark_ran")
        if (mark !== TaskMark.REUSED) return undefined
        const reusedFrom = executionsStore.reusedTaskRunSourceOf(playgroundStore.latestExecution?.id)
        return reusedFrom ? t("playground.reuse.outputs_reused_from", reusedFrom) : t("reused_task_run.label")
    }

    let decorations: monaco.editor.IEditorDecorationsCollection | undefined
    let mouseDown: monaco.IDisposable | undefined

    function render() {
        const className = playgroundStore.readyToStart ? RUN_TASK_GLYPH_CLASS : `${RUN_TASK_GLYPH_CLASS} is-disabled`
        decorations?.set([...taskIdByStartLine.value].map(([line, taskId]) => {
            const mark = marks.value.get(taskId)
            const hover = markHover(mark)
            return {
                range: {startLineNumber: line, startColumn: 1, endLineNumber: line, endColumn: 1},
                options: {
                    glyphMarginClassName: className,
                    glyphMarginHoverMessage: {value: hover ? `${hover}\n\n${t("playground.run_task_glyph")}` : t("playground.run_task_glyph")},
                    linesDecorationsClassName: mark ? `${TASK_MARK_CLASS} is-${mark}` : undefined,
                },
            }
        }))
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

        instance.updateOptions({glyphMargin: true})
        decorations = instance.createDecorationsCollection()
        mouseDown = instance.onMouseDown((event) => {
            if (event.target.type !== m.editor.MouseTargetType.GUTTER_GLYPH_MARGIN) return
            const taskId = taskIdByStartLine.value.get(event.target.position?.lineNumber ?? -1)
            if (taskId) playgroundStore.runUntilTask(taskId, event.event.shiftKey)
        })
        render()
    }, {immediate: true})

    watch([taskIdByStartLine, () => playgroundStore.readyToStart, marks], render)

    onBeforeUnmount(detach)
}
