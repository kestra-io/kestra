<template>
    <KsAlert
        v-if="error"
        type="error"
        :title="$t('playground.context_error')"
        :description="error"
        data-test="playground-context-error"
    >
        <template #action>
            <KsButton size="small" data-test="playground-context-retry" @click="load">
                {{ $t("retry") }}
            </KsButton>
        </template>
    </KsAlert>
    <KsSkeleton v-else-if="!context" :rows="5" animated data-test="playground-context-loading" />
    <ExecutionVariableExplorer v-else :context="context" sidebarWidth="40%" />
</template>

<script setup lang="ts">
    import {ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {isPlainObject} from "@kestra-io/design-system"
    import {evalExpression} from "@kestra-io/kestra-sdk/executions"
    import ExecutionVariableExplorer from "../../executions/outputs/ExecutionVariableExplorer.vue"
    import {useExecutionsStore} from "../../../stores/executions"
    import {handled} from "../../../utils/kestraHttp"

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()

    const context = ref<Record<string, unknown>>()
    const error = ref<string>()
    let latestLoad = 0

    async function load() {
        const executionId = executionsStore.execution?.id
        if (!executionId) return

        const current = ++latestLoad
        error.value = undefined
        try {
            const response = await evalExpression({executionId, body: "{{ printContext() }}"})
            if (current !== latestLoad) return
            const rendered: unknown = response.error ? undefined : JSON.parse(response.result ?? "")
            if (isPlainObject(rendered)) {
                context.value = rendered
            } else {
                error.value = response.error ?? t("eval.failed")
            }
        } catch (e) {
            handled(e)
            if (current !== latestLoad) return
            error.value = e instanceof Error ? e.message : t("eval.failed")
        }
    }

    // A run reads a different context once it stops, so a state change reloads it like a new run does.
    watch(
        [() => executionsStore.execution?.id, () => executionsStore.execution?.state?.current],
        ([id], [previousId]) => {
            if (id !== previousId) {
                context.value = undefined
            }
            void load()
        },
        {immediate: true},
    )
</script>
