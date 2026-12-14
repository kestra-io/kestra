/**
 * `useAiChat` — client for the AI Copilot v2 agentic loop (`…/ai/threads`).
 *
 * Owns a single thread's lifecycle and reduces the SSE event stream into a
 * renderable message list. The thread `status` is the single source of truth for
 * what the UI may do next:
 *   - IDLE                  → a new turn may be sent
 *   - RUNNING               → a turn is streaming; composer shows stop (a 2nd turn 409s)
 *   - AWAITING_CONFIRMATION → a proposal is suspended; call `confirm(...)` to resume
 *
 * Non-streaming calls (create/get) go through the `useClient()` facade — not the generated SDK AI
 * endpoints, which differ per edition (the EE SDK doesn't expose thread `create`/`get`); the `chat`
 * and `confirm` turns are POST SSE streams read via `streamSse`.
 */
import {ref, computed, getCurrentScope, onScopeDispose} from "vue"
import {useClient} from "@kestra-io/kestra-sdk"
import type {AgentMessageRole, AgentMessageType, AgentThreadStatus, ApiDecision} from "@kestra-io/kestra-sdk"
import {apiUrl} from "override/utils/route"
import {uid} from "../../../utils/utils"
import {storageKeys} from "../../../utils/constants"
import {handledIf} from "../../../utils/kestraHttp"
import {streamSse, SseHttpError} from "./streamSse"
import {
    AiEvent,
    type ArtefactDraftEvent,
    type ChatTurnRequest,
    type ConfirmActionRequest,
    type CreateThreadRequest,
    type DoneEvent,
    type EmptyTurnReason,
    type ErrorEvent,
    type ProposedActionEvent,
    type ScopeBinding,
    type ThreadDetail,
    type ThreadSummary,
    type TokenEvent,
    type ToolCallEvent,
    type ToolResultEvent,
} from "./types"

/** Locale-agnostic error identifier; the component maps it to `ai.copilot.error.<code>`. */
export type ErrorCode = "turnInProgress" | "turnCap" | "request" | "generic"

/** Locale-agnostic non-error notice identifier; the component maps it to `ai.copilot.notice.<code>`. */
export type NoticeCode = "emptyTurn" | "outputLimit" | "contentFiltered"

/** The notice for each reason the backend gives for an empty turn; anything else falls back to `emptyTurn`. */
const EMPTY_TURN_NOTICES: Partial<Record<EmptyTurnReason, NoticeCode>> = {
    OUTPUT_LIMIT: "outputLimit",
    CONTENT_FILTERED: "contentFiltered",
}

/** A display-only transcript line noting a focus change (a context resource added or removed). */
export interface ContextNotice {
    action: "added" | "removed"
    /** i18n keypath for the resource's type word (e.g. `"flow"` → "Flow"). */
    noun: string
    /** The resource id/value, rendered as a code-styled token. */
    id: string
}

/** A display-only transcript line noting the AI provider/model was switched mid-conversation. */
export interface ModelChangeNotice {
    /** The newly selected provider's display name (e.g. "GPT-5 nano"). */
    label: string
}

/** A message as rendered in the chat transcript (a superset of the wire MessageView). */
export interface ChatMessage {
    /** Local, stable key for v-for. */
    id: string
    role: AgentMessageRole
    /** `"CONTEXT"` and `"MODEL_CHANGED"` are local, display-only transcript lines — never wire types. */
    type: AgentMessageType | "CONTEXT" | "MODEL_CHANGED"
    /** Assistant text; appended to as `token` events arrive. */
    content?: string
    /** The focus change to render; present only on a `"CONTEXT"` line. */
    context?: ContextNotice
    /** The model switch to render; present only on a `"MODEL_CHANGED"` line. */
    modelChange?: ModelChangeNotice
    toolCall?: ToolCallEvent
    toolResult?: ToolResultEvent
    proposedAction?: ProposedActionEvent
    /** The drafted artefact, on ARTEFACT_DRAFT messages. */
    draft?: ArtefactDraftEvent
}

export function useAiChat() {
    const client = useClient()

    const thread = ref<ThreadSummary | null>(null)
    const messages = ref<ChatMessage[]>([])
    const status = ref<AgentThreadStatus>("IDLE")
    const streaming = ref(false)
    /** A translation-key suffix under `ai.copilot.error.*`, or null. Kept locale-agnostic. */
    const error = ref<ErrorCode | null>(null)
    /**
     * The server-supplied failure reason from an SSE `error` event (e.g. "LLM streaming call failed:
     * model not found"). Shown verbatim in preference to the generic `error` code when present.
     */
    const errorDetail = ref<string | null>(null)
    /** A non-error notice (e.g. a turn that produced no output) under `ai.copilot.notice.*`, or null. */
    const notice = ref<NoticeCode | null>(null)
    /** The proposal awaiting a confirm/reject decision, if any. */
    const pendingConfirmation = ref<ProposedActionEvent | null>(null)
    /**
     * True when the last send was refused because the copilot has no provider to run on (503, or 404
     * when the agentic endpoints aren't registered). The refused turn is rolled back, never kept in
     * the transcript, and the flag clears on the next send.
     */
    const unavailable = ref(false)
    /** Title for the next thread created by `ensureThread` (e.g. a seeded "Fix with AI" turn); consumed once. */
    const nextThreadTitle = ref<string | null>(null)

    /** Reference to the assistant bubble currently being streamed into. */
    let activeAssistant: ChatMessage | null = null
    let abort: AbortController | null = null
    /** The last chat/confirm request, so an empty/failed turn can be retried without retyping. */
    let lastTurn: {url: string; body: unknown} | null = null
    /** The reason the backend gave on `done` for a turn without output, for the current stream. */
    let emptyTurnReason: EmptyTurnReason | null = null

    /** True when a new chat turn may be sent. */
    const canSend = computed(() => status.value === "IDLE" && !streaming.value)

    const base = () => `${apiUrl()}/ai/threads`

    // The active thread uid is remembered client-side so the conversation survives a reload
    // (threads are persisted + user-scoped server-side). A stale/foreign uid just 404s → cleared.
    const THREAD_STORAGE_KEY = storageKeys.COPILOT_ACTIVE_THREAD
    const THREAD_IDLE_POLL_MS = 100
    const THREAD_IDLE_POLL_MAX_MS = 1000
    const THREAD_IDLE_WAIT_MS = 10_000
    // Bumped on reset/loadThread/unmount so a Stop that is still waiting for the server to go IDLE
    // does not overwrite a newer conversation's status or keep polling after teardown.
    let idleWaitGeneration = 0
    if (getCurrentScope()) {
        onScopeDispose(() => {
            idleWaitGeneration++
        })
    }
    const rememberThread = (threadUid: string) => {
        try {
            localStorage.setItem(THREAD_STORAGE_KEY, threadUid)
        } catch { /* storage unavailable (private mode) — resume simply won't persist */ }
    }
    const forgetThread = () => {
        try {
            localStorage.removeItem(THREAD_STORAGE_KEY)
        } catch { /* ignore */ }
    }

    /** Creates the thread once and reuses its uid for the rest of the session. */
    async function ensureThread(request: CreateThreadRequest = {}): Promise<ThreadSummary> {
        if (thread.value) return thread.value
        if (nextThreadTitle.value) {
            request = {...request, title: nextThreadTitle.value}
        }
        // The 404 and 503 are kept out of the global error toast: when no AI provider is
        // configured the agentic endpoints (`AiAgentController`, `@Requires` the AiServiceManager
        // bean) aren't registered, so this create 404s, and an unreachable provider 503s — both
        // surfaced as the copilot's own "not sent" alert by sendChat instead.
        const {data} = await client.post<ThreadSummary>(base(), request).catch(e => {
            handledIf(e, [404, 503])
            throw e
        })
        thread.value = data
        status.value = data.status
        nextThreadTitle.value = null
        rememberThread(data.uid)
        return data
    }

    /**
     * Restores the last conversation on mount from the remembered uid. A cleared / other-user /
     * other-tenant thread 404s → we forget it and start empty. No-op if a thread is already active.
     */
    async function restoreThread(): Promise<void> {
        if (thread.value) return
        let storedId: string | null = null
        try {
            storedId = localStorage.getItem(THREAD_STORAGE_KEY)
        } catch { /* storage unavailable */ }
        if (!storedId) return
        try {
            await loadThread(storedId)
        } catch {
            forgetThread()
        }
    }

    /** Rehydrates an existing thread's transcript on reload. Sorts messages by uid. */
    async function loadThread(threadId: string): Promise<void> {
        idleWaitGeneration++
        // An expected 404 is kept out of the global error toast — the
        // thread no longer exists (e.g. an evicted OSS in-memory conversation, or a deleted one) —
        // handled here by forgetting the remembered id and starting a fresh session.
        const response = await client
            .get<ThreadDetail>(`${base()}/${threadId}`)
            .catch((e: unknown) => {
                if (handledIf(e, [404])) return null
                throw e
            })
        if (!response) {
            forgetThread()
            return
        }
        applyThreadDetail(response.data)
    }

    function applyThreadDetail(data: ThreadDetail): void {
        thread.value = {
            uid: data.uid,
            title: data.title,
            mode: data.mode,
            scope: data.scope,
            status: data.status,
            createdAt: "",
            updatedAt: "",
        }
        status.value = data.status
        error.value = null
        errorDetail.value = null
        notice.value = null
        activeAssistant = null
        messages.value = [...data.messages]
            .sort((a, b) => a.uid.localeCompare(b.uid))
            .map((m) => ({
                id: m.uid,
                role: m.role,
                type: m.type,
                content: m.content ?? undefined,
                toolCall: m.toolCall
                    ? {tool: m.toolCall.tool, kind: m.toolCall.kind, family: m.toolCall.family, arguments: m.toolCall.arguments}
                    : undefined,
                // The backend persists the result as an open `Map<String, Object>`, so its shape is stated here.
                toolResult: (m.toolResult as ToolResultEvent | null | undefined) ?? undefined,
                draft: m.draft ?? undefined,
            }))

        // Resume a suspended turn: reconstruct the pending proposal so its confirm card renders again.
        // The backend gives only `pendingConfirmationId`; the summary/held-tool come from the last
        // PROPOSED_ACTION message in the transcript.
        pendingConfirmation.value = data.status === "AWAITING_CONFIRMATION" && data.pendingConfirmationId
            ? proposalFromTranscript(data.pendingConfirmationId)
            : null

        rememberThread(data.uid)
    }

    /** Rebuild a ProposedActionEvent from the persisted PROPOSED_ACTION message + the pending id. */
    function proposalFromTranscript(confirmationId: string): ProposedActionEvent {
        const last = [...messages.value].reverse().find((m) => m.type === "PROPOSED_ACTION")
        return {
            confirmationId,
            summary: last?.content ?? "",
            tool: last?.toolCall?.tool ?? null,
            family: last?.toolCall?.family ?? null,
            arguments: last?.toolCall?.arguments ?? null,
        }
    }

    /** Sends a user turn and streams the response. Creates the thread if needed. */
    async function sendChat(request: ChatTurnRequest): Promise<void> {
        if (!canSend.value) return

        unavailable.value = false

        // Thread creation can fail before any stream starts (e.g. 503 when no AI provider
        // is configured). Surface that as the dedicated "unavailable" flag, not a generic error.
        let active: ThreadSummary
        try {
            active = await ensureThread({mode: request.mode})
        } catch (e) {
            // 503 (provider unreachable) or 404 (agentic endpoints not registered — no provider bean)
            // both mean the copilot can't run: flag it, never redirect the page.
            if (is503(e) || is404(e)) unavailable.value = true
            else error.value = toErrorCode(e)
            return
        }

        error.value = null
        notice.value = null
        pendingConfirmation.value = null
        const countBefore = messages.value.length
        push({id: uid(), role: "USER", type: "TEXT", content: request.prompt})
        await runStream(`${base()}/${active.uid}/chat`, request)

        // The provider refused the turn, so it never happened: drop the prompt from the transcript
        // and let the caller put it back in the composer.
        if (unavailable.value) messages.value.splice(countBefore)
    }

    /** Re-runs the last chat/confirm turn — used by the empty-turn notice to retry without retyping. */
    async function retryLastTurn(): Promise<void> {
        if (!lastTurn || streaming.value) return
        await runStream(lastTurn.url, lastTurn.body)
    }

    /**
     * Resolves a pending proposal. APPROVE resumes & dispatches; REJECT records rejection.
     * The resumed turn runs a fresh model call, so it needs the same `providerId` the chat turn used.
     */
    async function confirm(decision: ApiDecision, reason?: string, providerId?: string): Promise<void> {
        const active = thread.value
        const proposal = pendingConfirmation.value
        if (!active || !proposal) return

        const request: ConfirmActionRequest = {confirmationId: proposal.confirmationId, decision, reason, providerId}
        pendingConfirmation.value = null
        await runStream(`${base()}/${active.uid}/confirm`, request)
    }

    /** Aborts an in-flight stream (stop button, or unmount). */
    function cancel(): void {
        abort?.abort()
    }

    /** Starts a fresh conversation: drops the current thread/transcript back to the empty state. */
    function reset(): void {
        cancel()
        idleWaitGeneration++
        abort = null
        thread.value = null
        messages.value = []
        status.value = "IDLE"
        streaming.value = false
        error.value = null
        errorDetail.value = null
        notice.value = null
        pendingConfirmation.value = null
        unavailable.value = false
        nextThreadTitle.value = null
        activeAssistant = null
        lastTurn = null
        forgetThread()
    }

    /** Shared streaming driver for both chat and confirm turns. */
    async function runStream(url: string, body: unknown): Promise<void> {
        streaming.value = true
        status.value = "RUNNING"
        notice.value = null
        error.value = null
        errorDetail.value = null
        activeAssistant = null
        abort = new AbortController()
        lastTurn = {url, body}
        emptyTurnReason = null
        const countBefore = messages.value.length
        let waitForServerIdle = false

        try {
            await streamSse({url, body, signal: abort.signal, onFrame: reduce})
            // The stream closed cleanly but added nothing to the transcript and left no proposal —
            // e.g. a transient provider hiccup returned only `done`; surface a notice (specific to
            // the reason the backend gave, when it gave one) rather than
            // leaving the panel silent. A streamed error event already surfaces its own reason, so
            // don't stack the empty-turn notice on top of it.
            if (messages.value.length === countBefore && !pendingConfirmation.value && !errorDetail.value && !error.value) {
                notice.value = (emptyTurnReason && EMPTY_TURN_NOTICES[emptyTurnReason]) || "emptyTurn"
            }
        } catch (e) {
            if (isAbortError(e)) {
                // `reset()` nulls `abort` before the fetch rejects, so a New chat does not paint
                // a cancelled marker onto the empty transcript.
                if (abort !== null) {
                    push({id: uid(), role: "SYSTEM", type: "CANCELLED"})
                    waitForServerIdle = true
                }
            } else {
                // 503 mid-stream (provider removed) → the unavailable flag; otherwise a generic error.
                if (is503(e)) unavailable.value = true
                else error.value = toErrorCode(e)
                // A stream error never leaves us in RUNNING; fall back to a safe resting state.
                status.value = "IDLE"
            }
        } finally {
            streaming.value = false
            activeAssistant = null
            abort = null
        }
        if (waitForServerIdle) {
            const threadId = thread.value?.uid
            if (threadId) await awaitServerIdle(threadId)
            else status.value = "IDLE"
        }
    }

    /** Stop aborts the SSE immediately, but abortCancelled only runs after an in-flight catalog.dispatch returns, so Send stays off until GET reports the thread is no longer RUNNING. */
    async function awaitServerIdle(threadId: string): Promise<void> {
        const generation = idleWaitGeneration
        const deadline = Date.now() + THREAD_IDLE_WAIT_MS
        let delayMs = THREAD_IDLE_POLL_MS
        for (;;) {
            if (generation !== idleWaitGeneration || thread.value?.uid !== threadId) return
            try {
                const {data} = await client.get<ThreadDetail>(`${base()}/${threadId}`).catch(e => {
                    handledIf(e, [404])
                    throw e
                })
                if (generation !== idleWaitGeneration || thread.value?.uid !== threadId) return
                if (data.status === "IDLE") {
                    status.value = "IDLE"
                    return
                }
                if (data.status === "AWAITING_CONFIRMATION") {
                    applyThreadDetail(data)
                    return
                }
            } catch (e) {
                if (is404(e)) {
                    if (generation === idleWaitGeneration && thread.value?.uid === threadId) status.value = "IDLE"
                    return
                }
            }
            const remaining = deadline - Date.now()
            if (remaining <= 0) {
                if (generation === idleWaitGeneration && thread.value?.uid === threadId) status.value = "IDLE"
                return
            }
            await new Promise<void>((resolve) => setTimeout(resolve, Math.min(delayMs, remaining)))
            delayMs = Math.min(delayMs * 2, THREAD_IDLE_POLL_MAX_MS)
        }
    }

    /** Reduces one SSE frame into transcript state. */
    function reduce(frame: {event: string; data: unknown}): void {
        switch (frame.event) {
            case AiEvent.TOKEN: {
                const {text} = frame.data as TokenEvent
                if (!activeAssistant) {
                    push({id: uid(), role: "ASSISTANT", type: "TEXT", content: ""})
                    // Hold the reactive array element (not the raw object) so token
                    // appends trigger re-renders through Vue's proxy.
                    activeAssistant = messages.value[messages.value.length - 1]
                }
                activeAssistant.content = (activeAssistant.content ?? "") + text
                break
            }
            case AiEvent.TOOL_CALL: {
                activeAssistant = null
                push({id: uid(), role: "TOOL", type: "TOOL_CALL", toolCall: frame.data as ToolCallEvent})
                break
            }
            case AiEvent.TOOL_RESULT: {
                push({id: uid(), role: "TOOL", type: "TOOL_RESULT", toolResult: frame.data as ToolResultEvent})
                break
            }
            case AiEvent.PROPOSED_ACTION: {
                activeAssistant = null
                const proposal = frame.data as ProposedActionEvent
                pendingConfirmation.value = proposal
                push({id: uid(), role: "ASSISTANT", type: "PROPOSED_ACTION", proposedAction: proposal})
                break
            }
            case AiEvent.ARTEFACT_DRAFT: {
                // A non-mutating artefact card (flow/dashboard/app YAML) rendered inline
                // in the transcript. Ends the current assistant bubble like a tool call does.
                activeAssistant = null
                push({id: uid(), role: "ASSISTANT", type: "ARTEFACT_DRAFT", draft: frame.data as ArtefactDraftEvent})
                break
            }
            case AiEvent.DONE: {
                // The resting state the stream closed into — authoritative.
                const done = frame.data as DoneEvent
                status.value = done.status
                emptyTurnReason = done.reason ?? null
                break
            }
            case AiEvent.ERROR: {
                // A terminal failure delivered mid-stream (e.g. the LLM call failed). Surface the
                // server's reason verbatim and drop back to IDLE; the stream completes right after.
                activeAssistant = null
                const message = (frame.data as ErrorEvent).message
                errorDetail.value = message || null
                if (!message) error.value = "request"
                status.value = "IDLE"
                break
            }
        }
    }

    function push(message: ChatMessage): void {
        messages.value.push(message)
    }

    /**
     * Appends a display-only system line noting a context (focus) change — never a turn, so never sent
     * to the backend or persisted. Suppressed until a conversation has started: before that the context
     * pills already convey the focus, so the empty state stays clean.
     */
    function noteContext(contextNotice: ContextNotice): void {
        if (messages.value.length === 0) return
        push({id: uid(), role: "SYSTEM", type: "CONTEXT", context: contextNotice})
    }

    /**
     * Appends a display-only system line noting the AI provider/model was switched — never a turn,
     * so never sent to the backend or persisted. Suppressed until a conversation has started, same
     * as `noteContext`.
     */
    function noteModelChange(label: string): void {
        if (messages.value.length === 0) return
        push({id: uid(), role: "SYSTEM", type: "MODEL_CHANGED", modelChange: {label}})
    }

    function toErrorCode(e: unknown): ErrorCode {
        if (e instanceof SseHttpError) {
            if (e.status === 409) return "turnInProgress"
            if (e.status === 429) return "turnCap" // thread hit its turn limit — start a new chat
            return "request"
        }
        return "generic"
    }

    /** True when the failure is a 503 — from the SSE stream or the axios thread-create call. */
    function is503(e: unknown): boolean {
        if (e instanceof SseHttpError) return e.status === 503
        return (e as {response?: {status?: number}})?.response?.status === 503
    }

    /**
     * True when the failure is a 404 — the agentic AI endpoints aren't registered because no AI
     * provider is configured (`AiAgentController` is `@Requires(AiServiceManager)`). Treated like a
     * 503 (copilot unavailable) rather than a generic request failure.
     */
    function is404(e: unknown): boolean {
        if (e instanceof SseHttpError) return e.status === 404
        const err = e as {status?: number; response?: {status?: number}}
        return err?.status === 404 || err?.response?.status === 404
    }

    function isAbortError(e: unknown): boolean {
        return (e as {name?: string})?.name === "AbortError"
    }

    return {
        // State — treat as read-only from consumers (mutated only via the actions below).
        // Returned as plain refs (not readonly()) so they bind cleanly to child component
        // props without DeepReadonly friction.
        thread,
        messages,
        status,
        streaming,
        error,
        errorDetail,
        notice,
        pendingConfirmation,
        unavailable,
        canSend,
        nextThreadTitle,
        // actions
        ensureThread,
        loadThread,
        restoreThread,
        sendChat,
        confirm,
        cancel,
        reset,
        retryLastTurn,
        noteContext,
        noteModelChange,
    }
}

export type {ScopeBinding}
