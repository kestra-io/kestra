import {computed, type Ref} from "vue"
import {useI18n} from "vue-i18n"
import type {KsEditorRunGlyph} from "@kestra-io/design-system"
import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"

import {usePlaygroundStore} from "../../stores/playground"

export default function useRunTaskGlyphs(enabled: Ref<boolean>, source: Ref<string>) {
    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()

    const runGlyphs = computed<KsEditorRunGlyph[] | undefined>(() => {
        if (!enabled.value || !playgroundStore.available) return undefined
        return Object.entries(YAML_UTILS.getTasksLines(source.value)).map(([taskId, {start}]) => ({
            id: taskId,
            line: start,
            label: t("playground.run_task_glyph"),
            disabled: !playgroundStore.readyToStart,
        }))
    })

    function onRunGlyph({id, shiftKey}: {id: string, shiftKey: boolean}) {
        playgroundStore.runUntilTask(id, shiftKey)
    }

    return {runGlyphs, onRunGlyph}
}
