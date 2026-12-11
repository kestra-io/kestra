<template>
    <section class="detail" data-test="operation-detail">
        <header class="header">
            <KsIconButton
                data-test="operation-back"
                :aria-label="$t('notifications.operation.backToList')"
                :tooltip="$t('notifications.operation.backToList')"
                @click="$emit('back')"
            >
                <ArrowLeft />
            </KsIconButton>
            <h4>{{ title }}</h4>
            <KsIconButton
                v-if="canExpand"
                data-test="operation-expand"
                :aria-label="$t(expanded ? 'notifications.operation.narrow' : 'notifications.operation.widen')"
                :tooltip="$t(expanded ? 'notifications.operation.narrow' : 'notifications.operation.widen')"
                @click="expanded = !expanded"
            >
                <FullscreenExit v-if="expanded" />
                <Fullscreen v-else />
            </KsIconButton>
        </header>

        <div class="body">
            <KsDateAgo
                className="date"
                :date="notification.createdDate"
                format="L LTS"
                inverted
            />

            <dl v-if="details.length > 0" class="details" data-test="operation-details">
                <template v-for="detail in details" :key="detail.key">
                    <dt>{{ detail.label }}</dt>
                    <dd>{{ detail.value }}</dd>
                </template>
            </dl>

            <div v-if="state" class="toolbar">
                <KsSegmented
                    v-model="view"
                    :options="views"
                    size="small"
                    data-test="operation-view"
                />
                <KsIconButton
                    data-test="operation-copy"
                    :aria-label="$t('copy')"
                    :tooltip="$t('copy')"
                    @click="copyRaw"
                >
                    <ContentCopy />
                </KsIconButton>
            </div>

            <KsEditor
                v-if="view === 'raw' && state"
                v-bind="editorBindings"
                readOnly
                inline
                :navbar="false"
                :modelValue="raw"
                :options="{fullHeight: false}"
                lang="json"
                data-test="operation-raw"
            />

            <template v-else>
                <div v-if="!answered && notification.totalItems" class="progress">
                    <KsProgress
                        :percentage="progressPercentage(notification) ?? 0"
                        :color="progressColor(notification)"
                        :showText="false"
                        :strokeWidth="4"
                    />
                    <p>{{ counts }}</p>
                </div>

                <KsAlert
                    v-if="readError"
                    type="error"
                    :title="$t('notifications.operation.readError')"
                    :closable="false"
                >
                    <KsButton size="small" @click="load">
                        {{ $t('retry') }}
                    </KsButton>
                </KsAlert>

                <KsSkeleton v-else-if="state === undefined" :rows="3" animated />

                <template v-else-if="answered">
                    <div v-if="answer === undefined || answer.outcome === 'PENDING'" class="running">
                        <KsProgress
                            :percentage="50"
                            indeterminate
                            :showText="false"
                            :strokeWidth="4"
                        />
                        <p>{{ $t('notifications.operation.inProgress') }}</p>
                    </div>
                    <KsAlert
                        v-else-if="failure"
                        type="error"
                        :title="failure"
                        :closable="false"
                        data-test="operation-failure"
                    />
                    <OperationOutput v-else-if="output && Object.keys(output).length > 0" :value="output" />
                    <KsNoData v-else :description="$t('notifications.operation.noOutput')" />
                </template>

                <section v-else-if="failedItems.length > 0" class="failures" data-test="operation-failures">
                    <h5>{{ $t('notifications.operation.failedItems') }}</h5>
                    <ul>
                        <li v-for="item in failedItems" :key="item.resourceId">
                            <KsId :value="item.resourceId ?? ''" />
                            <KsText v-if="item.error" type="secondary" size="small">
                                {{ item.error }}
                            </KsText>
                        </li>
                    </ul>
                    <KsText v-if="moreFailedItems > 0" type="secondary" size="small">
                        {{ $t('notifications.operation.moreItems', {count: moreFailedItems}) }}
                    </KsText>
                </section>
            </template>

            <KsButton
                v-if="hasTarget"
                class="target"
                link
                data-test="operation-target"
                @click="$emit('navigate')"
            >
                {{ $t('notifications.operation.showInList') }}
            </KsButton>
        </div>
    </section>
</template>

<script setup lang="ts">
    import {computed, inject, onMounted, onUnmounted, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {copyToClipboard, stringUtils} from "@kestra-io/design-system"
    import {operation as fetchOperation} from "@kestra-io/kestra-sdk/async-operations"
    import type {ApiAsyncOperation} from "@kestra-io/kestra-sdk"
    import ArrowLeft from "vue-material-design-icons/ArrowLeft.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import Fullscreen from "vue-material-design-icons/Fullscreen.vue"
    import FullscreenExit from "vue-material-design-icons/FullscreenExit.vue"
    import {CONTEXT_DRAWER_EXPANDED} from "../contextDrawer"
    import OperationOutput from "./OperationOutput.vue"
    import type {Notification} from "../../stores/notifications"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {humanizeNumber} from "../../utils/filters"
    import {progressColor, progressPercentage} from "../../utils/notificationProgress"
    import {resolveNotificationRoute} from "../../utils/notificationRoute"
    import {notificationTitle} from "../../utils/notificationTitle"
    import {useToast} from "../../utils/toast"

    interface ItemResult {
        status?: "SUCCEEDED" | "FAILED" | "TIMED_OUT" | "EXPIRED"
        output?: {value?: Record<string, unknown>}
        error?: {code?: string, message?: string}
    }

    const MAX_FAILED_ITEMS = 50

    const props = defineProps<{notification: Notification}>()
    defineEmits<{back: [], navigate: []}>()

    const {t, te} = useI18n()
    const drawerExpanded = inject(CONTEXT_DRAWER_EXPANDED, undefined)
    const canExpand = drawerExpanded !== undefined
    const expanded = computed({
        get: () => drawerExpanded?.value ?? false,
        set: (value: boolean) => {
            if (drawerExpanded) drawerExpanded.value = value
        },
    })
    onUnmounted(() => expanded.value = false)

    const state = ref<ApiAsyncOperation>()
    const readError = ref(false)
    const hasTarget = ref(false)
    const editorBindings = useEditorBindings()
    const view = ref<"formatted" | "raw">("formatted")
    const views = computed(() => [
        {label: t("notifications.operation.formatted"), value: "formatted"},
        {label: t("notifications.operation.raw"), value: "raw"},
    ])
    const raw = computed(() => JSON.stringify(state.value, null, 2) ?? "")
    const toast = useToast()

    async function copyRaw() {
        await copyToClipboard(raw.value)
        toast.success(t("copied"))
    }
    let sequence = 0

    const title = computed(() => notificationTitle(props.notification, t, te))

    /** An operation that answers with a value, such as a worker operation, rather than one acting on resources. */
    const answered = computed(() => props.notification.resourceType === "OPERATION")

    const details = computed(() => Object.entries(state.value?.details ?? {}).map(([key, value]) => ({
        key,
        label: te(`notifications.operation.details.${key}`) ? t(`notifications.operation.details.${key}`) : key,
        value: key === "operation" ? stringUtils.afterLastDot(value) : value,
    })))

    const counts = computed(() => {
        const {succeededItems, failedItems, totalItems} = props.notification
        const processed = (succeededItems ?? 0) + (failedItems ?? 0)
        return [
            `${t("notifications.operation.processed", {count: humanizeNumber(String(processed))})} / ${humanizeNumber(String(totalItems ?? 0))}`,
            failedItems && t("notifications.operation.rejected", {count: humanizeNumber(String(failedItems))}),
        ]
            .filter(Boolean)
            .join(" · ")
    })

    const answer = computed(() => state.value?.items?.[0])
    const result = computed(() => answer.value?.result as ItemResult | null | undefined)
    const output = computed(() => result.value?.output?.value)

    const failure = computed(() => {
        if (answer.value?.outcome !== "FAILED" && (!result.value?.status || result.value.status === "SUCCEEDED")) return null

        switch (result.value?.status) {
        case "TIMED_OUT":
            return t("notifications.operation.timedOut")
        case "EXPIRED":
            return t("notifications.operation.expired")
        default:
            return result.value?.error?.message ?? answer.value?.error ?? t("notifications.operation.failed")
        }
    })

    const failedItems = computed(() => answered.value ? [] : state.value?.items ?? [])
    const moreFailedItems = computed(() => (state.value?.total ?? 0) - failedItems.value.length)

    async function load() {
        const operationId = props.notification.referenceId
        if (!operationId) return

        const current = ++sequence
        readError.value = false
        try {
            const loaded = await fetchOperation(answered.value
                ? {operationId, size: 1}
                : {operationId, outcome: "FAILED", size: MAX_FAILED_ITEMS})
            if (current === sequence) state.value = loaded
        } catch {
            if (current === sequence) readError.value = true
        }
    }

    onMounted(async () => {
        hasTarget.value = !answered.value && await resolveNotificationRoute(props.notification) !== null
    })

    watch(() => [props.notification.referenceId, props.notification.updatedDate], load, {immediate: true})
</script>

<style scoped>
    .detail {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        padding: var(--ks-spacing-5) var(--ks-spacing-6) var(--ks-spacing-6);
    }

    .header {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);

        h4 {
            flex: 1;
            min-width: 0;
            margin: 0;
            font-size: var(--ks-font-size-md);
            font-weight: var(--ks-font-weight-semibold);
            color: var(--ks-text-primary);
            overflow-wrap: anywhere;
        }
    }

    .body {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);

        p {
            margin: 0;
        }
    }

    .details {
        display: grid;
        grid-template-columns: max-content 1fr;
        gap: var(--ks-spacing-2) var(--ks-spacing-4);
        margin: 0;

        dd {
            margin: 0;
            color: var(--ks-text-primary);
            overflow-wrap: anywhere;
        }
    }

    .toolbar {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
    }

    .progress,
    .running {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-2);
    }

    .failures {
        h5 {
            margin: 0 0 var(--ks-spacing-2);
            font-size: var(--ks-font-size-sm);
            font-weight: var(--ks-font-weight-semibold);
            color: var(--ks-text-primary);
        }

        ul {
            display: flex;
            flex-direction: column;
            gap: var(--ks-spacing-2);
            margin: 0 0 var(--ks-spacing-2);
            padding: 0;
            list-style: none;
        }

        li {
            display: flex;
            flex-direction: column;
            gap: var(--ks-spacing-1);
        }
    }

    .target {
        align-self: flex-start;
    }
</style>
