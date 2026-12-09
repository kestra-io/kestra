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
        <KsAlert type="info" :description="$t('playground.context_intro')" class="context-intro" />
        <div class="context-tree" data-test="playground-context-tree">
            <KsJsonTree
                :value="context"
                :selectedPath="selectedPath"
                :defaultExpanded="false"
                @select="onSelect"
            />
        </div>
        <ExpressionDebugger
            class="context-debugger"
            :execution="executionsStore.execution"
            :expression="expression"
            autoEvaluate
        />
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {KsJsonTree, isPlainObject} from "@kestra-io/design-system"
    import {evalExpression} from "@kestra-io/kestra-sdk/executions"
    import ExpressionDebugger from "../../executions/outputs/ExpressionDebugger.vue"
    import {useExecutionsStore} from "../../../stores/executions"
    import {handled} from "../../../utils/kestraHttp"

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()

    // The roots an expression reaches for first; the others follow alphabetically, and empty ones are left out.
    const FIRST_ROOTS = ["inputs", "vars", "labels", "trigger", "outputs", "execution", "flow", "tasks"]

    const rendered = ref<Record<string, unknown>>()
    const error = ref<string>()
    const selectedPath = ref("")
    const expression = ref("")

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

    // The tree prefixes a root key with a dot, which a Pebble expression does not take.
    function onSelect(path: string) {
        selectedPath.value = path
        expression.value = `{{ ${path.replace(/^\./, "")} }}`
    }
    let latestLoad = 0

    async function load() {
        const executionId = executionsStore.execution?.id
        if (!executionId) return

        const current = ++latestLoad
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

    // A run reads a different context once it stops, so a state change reloads it like a new run does.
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
        flex-wrap: wrap;
        align-items: flex-start;
        gap: var(--ks-spacing-4);
    }

    .context-intro {
        flex-basis: 100%;
        margin: 0;
    }

    .context-tree {
        flex: 1 1 24rem;
        min-width: 0;
        max-height: 100%;
        overflow: auto;
        padding: var(--ks-spacing-2) 0;
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        background-color: var(--ks-bg-base);
    }

    .context-debugger {
        flex: 0 1 20rem;
        min-width: 16rem;
    }
</style>
