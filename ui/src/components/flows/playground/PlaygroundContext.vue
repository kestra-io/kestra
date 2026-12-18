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
    <div v-else class="playground-context">
        <KsAlert data-test="playground-context-intro-alert" type="info" :description="$t('playground.context_intro')" class="context-intro" />
        <div class="context-tree" data-test="playground-context-tree">
            <KsJsonTree :value="context" :defaultExpanded="false">
                <template #actions="{path, value}">
                    <KsIconButton
                        :tooltip="$t('copy_pebble_expression')"
                        placement="top"
                        data-test="playground-context-copy-expression"
                        @click="copy(expressionOf(path))"
                    >
                        <CodeBraces />
                    </KsIconButton>
                    <KsIconButton
                        :tooltip="$t('copy_value')"
                        placement="top"
                        data-test="playground-context-copy-value"
                        @click="copy(textOf(value))"
                    >
                        <ContentCopy />
                    </KsIconButton>
                </template>
            </KsJsonTree>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import CodeBraces from "vue-material-design-icons/CodeBraces.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import {KsJsonTree, isPlainObject} from "@kestra-io/design-system"
    import {evalExpression} from "@kestra-io/kestra-sdk/executions"
    import {useExecutionsStore} from "../../../stores/executions"
    import {handled} from "../../../utils/kestraHttp"
    import {useToast} from "../../../utils/toast"
    import * as Utils from "../../../utils/utils"

    const {t} = useI18n()
    const toast = useToast()
    const executionsStore = useExecutionsStore()

    const FIRST_ROOTS = ["inputs", "vars", "labels", "trigger", "outputs", "execution", "flow", "tasks"]

    const rendered = ref<Record<string, unknown>>()
    const error = ref<string>()

    const context = computed(() => {
        const value = rendered.value
        if (!value) return undefined
        const others = Object.keys(value).filter((root) => !FIRST_ROOTS.includes(root)).sort()
        return Object.fromEntries([...FIRST_ROOTS, ...others].flatMap((root) => {
            const child = value[root]
            const empty = child === undefined || (isPlainObject(child) && Object.keys(child).length === 0)
            return empty ? [] : [[root, child]]
        }))
    })

    function expressionOf(path: string) {
        return `{{ ${path.replace(/^\./, "")} }}`
    }

    function textOf(value: unknown) {
        return typeof value === "string" ? value : JSON.stringify(value, null, 2)
    }

    async function copy(text: string) {
        try {
            await Utils.copy(text)
            toast.success(t("copied"))
        } catch {
            toast.error(t("copy_failed"))
        }
    }

    let latestLoad = 0

    async function load() {
        const current = ++latestLoad
        const executionId = executionsStore.execution?.id
        if (!executionId) return

        error.value = undefined
        try {
            const response = await evalExpression({executionId, body: "{{ printContext() }}"})
            if (current !== latestLoad) return
            const result: unknown = response.error ? undefined : JSON.parse(response.result ?? "")
            if (isPlainObject(result)) {
                rendered.value = result
            } else {
                error.value = response.error ?? t("eval.failed")
            }
        } catch (e) {
            handled(e)
            if (current !== latestLoad) return
            error.value = e instanceof Error ? e.message : t("eval.failed")
        }
    }

    watch(
        [() => executionsStore.execution?.id, () => executionsStore.execution?.state?.current],
        ([id], [previousId]) => {
            if (id !== previousId) {
                rendered.value = undefined
            }
            void load()
        },
        {immediate: true},
    )
</script>

<style scoped>
    .playground-context {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
    }

    .context-intro {
        margin: 0;
    }

    .context-tree {
        min-width: 0;
        max-height: 100%;
        overflow: auto;
        padding: var(--ks-spacing-2) 0;
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        background-color: var(--ks-bg-base);
    }
</style>
