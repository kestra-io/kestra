<template>
    <div class="copilot-draft" data-test="copilot-draft">
        <div class="copilot-draft-header">
            <KsText size="small" class="copilot-draft-title">
                <KsIcon class="copilot-draft-icon"><FileDocumentOutline /></KsIcon>
                {{ $t(`ai.copilot.draft.title.${draft.kind.toLowerCase()}`) }}
                <code v-if="flowTarget" class="copilot-draft-target" data-test="copilot-draft-target">{{ flowTarget }}</code>
            </KsText>
            <KsCodeStatus
                :status="draft.valid ? 'valid' : 'error'"
                :label="draft.valid ? $t('ai.copilot.draft.valid') : $t('ai.copilot.draft.invalid')"
            />
        </div>

        <KsAlert
            v-if="!draft.valid && draft.constraints"
            type="warning"
            :closable="false"
            class="copilot-draft-constraints"
        >
            {{ draft.constraints }}
        </KsAlert>

        <!-- The drafted YAML — read-only, syntax-highlighted preview (nothing is saved).
             KsMarkdown provides its own copy-to-clipboard control, so no separate copy button. -->
        <KsMarkdown class="copilot-draft-yaml" data-test="copilot-draft-yaml" :content="yamlBlock" />

        <!-- Once applied, the footer no longer offers actions — a quiet status line instead, so the
             same draft cannot be written a second time from a card that is already spent. -->
        <div v-if="applied" class="copilot-draft-footer" data-test="copilot-draft-applied">
            <KsText size="small" class="copilot-draft-status-label">{{ $t("ai.copilot.draft.applied") }}</KsText>
        </div>
        <!-- Apply actions: flows + dashboards open in the editor or apply directly. Apps are EE-only —
             open in the app editor only (no direct apply), and only when the EE app path is present, so
             OSS shows no actions. -->
        <div v-else-if="showActions" class="copilot-draft-footer">
            <KsButton size="small" data-test="copilot-draft-open" @click="openInEditor(draft)">
                {{ $t("ai.copilot.draft.openInEditor") }}
            </KsButton>
            <KsButton
                v-if="draft.kind !== 'APP'"
                size="small"
                type="primary"
                :disabled="!draft.valid || applying"
                data-test="copilot-draft-apply"
                @click="onApply"
            >
                {{ $t("ai.copilot.draft.apply") }}
            </KsButton>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import FileDocumentOutline from "vue-material-design-icons/FileDocumentOutline.vue"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import {useApplyDraft} from "./useApplyDraft"
    import type {ArtefactDraftEvent} from "./types"

    const props = defineProps<{
        draft: ArtefactDraftEvent
        /** True once this draft was applied (tracked by `CopilotChat.vue`) — hides the actions. */
        applied?: boolean
    }>()

    const emit = defineEmits<{
        (e: "applied", draftId: string): void
    }>()

    const {applying, appSupported, dashboardSupported, openInEditor, apply} = useApplyDraft()

    async function onApply(): Promise<void> {
        if (await apply(props.draft)) emit("applied", props.draft.draftId)
    }

    // Flow drafts always have actions; dashboard drafts only when the backend serves custom
    // dashboards, app drafts only when the EE app path is present.
    const showActions = computed(
        () => props.draft.kind === "FLOW"
            || (props.draft.kind === "DASHBOARD" && dashboardSupported.value)
            || (props.draft.kind === "APP" && appSupported),
    )

    // Names the flow a draft would write to, so a proposal aimed at the wrong flow (a new id where a
    // change to the open flow was asked for) is visible before Apply.
    const flowTarget = computed(() => {
        if (props.draft.kind !== "FLOW") return ""
        try {
            const parsed = YAML_UTILS.parse(props.draft.yaml)
            return parsed?.namespace && parsed?.id ? `${parsed.namespace}.${parsed.id}` : ""
        } catch {
            return ""
        }
    })

    // Render the YAML as a fenced code block so KsMarkdown syntax-highlights it (matching the
    // assistant transcript), rather than showing it as flat monospace text.
    const yamlBlock = computed(() => "```yaml\n" + props.draft.yaml + "\n```")
</script>

<style scoped>
    .copilot-draft {
        /* Fill the transcript column so the YAML preview uses the available width instead of
           shrinking to its longest line. */
        width: 100%;
        /* --ks-border-default, not -subtle: in light theme -subtle is the same gray as the card's
           --ks-bg-base, so a -subtle border is invisible (it shows fine in dark). */
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-lg);
        overflow: hidden;
        background: var(--ks-bg-base);
    }

    .copilot-draft-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        background: var(--ks-bg-elevated);
    }

    .copilot-draft-title {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        font-size: var(--ks-font-size-sm);
    }

    .copilot-draft-target {
        overflow-wrap: anywhere;
    }

    .copilot-draft-constraints {
        margin: var(--ks-spacing-2) var(--ks-spacing-3) 0;
    }

    /* Constrain + scroll the highlighted block; KsMarkdown styles the code itself. */
    .copilot-draft-yaml {
        margin: 0;
        max-height: 18rem;
        overflow: auto;
        padding: var(--ks-spacing-3);
        font-size: var(--ks-font-size-sm);
    }

    .copilot-draft-footer {
        display: flex;
        justify-content: flex-end;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        background: var(--ks-bg-elevated);
    }

    .copilot-draft-status-label {
        --kel-text-color: var(--ks-text-muted);
    }
</style>
