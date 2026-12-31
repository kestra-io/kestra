<template>
    <div class="copilot-chat" :class="`copilot-chat--${layout}`" data-test="copilot-chat">
        <!-- Thread controls: start a new chat; the Recents list (switch / rename / delete) is EE-only,
             rendered by the CopilotThreadControls override (a no-op in OSS). -->
        <div class="copilot-topbar">
            <KsButton v-if="!isFreshChat && !miscStore.copilotPromptReadonly" size="small" class="copilot-topbar-pill" data-test="copilot-new-chat" @click="onNewChat">
                {{ $t("ai.copilot.newChat") }}
                <Plus :size="16" />
            </KsButton>
            <CopilotThreadControls :activeId="thread?.uid" @select="onSelectThread" />
        </div>

        <div v-if="isEmpty" class="copilot-empty">
            <div class="copilot-empty-inner">
                <div class="copilot-artwork">
                    <img :src="logo" alt="" class="copilot-artwork-img" >
                </div>
                <KsText size="large" class="copilot-empty-title">{{ $t("ai.copilot.empty.title") }}</KsText>
                <KsAlert
                    v-if="noProviderConfigured"
                    :id="noticeId"
                    type="info"
                    showIcon
                    :closable="false"
                    role="status"
                    class="copilot-provider-alert"
                    :title="$t('ai.copilot.unavailable.title')"
                    data-test="copilot-unavailable"
                >
                    <div class="copilot-provider-body">
                        <span>{{ $t("ai.copilot.unavailable.detail") }}</span>
                        <KsButton
                            size="small"
                            tag="a"
                            target="_blank"
                            :href="docsUrl"
                            class="copilot-docs-link"
                            data-test="copilot-unavailable-docs"
                        >
                            {{ $t("ai.copilot.unavailable.docs") }}
                        </KsButton>
                    </div>
                </KsAlert>
                <KsAlert
                    v-else-if="unavailable"
                    type="error"
                    showIcon
                    :closable="false"
                    role="alert"
                    class="copilot-provider-alert"
                    :title="$t('ai.copilot.unavailable.notSent')"
                    data-test="copilot-not-sent"
                >
                    {{ $t("ai.copilot.unavailable.detail") }}
                </KsAlert>
                <CopilotContextChip v-if="activeScope" :scope="activeScope" @remove="removeContext" />
                <CopilotComposer
                    ref="emptyComposer"
                    v-model="composerText"
                    v-model:mode="mode"
                    v-model:provider="selectedProvider"
                    :providers="providers"
                    :usage="usage"
                    :disabled="!canSend"
                    :readonly="Boolean(miscStore.copilotPromptReadonly)"
                    :disabledReason="disabledReason"
                    :describedBy="describedBy"
                    :streaming="streaming"
                    :placeholder="emptyPlaceholder"
                    :rows="3"
                    @submit="onSubmit"
                    @stop="onStop"
                />
                <div v-if="!miscStore.copilotPromptReadonly" class="copilot-suggestions">
                    <KsButton
                        v-for="suggestion in suggestions"
                        :key="suggestion.label"
                        size="small"
                        class="copilot-suggestion"
                        data-test="copilot-suggestion"
                        :disabled="!canSend || noProviderConfigured"
                        :aria-describedby="describedBy"
                        @click="onSuggestion(suggestion)"
                    >
                        {{ suggestion.label }}
                    </KsButton>
                </div>

                <CopilotMcpTip />

                <CopilotHelp v-if="layout === 'page'" />
            </div>
        </div>

        <template v-else>
            <!-- The transcript is a polite live region so a screen reader announces streamed tokens
                 and new messages as they arrive; `aria-busy` marks it working while a turn streams. -->
            <KsScrollbar
                class="copilot-body"
                role="log"
                aria-live="polite"
                :aria-busy="streaming ? 'true' : 'false'"
            >
                <!-- Inner column so the page layout can span the scroller full-width (wheel works
                     from anywhere on the page) while the transcript stays a bounded, centered column. -->
                <div class="copilot-transcript">
                    <CopilotMessage
                        v-for="message in messages"
                        :key="message.id"
                        :message="message"
                        :isPending="message.id === pendingProposalMessageId"
                        :isRunning="message.id === runningToolCallId"
                        :dismissedDraftIds="dismissedDraftIds"
                        :appliedDraftIds="appliedDraftIds"
                        @dismissDraft="dismissDraft"
                        @draftApplied="markDraftApplied"
                    />

                    <CopilotThinking v-if="working" :phase="workPhase" />

                    <ProposedActionCard
                        v-if="pendingConfirmation"
                        :action="pendingConfirmation"
                        :disabled="streaming"
                        :currentFlowSource="pendingConfirmationFlowSource"
                        @approve="confirm('APPROVE', undefined, selectedProvider)"
                        @reject="onReject"
                    />

                    <!-- Anchor the auto-scroll follows as new content streams in. -->
                    <div ref="bottomAnchor" class="copilot-scroll-anchor" />
                </div>
            </KsScrollbar>

            <CopilotDraftTray v-if="trayDrafts.length" :items="trayDrafts" @dismiss="dismissDraft" @applied="markDraftApplied" />

            <!-- Insets via wrapper padding, not a margin on the alert: KsAlert is width:100%, so a
                 horizontal margin would push it past the panel (100% + margin) and overflow. -->
            <div v-if="error || errorDetail || notice || unavailable" class="copilot-banner">
                <KsAlert
                    v-if="unavailable"
                    type="error"
                    role="alert"
                    :title="$t('ai.copilot.unavailable.notSent')"
                    data-test="copilot-not-sent"
                >
                    {{ $t("ai.copilot.unavailable.detail") }}
                </KsAlert>
                <KsAlert v-else-if="error || errorDetail" type="error" role="alert" data-test="copilot-error">
                    {{ errorDetail || $t(`ai.copilot.error.${error}`) }}
                </KsAlert>
                <KsAlert v-else-if="notice" type="warning" role="status" data-test="copilot-notice">
                    <div class="copilot-notice-body">
                        <span>{{ $t(`ai.copilot.notice.${notice}`) }}</span>
                        <KsButton v-if="notice === 'emptyTurn'" size="small" data-test="copilot-notice-retry" @click="retryLastTurn">
                            {{ $t("ai.copilot.notice.retry") }}
                        </KsButton>
                    </div>
                </KsAlert>
            </div>

            <div class="copilot-footer">
                <CopilotContextChip v-if="activeScope" :scope="activeScope" @remove="removeContext" />
                <CopilotComposer
                    ref="footerComposer"
                    v-model="composerText"
                    v-model:mode="mode"
                    v-model:provider="selectedProvider"
                    :providers="providers"
                    :usage="usage"
                    :disabled="!canSend"
                    :readonly="Boolean(miscStore.copilotPromptReadonly)"
                    :disabledReason="disabledReason"
                    :describedBy="describedBy"
                    :streaming="streaming"
                    @submit="onSubmit"
                    @stop="onStop"
                />
            </div>
        </template>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, nextTick, useId, watch, onBeforeUnmount, onMounted} from "vue"
    import {useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import Plus from "vue-material-design-icons/Plus.vue"
    import * as AiApi from "@kestra-io/kestra-sdk/ai"
    import type {AgentMode, AiControllerAiProviderResponse} from "@kestra-io/kestra-sdk"
    import logo from "../../../assets/copilot-illustration.png"
    import CopilotMessage from "./CopilotMessage.vue"
    import CopilotComposer from "./CopilotComposer.vue"
    import CopilotThinking from "./CopilotThinking.vue"
    import ProposedActionCard from "./ProposedActionCard.vue"
    import CopilotContextChip from "./CopilotContextChip.vue"
    import CopilotDraftTray from "./CopilotDraftTray.vue"
    import CopilotHelp from "./CopilotHelp.vue"
    import CopilotMcpTip from "./CopilotMcpTip.vue"
    import CopilotThreadControls from "override/components/ai/copilot/CopilotThreadControls.vue"
    import {useAiUsage} from "./useAiUsage"
    import {useAiChat} from "./useAiChat"
    import {scopeFromRoute, scopeToContext, CONTEXT_PART_I18N, CONTEXT_PRIMARY} from "./routeScope"
    import {isViewingFlow, parseArtefactYaml} from "./useApplyDraft"
    import {collectPendingDrafts, type PendingDraft} from "./pendingDrafts"
    import type {ScopeBinding, ContextPart} from "./types"
    import {useMiscStore} from "override/stores/misc"
    import {useFlowStore} from "../../../stores/flow"

    const props = withDefaults(defineProps<{
        /** Initial mode; defaults to EDIT. */
        initialMode?: AgentMode
        /** Scope the user is focused on; sent as `additionalContext` on each turn. */
        inFocus?: ScopeBinding | null
        /** Surface variant: the right-side "dock" (default) or the full-width "page" home. */
        layout?: "dock" | "page"
    }>(), {layout: "dock"})

    const {t} = useI18n()
    const route = useRoute()
    const miscStore = useMiscStore()
    const flowStore = useFlowStore()

    const mode = ref<AgentMode>(props.initialMode ?? "EDIT")

    // When the copilot opens on a flow / execution / namespace page, send that page as `inFocus` so
    // the agent knows what the user is looking at; recomputed as the route changes. An explicit
    // `inFocus` prop still wins.
    const routeInFocus = computed<ScopeBinding | null>(() => props.inFocus ?? scopeFromRoute(route))

    // The user can dismiss individual context pills to run a turn without that resource. Dismissals
    // are re-armed whenever the focused resource changes (navigating to a new page re-attaches scope).
    const dismissedParts = ref(new Set<ContextPart>())
    const activeScope = computed<ScopeBinding | null>(() => {
        const scope = routeInFocus.value
        if (!scope) return null
        const keep = (part: ContextPart) => (dismissedParts.value.has(part) ? undefined : scope[part])
        const effective: ScopeBinding = {
            kind: scope.kind,
            namespace: keep("namespace"),
            flowId: keep("flowId"),
            executionId: keep("executionId"),
            dashboardId: keep("dashboardId"),
            appId: keep("appId"),
            testId: keep("testId"),
            blueprintId: keep("blueprintId"),
            pluginId: keep("pluginId"),
        }
        // Once every focused resource is dismissed there's nothing left to show or send.
        return Object.entries(effective).some(([field, value]) => field !== "kind" && value) ? effective : null
    })
    // Announce focus changes in the transcript (display-only) and re-arm dismissals for the
    // newly-focused resource. `noteContext` no-ops until a conversation has started, so the empty
    // state stays clean.
    let previousFocus: ScopeBinding | null = routeInFocus.value
    watch(
        () => JSON.stringify(routeInFocus.value),
        () => {
            const current = routeInFocus.value
            dismissedParts.value = new Set()
            const primary = current ? CONTEXT_PRIMARY[current.kind] : null
            const value = primary ? current?.[primary] : undefined
            if (primary && value && value !== previousFocus?.[primary]) {
                noteContext({action: "added", noun: CONTEXT_PART_I18N[primary].noun, id: value})
            }
            previousFocus = current
        },
    )

    // The flow editor's buffer is the only place a new (flows/create) or edited-but-unsaved flow
    // exists, and no tool can read it, so a turn focused on a flow carries it (kestra-io/kestra-ee#10419).
    // Dismissing the flow pill drops it along with the flow id.
    const editorFlowSource = computed<string | undefined>(() => {
        if (routeInFocus.value?.kind !== "FLOW" || dismissedParts.value.has("flowId")) return undefined
        return flowStore.flowYaml || undefined
    })

    /** Dismiss a single context pill and note its removal in the transcript. */
    function removeContext(part: ContextPart): void {
        const value = routeInFocus.value?.[part]
        dismissedParts.value.add(part)
        if (value) noteContext({action: "removed", noun: CONTEXT_PART_I18N[part].noun, id: value})
    }

    // Shared composer text (both the empty-state and footer composers bind it), so an external
    // entry point can seed a prompt via the misc store (see consumeSeededPrompt).
    const composerText = ref("")
    const emptyComposer = ref<InstanceType<typeof CopilotComposer> | null>(null)

    // Available AI providers (same endpoint the previous copilot used); the selected one is
    // sent as providerId on each turn. Falls back to the server default when unset.
    const providers = ref<AiControllerAiProviderResponse[]>([])
    const selectedProvider = ref<string>()

    // Where the selected provider stands against its ceiling, so an exhausted allowance is visible before a
    // turn is spent finding out. Re-read after each turn, which is the only thing that moves the figure.
    const {status: usage, refresh: refreshUsage} = useAiUsage(selectedProvider)

    const providersLoaded = (async () => {
        try {
            const list = await AiApi.providers()
            providers.value = list ?? []
            selectedProvider.value = (providers.value.find((p) => p.isDefault) ?? providers.value[0])?.id
        } catch {
            // No provider list (e.g. AI unavailable) — the composer just omits the picker.
        }
    })()

    // Note a user-driven provider/model switch in the transcript (parallels noteContext for focus
    // changes). `previousProvider` starts undefined, so the initial default-selection above doesn't
    // itself get noted — only a later, deliberate switch does.
    let previousProvider: string | undefined
    watch(selectedProvider, (now) => {
        if (previousProvider !== undefined && now && now !== previousProvider) {
            const label = providers.value.find((p) => p.id === now)?.displayName ?? now
            noteModelChange(label)
        }
        previousProvider = now
    })

    const emptyPlaceholder = computed(() => t(routeInFocus.value?.kind === "FLOW" ? "ai.copilot.emptyHelper" : "ai.copilot.emptyHelperNoFlow"))

    /** A quick-start prompt: sent as-is, or (with `prefill`) dropped into the composer for the user to finish. */
    interface Suggestion {
        label: string
        prefill?: string
    }

    // Quick-start prompts shown under the empty-state composer. The flow ones only make sense with a
    // flow in focus; anywhere else (the Copilot home, a list page) they'd act on nothing, so those
    // surfaces get prompts that need no context (kestra-io/kestra#19071).
    const flowInFocus = computed(() => Boolean(activeScope.value?.flowId) || editorFlowSource.value !== undefined)
    const suggestions = computed<Suggestion[]>(() => flowInFocus.value
        ? [
            {label: t("ai.copilot.suggestions.errorHandling")},
            {label: t("ai.copilot.suggestions.unitTest")},
            {label: t("ai.copilot.suggestions.explain")},
            {label: t("ai.copilot.suggestions.dbt")},
        ]
        : [
            {label: t("ai.copilot.suggestions.createFlow"), prefill: `${t("ai.copilot.suggestions.createFlowPrefill")} `},
            {label: t("ai.copilot.suggestions.pythonSchedule")},
            {label: t("ai.copilot.suggestions.triggers")},
        ])

    const {thread, messages, status, streaming, error, errorDetail, notice, pendingConfirmation, unavailable, canSend, nextThreadTitle, sendChat, confirm, cancel, reset, retryLastTurn, loadThread, restoreThread, noteContext, noteModelChange} = useAiChat()

    // The "before" side of the pending proposal's diff: only when it's a flow-mutating action whose own
    // namespace/id arguments match the flow currently focused, so a diff is never shown against the
    // wrong flow's content. `id` is accepted alongside `flowId` since tool argument naming isn't fixed.
    const pendingConfirmationFlowSource = computed<string | undefined>(() => {
        const scope = routeInFocus.value
        const args = pendingConfirmation.value?.arguments
        if (!args || scope?.kind !== "FLOW" || !scope.namespace || !scope.flowId) return undefined
        const namespace = typeof args.namespace === "string" ? args.namespace : undefined
        const flowId = typeof args.flowId === "string" ? args.flowId : typeof args.id === "string" ? args.id : undefined
        if (namespace !== scope.namespace || flowId !== scope.flowId) return undefined
        return editorFlowSource.value
    })

    // Drafts the user has explicitly declined or already applied — excluded from the pending-draft scan
    // below so neither re-locks the editor later (dismissing: kestra-io/kestra#19330 review; applying:
    // `flowStore.loadFlow` clears `previewSource` on success, but the draft message itself is still
    // sitting in the transcript as "the newest matching draft" with nothing to mark it resolved, so a
    // later recompute — a new message, a route change — would otherwise pick it back up against
    // now-identical content). Local to this component's lifetime; reset per-thread below.
    const dismissedDraftIds = ref(new Set<string>())
    const appliedDraftIds = ref(new Set<string>())

    /** Decline a drafted artefact from its transcript card — see `dismissedDraftIds` above. */
    function dismissDraft(draftId: string): void {
        dismissedDraftIds.value.add(draftId)
    }

    /** Mark a drafted artefact as applied once `useApplyDraft.ts` confirms the write succeeded. */
    function markDraftApplied(draftId: string): void {
        appliedDraftIds.value.add(draftId)
    }

    /** Dismissed/applied tracking is per-conversation — called everywhere a new/different thread starts. */
    function resetDraftTracking(): void {
        dismissedDraftIds.value.clear()
        appliedDraftIds.value.clear()
    }

    // The most recent FLOW-kind artefact draft that targets the flow currently open, if any (and isn't
    // dismissed/applied) — mirrors `pendingConfirmationFlowSource`'s "is this targeting the open flow"
    // check but for the non-mutating draft-card path (`useApplyDraft.ts`), reusing its
    // `isViewingFlow`/`parseArtefactYaml` so the two "is this the flow I'm looking at" checks can't
    // drift apart. Scanned newest-first so a later draft in the same thread supersedes an earlier one
    // for the same flow, while an unrelated draft for a different flow in between doesn't hide it.
    //
    // Kept out of a plain `computed()` on purpose: `messages.value` is deeply reactive and a streamed
    // token mutates the active assistant bubble's `content` in place, so a computed reading the array
    // directly would re-scan (and re-parse every candidate draft's YAML) on every token. A `watch`
    // callback isn't tracked the same way — it only re-runs when the signal below actually changes
    // (a message added, dismissed/applied tracking changed, or the route changed), never on a token tick.
    const pendingDraft = ref<{draftId: string; yaml: string} | undefined>(undefined)
    const trayDrafts = ref<PendingDraft[]>([])
    const draftScanSignal = computed(() =>
        `${messages.value.length}|${messages.value[messages.value.length - 1]?.id ?? ""}|${dismissedDraftIds.value.size}|${appliedDraftIds.value.size}|${route.fullPath}`,
    )
    watch(draftScanSignal, () => {
        pendingDraft.value = findPendingDraft()
        trayDrafts.value = collectPendingDrafts(
            messages.value,
            (draftId) => dismissedDraftIds.value.has(draftId) || appliedDraftIds.value.has(draftId),
            flowStore.flowYaml,
        )
    }, {immediate: true})

    function findPendingDraft(): {draftId: string; yaml: string} | undefined {
        for (let i = messages.value.length - 1; i >= 0; i--) {
            const message = messages.value[i]
            if (message.type !== "ARTEFACT_DRAFT" || message.draft?.kind !== "FLOW") continue
            const {draftId, yaml} = message.draft
            if (dismissedDraftIds.value.has(draftId) || appliedDraftIds.value.has(draftId)) continue
            // A draft whose YAML already matches the editor is resolved regardless of whether the
            // local applied/dismissed tracking survived (a reload, or the copilot dock's KeepAlive
            // being destroyed by closing it) — a zero-change diff should never lock the editor.
            if (yaml === flowStore.flowYaml) continue
            const {namespace, id} = parseArtefactYaml(yaml)
            if (namespace && id && isViewingFlow(route, namespace, id)) return {draftId, yaml}
        }
        return undefined
    }

    const pendingDraftFlowSource = computed<string | undefined>(() => pendingDraft.value?.yaml)

    // The one flow diff the main editor can mirror at a time: a pending mutate confirmation takes
    // priority over a draft card on the rare chance both exist together.
    const activeFlowPreview = computed<string | undefined>(() => pendingConfirmationFlowSource.value ?? pendingDraftFlowSource.value)

    // Mirror it into the flow store so `FlowFileEditorTab.vue`'s main "Flow Code" editor shows the same
    // diff live, in-place, instead of only inside this chat panel (kestra-io/kestra#19330). Reactive on
    // `activeFlowPreview`, so it already clears itself once the confirmation/draft no longer targets the
    // open flow (approved, rejected, superseded, or navigated away from) — `loadFlow` also resets it for
    // free on a successful apply (`stores/flow.ts`). `immediate: true` also fires this once on mount with
    // whatever's pending yet (nothing, since `messages`/`pendingConfirmation` start empty) — a harmless
    // `undefined` write in the common case, but it's what clears a stale `previewSource` left over from a
    // prior CopilotChat instance sharing this same (persistent) flow store.
    function mirrorEditorPreview(source: string | undefined): void {
        flowStore.previewSource = source
        flowStore.previewBanner = undefined
    }

    watch(activeFlowPreview, mirrorEditorPreview, {immediate: true})

    /** Decline whichever preview the editor is currently mirroring — the shared "give up the diff back
     *  to my own editing" action behind both the transcript card's Dismiss button and the main editor's
     *  read-only banner (`FlowFileEditorTab.vue`, via `flowStore.declinePreview`). */
    function declineActivePreview(): void {
        // Only mark a draft dismissed when it's the thing actually being mirrored — a pending mutate
        // confirmation takes priority in `activeFlowPreview`, and declining that one goes through its
        // own Reject action on the interactive card, not this shared "drop the preview" shortcut.
        if (!pendingConfirmationFlowSource.value && pendingDraft.value) dismissDraft(pendingDraft.value.draftId)
        mirrorEditorPreview(undefined)
    }

    flowStore.declinePreview = declineActivePreview
    onBeforeUnmount(() => {
        if (flowStore.declinePreview === declineActivePreview) flowStore.declinePreview = null
    })

    // `/configs` reports whether any AI provider is configured; an older backend that doesn't send the
    // flag leaves it undefined and the copilot usable. With no provider the chat keeps its regular
    // home but says so up front and disables the controls, instead of refusing a prompt later.
    const noProviderConfigured = computed(() => miscStore.configs?.isAiApiKeyConfigured === false)
    const noticeId = useId()
    const describedBy = computed(() => noProviderConfigured.value ? noticeId : undefined)
    const disabledReason = computed(() => noProviderConfigured.value ? t("ai.copilot.unavailable.sendTooltip") : undefined)

    /** Where the no-provider notice sends the user: the Copilot docs, on the configuration section. */
    const docsUrl = "https://kestra.io/docs/develop-with-ai/ai-copilot?utm_source=app&utm_medium=referral&utm_campaign=ai-copilot-unavailable#configure-an-llm-provider"

    const restored = restoreThread()

    /** Switch to a thread picked from the (EE) Recents list — rehydrates its transcript + pending action. */
    function onSelectThread(threadId: string): void {
        resetDraftTracking()
        loadThread(threadId)
    }

    // `status` gates the composer via `canSend`; keep the lints happy that we read it.
    void status

    // Empty state shows until the first turn produces a message, a proposal, or an error.
    const isEmpty = computed(
        () => messages.value.length === 0 && !pendingConfirmation.value && !error.value && !notice.value,
    )

    // "New chat" resets the conversation - so it's hidden when we're already on a fresh, empty
    // chat with no thread to clear.
    const isFreshChat = computed(() => isEmpty.value && !thread.value)

    // The pending proposal is always the last PROPOSED_ACTION message; the interactive card below the
    // transcript renders it, so CopilotMessage skips it inline (past proposals still render read-only).
    const pendingProposalMessageId = computed(() =>
        pendingConfirmation.value
            ? [...messages.value].reverse().find((m) => m.type === "PROPOSED_ACTION")?.id ?? null
            : null,
    )

    // The working indicator (animated Kestra mark) persists across the whole turn, switching movement
    // by phase — "thinking" before any output, "answering" while tokens stream, an "end" gather when
    // the turn closes. It stays hidden while a tool runs — the tool strip owns that UI.
    const lastMessage = computed(() => messages.value[messages.value.length - 1])

    // While a turn streams and the latest message is a tool call, that tool is still executing (its
    // result hasn't arrived) — flag it so its strip shows a spinner instead of sitting blank.
    const runningToolCallId = computed(() =>
        streaming.value && lastMessage.value?.type === "TOOL_CALL" ? lastMessage.value.id : null,
    )

    const answering = computed(
        () => streaming.value && lastMessage.value?.role === "ASSISTANT" && lastMessage.value?.type === "TEXT",
    )
    const thinking = computed(() => {
        if (!streaming.value) return false
        const last = lastMessage.value
        if (!last) return true
        if (last.role === "ASSISTANT" && last.type === "TEXT") return false
        if (last.type === "TOOL_CALL") return false
        return true
    })

    // A short window after streaming stops so the "end" gather animation can play before the
    // indicator unmounts. Re-armed to false the moment a new turn starts streaming.
    const ending = ref(false)
    let endTimer: ReturnType<typeof setTimeout> | undefined
    watch(streaming, (now, was) => {
        clearTimeout(endTimer)
        if (was && !now) {
            // Ahead of the cancel guard below: a cancelled turn still spent whatever the provider generated.
            refreshUsage()
            const last = lastMessage.value
            // Stop and New chat also drop `streaming`; the gather is a completion beat, not a cancel beat.
            if (!last || last.type === "CANCELLED") {
                ending.value = false
                return
            }
            ending.value = true
            // Covers the full end sequence: dots gather + mark bloom (~0.7s), a 3s hold, then the fade.
            endTimer = setTimeout(() => (ending.value = false), 4300)
        } else if (now) {
            ending.value = false
        }
    })
    onBeforeUnmount(() => clearTimeout(endTimer))

    const working = computed(() => ending.value || thinking.value || answering.value)
    const workPhase = computed<"thinking" | "answering" | "end">(() =>
        ending.value ? "end" : answering.value ? "answering" : "thinking",
    )

    async function onSubmit(prompt: string): Promise<void> {
        const trackTourTurn = Boolean(miscStore.copilotPromptReadonly)
        if (noProviderConfigured.value) {
            if (trackTourTurn) miscStore.copilotTurnResult = {error: true}
            return
        }
        // A new turn drops the editor's diff preview even before it resolves: `sendChat` already nulls
        // `pendingConfirmation` (self-clearing `pendingConfirmationFlowSource`), but a past draft card
        // stays in the transcript forever with no such reset, so it must be cleared here explicitly.
        mirrorEditorPreview(undefined)
        if (trackTourTurn) {
            miscStore.copilotTurnRunning = true
            miscStore.copilotTurnResult = null
        }
        try {
            await sendChat({
                prompt,
                mode: mode.value,
                additionalContext: scopeToContext(activeScope.value, editorFlowSource.value),
                providerId: selectedProvider.value,
            })
        } finally {
            if (trackTourTurn) {
                miscStore.copilotTurnRunning = false
                const failed = Boolean(unavailable.value || error.value || errorDetail.value || notice.value)
                const latestFlowDraft = [...messages.value].reverse().find(
                    (m) => m.type === "ARTEFACT_DRAFT" && m.draft?.kind === "FLOW",
                )?.draft
                miscStore.copilotTurnResult = failed
                    ? {error: true}
                    : {draftYaml: latestFlowDraft?.yaml, draftId: latestFlowDraft?.draftId}
            }
        }

        // The provider refused the turn: hand the prompt back so nothing the user wrote is lost.
        if (unavailable.value && !composerText.value) {
            composerText.value = prompt
            await nextTick()
            focusActiveComposer()
        }
    }

    /** A suggestion click: send it, or seed the composer when the prompt is one the user has to finish. */
    async function onSuggestion(suggestion: Suggestion): Promise<void> {
        if (suggestion.prefill === undefined) {
            await onSubmit(suggestion.label)
            return
        }
        if (noProviderConfigured.value) return
        composerText.value = suggestion.prefill
        await nextTick()
        focusActiveComposer()
    }

    /** "New chat": same stale-preview reasoning as `onSubmit` — a leftover draft card's preview
     *  otherwise survives into the fresh conversation since `reset()` clears the transcript, not the
     *  editor. */
    function onNewChat(): void {
        mirrorEditorPreview(undefined)
        resetDraftTracking()
        reset()
    }

    // Keep the transcript pinned to the bottom as content arrives: new messages, streamed
    // tokens (last message's content grows), the thinking indicator, or a proposed-action card.
    const bottomAnchor = ref<HTMLElement | null>(null)

    // A primitive that changes on any of those, so the watcher fires without a deep watch.
    const scrollSignal = computed(() => {
        const last = messages.value[messages.value.length - 1]
        return `${messages.value.length}|${last?.content?.length ?? 0}|${pendingConfirmation.value ? 1 : 0}|${working.value ? 1 : 0}`
    })

    watch(scrollSignal, () => nextTick(() => bottomAnchor.value?.scrollIntoView?.({block: "end"})))

    // "Reply to revise": decline the proposal, then hand control back to the composer so the
    // user can type what to change (the next turn re-plans). Focus once the turn resolves and
    // the composer is enabled again.
    const footerComposer = ref<InstanceType<typeof CopilotComposer> | null>(null)
    const focusAfterStop = ref(false)

    function focusActiveComposer(): void {
        (isEmpty.value ? emptyComposer.value : footerComposer.value)?.focus()
    }

    async function onReject(): Promise<void> {
        await confirm("REJECT", undefined, selectedProvider.value)
        await nextTick()
        footerComposer.value?.focus()
    }

    function onStop(): void {
        // Stop only aborts the fetch; canSend flips later in runStream's finally. Focus then,
        // after the textarea is re-enabled — focusing a disabled textarea is a no-op.
        focusAfterStop.value = true
        cancel()
    }

    watch(canSend, async (now) => {
        if (!now || !focusAfterStop.value) return
        focusAfterStop.value = false
        await nextTick()
        focusActiveComposer()
    })

    /** How long the first message waits on the provider list before going out on the backend default. */
    const PROVIDERS_WAIT_MS = 2000

    /** Set on unmount only: `KeepAlive` deactivation deliberately isn't disposal, so a parked send still goes out. */
    let disposed = false

    /** A seed arriving while one is parked on an await is handled once that one finishes, never alongside it. */
    let consuming = false

    // Entry points stash a prompt in miscStore; it's seeded into the composer, or sent straight away when `sendInitialMessage` is set and no turn is in flight.
    async function consumeSeededPrompt(): Promise<void> {
        if (consuming) return
        const seeded = miscStore.copilotPrompt
        if (!seeded) return
        consuming = true
        try {
            await consumeSeeded(seeded)
        } finally {
            consuming = false
        }

        // Same text means the entry point was clicked twice while this run was parked: drop the repeat rather than send it again.
        if (miscStore.copilotPrompt === seeded) clearSeededPrompt()
        else if (miscStore.copilotPrompt) consumeSeededPrompt()
    }

    function clearSeededPrompt(): void {
        miscStore.copilotPrompt = null
        miscStore.copilotThreadTitle = null
        miscStore.copilotNewThread = false
        miscStore.copilotSendInitialMessage = false
    }

    async function consumeSeeded(seeded: string): Promise<void> {
        const newThread = miscStore.copilotNewThread
        const threadTitle = miscStore.copilotThreadTitle
        const sendInitialMessage = miscStore.copilotSendInitialMessage
        clearSeededPrompt()

        // Resetting before the restore lands would be undone by it, and sending before it would fork a second thread.
        if (newThread || sendInitialMessage) await restored
        if (disposed) return

        // EE seeds each fix as its own conversation: drop the active thread (still reachable from
        // the Recents list) and title the thread the seeded turn will create. Never set in OSS,
        // where resetting would discard the only conversation for good.
        if (newThread) {
            if (thread.value || messages.value.length > 0) {
                resetDraftTracking()
                reset()
            }
            nextThreadTitle.value = threadTitle
        }

        // Seeded before the provider wait, so a slow `/ai/providers` never hides the prompt.
        if (miscStore.copilotPromptReadonly) mode.value = "EDIT"
        composerText.value = seeded

        if (sendInitialMessage) {
            // Bounded, so a hanging `/ai/providers` falls back to the backend's default provider instead of never sending.
            let timer: ReturnType<typeof setTimeout> | undefined
            try {
                await Promise.race([providersLoaded, new Promise((resolve) => { timer = setTimeout(resolve, PROVIDERS_WAIT_MS) })])
            } finally {
                clearTimeout(timer)
            }
            if (disposed) return

            if (composerText.value !== seeded) return
            if (canSend.value && !noProviderConfigured.value) {
                composerText.value = ""
                onSubmit(seeded)
                return
            }
        }

        await nextTick()
        focusActiveComposer()
    }

    onMounted(consumeSeededPrompt)
    watch(() => miscStore.copilotPrompt, (value) => {
        if (value) consumeSeededPrompt()
    })

    onBeforeUnmount(() => {
        disposed = true
        cancel()
        // The editor's diff preview must not outlive this panel — e.g. closing the copilot dock
        // while a draft/proposal is still pending.
        mirrorEditorPreview(undefined)
    })
</script>

<style scoped>
    .copilot-chat {
        display: flex;
        flex-direction: column;
        height: 100%;
        min-height: 0;
    }

    .copilot-topbar {
        display: flex;
        /* Figma: pills sit 4px apart in a p-8 row. */
        gap: var(--ks-spacing-1);
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
    }

    /*
        Figma "New chat" / "Recents": compact bg-tag pills — regular 12px label + 16px icon,
        4px gap, px-8. Mirrors the composer mode pill so both controls read as the same family.
    */
    .copilot-topbar-pill {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        /* Solid raised-surface grey (Figma pill ≈ #1d1d21) — reads darker and more
           defined than the translucent bg-tag, consistently across dark themes. */
        background: var(--ks-bg-elevated);
        border: none;
        color: var(--ks-text-primary);
        border-radius: var(--ks-radius-sm);
        font-weight: 400;
        transition: background 0.15s ease, box-shadow 0.15s ease;
    }

    /* Hover feedback so the pills read as interactive. The bg interaction tokens are all
       near-identical dark greys, so a fill change alone is barely visible - pair it with a
       lighter inset ring (border-strong) so the hover clearly reads. */
    .copilot-topbar-pill:hover {
        background: var(--ks-bg-hover-elevated);
        box-shadow: inset 0 0 0 1px var(--ks-border-strong);
    }

    .copilot-empty {
        flex: 1 1 auto;
        min-height: 0;
        display: flex;
        overflow-y: auto;
        padding: var(--ks-spacing-6) var(--ks-spacing-4);
    }

    /* `ui/src/styles/app.css` themes only the WebKit scrollbar, so Firefox needs this to avoid
       a default scrollbar on the copilot surface. Scoped to engines without `::-webkit-scrollbar`
       because Chromium ignores those rules as soon as `scrollbar-color` is set. */
    @supports not selector(::-webkit-scrollbar) {
        .copilot-empty {
            scrollbar-color: var(--ks-border-default) transparent;
        }
    }

    .copilot-provider-alert {
        text-align: start;
    }

    .copilot-provider-body {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        gap: var(--ks-spacing-2);
    }

    @media (pointer: coarse) {
        .copilot-docs-link {
            min-height: 2.75rem;
        }
    }

    .copilot-empty-inner {
        display: flex;
        flex-direction: column;
        align-items: center;
        gap: var(--ks-spacing-4);
        width: 100%;
        max-width: 30rem;
        /* Safe centering: auto margins center the column while free space is positive and collapse
           to 0 once the content overflows, so the top never lands above the scroller's origin the
           way `align-items: center` did (https://github.com/kestra-io/kestra/issues/19777). */
        margin: auto;
    }

    /* The full-page home gives the hero + composer + help more room than the narrow dock. */
    .copilot-chat--page .copilot-empty-inner {
        max-width: 46rem;
    }

    .copilot-artwork {
        display: flex;
        align-items: center;
        justify-content: center;
    }

    .copilot-artwork-img {
        /* 128px per the design spec; no spacing token maps to 8rem, so a raw rem is the fallback. */
        width: 8rem;
        height: 8rem;
    }

    .copilot-empty-title {
        font-weight: 600;
        text-align: center;
    }

    .copilot-suggestions {
        display: flex;
        flex-wrap: wrap;
        gap: var(--ks-spacing-2);
        justify-content: center;
        width: 100%;
    }

    /* Figma "tag-btn": subtle surface pill, subtle border, semibold secondary label. */
    .copilot-suggestion {
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-default);
        color: var(--ks-text-secondary);
        font-weight: 600;
        padding: var(--ks-spacing-2) var(--ks-spacing-4);
        /* Fully-rounded "stadium" pill (rounded-111) — a shape, not a theme radius. */
        border-radius: 999px;
        box-shadow: var(--ks-shadow-element);
    }

    .copilot-suggestion:disabled {
        background: var(--ks-bg-inactive);
        color: var(--ks-text-inactive);
        box-shadow: none;
    }

    /* Wider horizontal breathing room for the transcript; the footer/error keep the same
       inset so bubbles and the composer stay aligned to one gutter. */
    .copilot-body {
        flex: 1 1 auto;
        min-height: 0;
        padding: var(--ks-spacing-3) var(--ks-spacing-5);
    }

    .copilot-banner {
        padding: 0 var(--ks-spacing-5);
    }

    /* Notice text + its retry action share a row; the button is pinned to the right. */
    .copilot-notice-body {
        display: flex;
        width: 100%;
        align-items: center;
        gap: var(--ks-spacing-3);
    }

    .copilot-notice-body > span {
        flex: 1;
    }

    .copilot-notice-body > :last-child {
        flex-shrink: 0;
        margin-left: auto;
    }

    .copilot-footer {
        padding: var(--ks-spacing-3) var(--ks-spacing-5);
        border-top: 1px solid var(--ks-border-subtle);
    }

    /* Page layout: the host surface is full-width so the transcript scroller catches the wheel
       anywhere on the page; each section re-centers its content into the same bounded column the
       page used to be (kestra-io/kestra#18386). The topbar is deliberately left out: its pills
       stay pinned to the left edge of the page instead of floating with the centered column. */
    .copilot-chat--page .copilot-transcript,
    .copilot-chat--page .copilot-tray,
    .copilot-chat--page .copilot-banner,
    .copilot-chat--page .copilot-footer {
        width: 100%;
        max-width: 56rem;
        margin: 0 auto;
    }
</style>
