<template>
    <div ref="root" class="flow-run-actions">
        <ValidationMessages :messages="flowRun?.validationMessages ?? []" />
        <KsButton
            data-test="flow-run-actions-prefill"
            v-if="flowRun?.canPrefill"
            class="prefill-button"
            :icon="ContentCopy"
            @click="flowRun?.prefill()"
        >
            {{ $t("prefill inputs") }}
        </KsButton>
        <KsButton v-if="onCancel" data-test="execute-dialog-cancel" @click="onCancel()">
            {{ $t("cancel") }}
        </KsButton>
        <KsTooltip
            v-if="flowRun?.showExecuteButton"
            :disabled="!flowRun.hasBlockingChecks"
            :content="$t('checks_failing', {count: flowRun.blockingChecksCount}, flowRun.blockingChecksCount)"
        >
            <span data-onboarding-target="flow-execute-confirm-button">
                <KsButton
                    class="flow-run-trigger-button"
                    type="primary"
                    :icon="flowRun.buttonIcon"
                    :disabled="!flowRun.flowCanBeExecuted || flowRun.hasBlockingChecks"
                    :loading="flowRun.submitting"
                    :data-test="flowRun.buttonTestId"
                    @click="flowRun.submit()"
                >
                    {{ $t(flowRun.buttonText ?? "launch execution") }}
                </KsButton>
            </span>
        </KsTooltip>
    </div>
</template>

<script setup lang="ts">
    import {ref, type Component} from "vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import ValidationMessages from "./ValidationMessages.vue"

    interface FlowRunInstance {
        submit: () => void
        prefill: () => void
        canPrefill: boolean
        flowCanBeExecuted: boolean
        hasBlockingChecks: boolean
        blockingChecksCount: number
        buttonText: string
        buttonIcon: Component
        buttonTestId: string
        showExecuteButton: boolean
        submitting?: boolean
        validationMessages?: string[]
    }

    defineProps<{flowRun: FlowRunInstance | null, onCancel?: () => void}>()

    const root = ref<HTMLElement>()

    defineExpose({
        focusExecute: () => root.value?.querySelector<HTMLButtonElement>(".flow-run-trigger-button")?.focus(),
    })
</script>

<style scoped>
.flow-run-actions {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    flex-wrap: nowrap;
    gap: var(--ks-spacing-4);
}

.prefill-button {
    margin-right: auto;
}
</style>
