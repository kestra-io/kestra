import {computed, type Ref} from "vue"
import {useI18n} from "vue-i18n"
import type {KsEditorRunGlyph} from "@kestra-io/design-system"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {usePlaygroundStore} from "../../stores/playground"
import {useExecutionsStore} from "../../stores/executions"
import {taskMarks, TaskMark} from "../../stores/playgroundReuse"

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
        if (mark !== TaskMark.REUSED) return undefined
        const reusedFrom = executionsStore.reusedTaskRunSourceOf(playgroundStore.latestExecution?.id)
        return reusedFrom ? t("playground.reuse.mark_reused", {id: reusedFrom.id.slice(0, 8)}) : t("reused_task_run.label")
    }

    const runGlyphs = computed<KsEditorRunGlyph[] | undefined>(() => {
        if (!enabled.value || !playgroundStore.available) return undefined
        return Object.entries(YAML_UTILS.getTasksLines(source.value)).map(([taskId, {start}]) => {
            const mark = marks.value.get(taskId)
            return {
                id: taskId,
                line: start,
                label: t("playground.run_task_glyph"),
                disabled: !playgroundStore.readyToStart,
                mark,
                markLabel: markLabel(mark),
            }
        })
    })

    function onRunGlyph({id, shiftKey}: {id: string, shiftKey: boolean}) {
        playgroundStore.runUntilTask(id, shiftKey)
    }

    return {runGlyphs, onRunGlyph}
}
