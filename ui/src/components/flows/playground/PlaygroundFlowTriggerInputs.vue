<template>
    <dl class="inputs" data-test="playground-flow-trigger-inputs">
        <template v-for="input in inputs" :key="input.id">
            <dt>{{ input.id }}</dt>
            <dd v-if="input.error" class="error">
                {{ input.error }}
            </dd>
            <template v-else>
                <dd class="value">
                    <KsText v-if="input.type === 'SECRET'" type="secondary" size="small">
                        {{ $t("playground.flow_triggers.value.hidden") }}
                    </KsText>
                    <KsFileTag v-else-if="fileUri(input.value)" :uri="fileUri(input.value)!" />
                    <KsText v-else-if="input.value === undefined || input.value === null" type="secondary" size="small">
                        {{ $t(input.expression ? "playground.flow_triggers.value.pending" : "playground.flow_triggers.value.not_set") }}
                    </KsText>
                    <KsText v-else truncated size="small" :title="display(input.value)">
                        {{ display(input.value) }}
                    </KsText>
                </dd>
                <dd class="source">
                    <i18n-t v-if="input.expression" keypath="playground.flow_triggers.source.expression" tag="span" scope="global">
                        <template #expression>
                            <code>{{ input.expression }}</code>
                        </template>
                    </i18n-t>
                    <template v-else-if="input.source === 'TRIGGER'">
                        {{ $t("playground.flow_triggers.source.trigger") }}
                    </template>
                    <template v-else-if="input.source === 'DEFAULT'">
                        {{ $t("playground.flow_triggers.source.default", {flow: flowId}) }}
                    </template>
                    <template v-else>
                        {{ $t("playground.flow_triggers.source.none") }}
                    </template>
                </dd>
            </template>
        </template>
    </dl>
</template>

<script setup lang="ts">
    import {fileUtils} from "@kestra-io/design-system"
    import type {FlowTriggerPreviewInput} from "../../../composables/playground/usePlaygroundFlowTriggers"

    defineProps<{
        inputs: FlowTriggerPreviewInput[]
        flowId: string
    }>()

    function fileUri(value: unknown) {
        return typeof value === "string" && fileUtils.isFileUri(value) ? value : undefined
    }

    function display(value: unknown) {
        return typeof value === "string" ? value : JSON.stringify(value)
    }
</script>

<style scoped>
    .inputs {
        display: grid;
        grid-template-columns: minmax(4rem, max-content) minmax(0, 1fr) auto;
        gap: var(--ks-spacing-1) var(--ks-spacing-3);
        align-items: center;
        margin: 0;
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-sm);
        background: var(--ks-bg-input);
        font-size: var(--ks-font-size-sm);
    }

    dt {
        font-family: var(--ks-font-family-mono);
        font-weight: var(--ks-font-weight-regular);
        color: var(--ks-text-secondary);
    }

    dd {
        margin: 0;
        min-width: 0;
    }

    .value {
        font-family: var(--ks-font-family-mono);
        color: var(--ks-text-primary);
    }

    .source {
        color: var(--ks-text-secondary);
    }

    .error {
        grid-column: span 2;
        color: var(--ks-text-error);
    }
</style>
