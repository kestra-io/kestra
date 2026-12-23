<template>
    <KsCard class="decision-card" :class="[`outcome-${style.tone}`, {flush}]">
        <div class="title-row">
            <component :is="style.icon" class="title-icon" />
            <h3>{{ title }}</h3>
            <span v-if="reason" class="reason" data-test="decision-reason">{{ reason }}</span>
        </div>

        <p v-if="explanation" class="explanation" data-test="decision-explanation">
            {{ explanation }}
        </p>

        <p v-if="note" class="note" data-test="decision-note">
            {{ note }}
        </p>

        <div v-if="inputs" class="inputs" data-test="decision-inputs">
            <span class="inputs-label">{{ $t("inputs") }}</span>
            <KsJsonTree :value="inputs" defaultExpanded />
        </div>

        <div v-if="byText || at" class="by">
            <KsAvatar v-if="by" :size="24" class="avatar">
                {{ initials }}
            </KsAvatar>
            <div class="by-text">
                <span v-if="byText" data-test="decision-by">{{ byText }}</span>
                <span v-if="at" class="at" data-test="decision-at"><KsDateAgo :date="at" /></span>
            </div>
        </div>

        <div v-if="$slots.default" class="actions">
            <slot />
        </div>
    </KsCard>
</template>

<script setup lang="ts">
    import {computed, type Component} from "vue"
    import CheckCircleOutline from "vue-material-design-icons/CheckCircleOutline.vue"
    import CloseCircleOutline from "vue-material-design-icons/CloseCircleOutline.vue"
    import TimerSandComplete from "vue-material-design-icons/TimerSandComplete.vue"
    import Cancel from "vue-material-design-icons/Cancel.vue"
    import StopCircleOutline from "vue-material-design-icons/StopCircleOutline.vue"

    export type DecisionOutcome = "APPROVED" | "DENIED" | "EXPIRED" | "CANCELLED" | "KILLED"

    const props = defineProps<{
        outcome: DecisionOutcome;
        title: string;
        reason?: string;
        explanation?: string;
        note?: string | null;
        inputs?: object;
        by?: string | null;
        byText?: string;
        at?: string | null;
        /** Fills the container that holds it instead of standing as a card inside it: no frame and no radius, a rule on top. */
        flush?: boolean;
    }>()

    const STYLES: Record<DecisionOutcome, {tone: "success" | "error" | "warning" | "neutral"; icon: Component}> = {
        APPROVED: {tone: "success", icon: CheckCircleOutline},
        DENIED: {tone: "error", icon: CloseCircleOutline},
        EXPIRED: {tone: "warning", icon: TimerSandComplete},
        CANCELLED: {tone: "neutral", icon: Cancel},
        KILLED: {tone: "neutral", icon: StopCircleOutline},
    }

    const style = computed(() => STYLES[props.outcome])
    const initials = computed(() => (props.by ?? "").slice(0, 2).toUpperCase())
</script>

<style scoped>
    /* Flat --ks-bg-* tokens are indistinguishable from the base background in the dark theme; mix from the border token instead. */
    .decision-card {
        border-color: color-mix(in oklab, var(--outcome-border) 55%, var(--ks-border-default));
        border-left: 3px solid var(--outcome-border);
        background-color: color-mix(in oklab, var(--outcome-border) 8%, var(--ks-bg-surface));
    }

    .flush {
        border: none;
        border-top: 1px solid color-mix(in oklab, var(--outcome-border) 55%, var(--ks-border-default));
        border-radius: 0;
    }

    .outcome-success {
        --outcome-border: var(--ks-border-success);
        --outcome-text: var(--ks-text-success);
    }

    .outcome-error {
        --outcome-border: var(--ks-border-error);
        --outcome-text: var(--ks-text-error);
    }

    .outcome-warning {
        --outcome-border: var(--ks-border-warning);
        --outcome-text: var(--ks-text-warning);
    }

    .outcome-neutral {
        --outcome-border: var(--ks-border-strong);
        --outcome-text: var(--ks-text-secondary);
    }

    .title-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .title-icon {
        color: var(--outcome-text);
        font-size: var(--ks-font-size-lg);
    }

    .title-row h3 {
        margin: 0;
        font-size: var(--ks-font-size-md);
        font-weight: var(--ks-font-weight-semibold);
    }

    .reason {
        margin-left: var(--ks-spacing-2);
        color: var(--ks-text-secondary);
    }

    .explanation {
        margin: var(--ks-spacing-3) 0 0;
        color: var(--ks-text-secondary);
    }

    .note {
        margin: var(--ks-spacing-3) 0 0;
        white-space: pre-wrap;
        overflow-wrap: anywhere;
    }

    .inputs {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-1);
        margin-top: var(--ks-spacing-3);
    }

    .inputs-label {
        font-size: var(--ks-font-size-xs);
        font-weight: var(--ks-font-weight-semibold);
        color: var(--ks-text-secondary);
    }

    .by {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        margin-top: var(--ks-spacing-3);
        color: var(--ks-text-secondary);
    }

    .by-text {
        display: flex;
        flex-direction: column;
        min-width: 0;
        overflow-wrap: anywhere;
    }

    .at {
        font-size: var(--ks-font-size-xs);
    }

    .actions {
        display: flex;
        justify-content: flex-end;
        align-items: center;
        gap: var(--ks-spacing-3);
        margin-top: var(--ks-spacing-3);
    }

    .avatar {
        background: var(--ks-bg-input);
        color: var(--ks-text-secondary);
        font-weight: var(--ks-font-weight-semibold);
        font-size: var(--ks-font-size-xs);
    }
</style>
