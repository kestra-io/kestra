import {computed, type Ref} from "vue"
import {useI18n} from "vue-i18n"
import type {KsEditorRunGlyph, KsEditorRunLines} from "@kestra-io/design-system"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {usePlaygroundStore} from "../../stores/playground"
import {useExecutionsStore} from "../../stores/executions"
import {RunPosition, runPositions, taskMarks, TaskMark} from "../../stores/playgroundReuse"

export default function useRunTaskGlyphs(enabled: Ref<boolean>, source: Ref<string>) {
    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()
    const executionsStore = useExecutionsStore()

    /** How each task got its result in the latest playground run, shown beside its run button. */
    const marks = computed(() => {
        const latest = playgroundStore.latestExecution
        return taskMarks(latest, executionsStore.reusedTaskRunIdsOf(latest?.id))
    })

    function markLabel(mark: TaskMark | undefined): string | undefined {
        if (mark === TaskMark.RAN) return t("playground.reuse.mark_ran")
        if (mark === TaskMark.FAILED) return t("playground.reuse.mark_failed")
        if (mark === TaskMark.RUNNING) return t("playground.reuse.mark_running")
        if (mark === TaskMark.SKIPPED) return t("playground.reuse.mark_skipped")
        if (mark !== TaskMark.REUSED) return undefined
        const reusedFrom = executionsStore.reusedTaskRunSourceOf(playgroundStore.latestExecution?.id)
        return reusedFrom ? t("playground.reuse.mark_reused", {id: reusedFrom.id.slice(0, 8)}) : t("reused_task_run.label")
    }

    const tasksLines = computed(() => enabled.value && playgroundStore.available
        ? YAML_UTILS.getTasksLines(source.value)
        : undefined)

    /** Where the latest playground run is, and the labels after the code, only while the Playground tab is open, even behind another tab. */
    const positions = computed(() => runPositions(playgroundStore.panelOpen ? playgroundStore.latestExecution : undefined))

    const runGlyphs = computed<KsEditorRunGlyph[] | undefined>(() => {
        if (!tasksLines.value) return undefined
        return Object.entries(tasksLines.value).map(([taskId, {start}]) => {
            const mark = marks.value.get(taskId)
            const position = positions.value.get(taskId)
            return {
                id: taskId,
                line: start,
                label: t("playground.run_task_glyph"),
                disabled: !playgroundStore.readyToStart,
                mark,
                markLabel: !playgroundStore.panelOpen ? undefined
                    : position && RunPosition.RUNNING !== position ? t(`playground.run_position.${position}`) : markLabel(mark),
            }
        })
    })

    const runLines = computed<KsEditorRunLines[] | undefined>(() => {
        if (!positions.value.size || !tasksLines.value) return undefined
        return Object.entries(tasksLines.value).flatMap(([taskId, lines]) => {
            const status = positions.value.get(taskId)
            return status ? [{...lines, status}] : []
        })
    })

    function onRunGlyph({id, shiftKey}: {id: string, shiftKey: boolean}) {
        playgroundStore.runUntilTask(id, shiftKey)
    }

    return {runGlyphs, runLines, onRunGlyph}
}
