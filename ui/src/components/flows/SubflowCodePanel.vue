<template>
    <div class="subflow-panel" data-test="subflow-panel">
        <KsNoData
            v-if="!target"
            :title="$t('subflowPanel.emptyTitle')"
            :icon="FileCodeOutlineIcon"
            data-test="subflow-panel-empty"
        >
            {{ $t("subflowPanel.emptyDescription") }}
        </KsNoData>
        <template v-else>
            <header class="subflow-header">
                <div class="subflow-title">
                    <KsText truncated data-test="subflow-panel-title">
                        {{ target.namespace }} / {{ target.flowId }}
                    </KsText>
                    <KsTag size="small" :type="target.revision === undefined ? 'info' : 'warning'" data-test="subflow-panel-revision">
                        {{ revisionLabel }}
                    </KsTag>
                </div>
                <div class="subflow-actions">
                    <KsIconButton
                        :tooltip="$t('subflowPanel.copyFlowId')"
                        :ariaLabel="$t('subflowPanel.copyFlowId')"
                        placement="bottom"
                        data-test="subflow-panel-copy"
                        @click="copyFlowId"
                    >
                        <ContentCopyIcon />
                    </KsIconButton>
                    <KsIconButton
                        :tooltip="$t('refresh')"
                        :ariaLabel="$t('refresh')"
                        placement="bottom"
                        data-test="subflow-panel-refresh"
                        @click="load"
                    >
                        <RefreshIcon />
                    </KsIconButton>
                    <KsIconButton
                        v-if="canOpenInNewTab"
                        :tooltip="$t('common.openInNewTab')"
                        :ariaLabel="$t('common.openInNewTab')"
                        placement="bottom"
                        data-test="subflow-panel-open"
                        @click="openInNewTab"
                    >
                        <OpenInNewIcon />
                    </KsIconButton>
                </div>
            </header>
            <div class="subflow-body">
                <KsSkeleton v-if="state === 'loading'" animated :rows="8" data-test="subflow-panel-loading" />
                <KsAlert
                    v-else-if="state === 'forbidden'"
                    type="warning"
                    :title="$t('subflowPanel.forbiddenTitle')"
                    data-test="subflow-panel-forbidden"
                />
                <KsAlert
                    v-else-if="state === 'notFound'"
                    type="warning"
                    :title="notFoundTitle"
                    data-test="subflow-panel-not-found"
                >
                    <template #action>
                        <KsButton v-if="closeTab" size="small" data-test="subflow-panel-close" @click="closeTab(target)">
                            {{ $t("subflowPanel.closeTab") }}
                        </KsButton>
                    </template>
                </KsAlert>
                <KsAlert
                    v-else-if="state === 'error'"
                    type="error"
                    :title="$t('subflowPanel.errorTitle')"
                    data-test="subflow-panel-error"
                >
                    <template #action>
                        <KsButton size="small" data-test="subflow-panel-retry" @click="load">
                            {{ $t("retry") }}
                        </KsButton>
                    </template>
                </KsAlert>
                <KsEditor
                    v-else
                    v-bind="editorBindings"
                    :path="editorPath"
                    class="subflow-editor"
                    :modelValue="source"
                    lang="yaml"
                    schemaType="flow"
                    :navbar="false"
                    :options="{editor: {padding: {top: 16}}}"
                    readOnly
                    data-test="subflow-panel-editor"
                />
            </div>
        </template>
    </div>
</template>

<script setup lang="ts">
    import {computed, inject, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRouter} from "vue-router"
    import {KsAlert, KsButton, KsEditor, KsIconButton, KsNoData, KsSkeleton, KsTag, KsText} from "@kestra-io/design-system"
    import ContentCopyIcon from "vue-material-design-icons/ContentCopy.vue"
    import FileCodeOutlineIcon from "vue-material-design-icons/FileCodeOutline.vue"
    import OpenInNewIcon from "vue-material-design-icons/OpenInNew.vue"
    import RefreshIcon from "vue-material-design-icons/Refresh.vue"
    import {useFlowStore} from "../../stores/flow"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {toSubflowReference} from "../../services/subflowReferences"
    import {openFlowInNewTab} from "../../utils/openFlow"
    import {latestRequest} from "../../utils/latestRequest"
    import {handled, type KestraHttpError} from "../../utils/kestraHttp"
    import {useToast} from "../../utils/toast"
    import * as Utils from "../../utils/utils"
    import {SUBFLOW_CLOSE_TAB_INJECTION_KEY} from "./subflowPanelKeys"

    type PanelState = "loading" | "loaded" | "forbidden" | "notFound" | "error"

    const props = defineProps<{
        namespace?: string
        flowId?: string
        revision?: number
    }>()

    const {t} = useI18n()
    const router = useRouter()
    const toast = useToast()
    const flowStore = useFlowStore()
    const editorBindings = useEditorBindings()
    const closeTab = inject(SUBFLOW_CLOSE_TAB_INJECTION_KEY, undefined)

    const target = computed(() => toSubflowReference({namespace: props.namespace, flowId: props.flowId, revision: props.revision}))
    const state = ref<PanelState>("loading")
    const source = ref("")
    const loadedRevision = ref<number>()
    const startRequest = latestRequest()

    const editorPath = computed(() => `${target.value?.namespace}@${target.value?.flowId}@${target.value?.revision ?? "latest"}.yaml`)

    const revisionLabel = computed(() => {
        if (target.value?.revision !== undefined) {
            return t("subflowPanel.pinned", {revision: target.value.revision})
        }
        return loadedRevision.value === undefined
            ? t("subflowPanel.latest")
            : t("subflowPanel.latestRevision", {revision: loadedRevision.value})
    })

    const notFoundTitle = computed(() => target.value?.revision === undefined
        ? t("subflowPanel.notFoundTitle")
        : t("subflowPanel.revisionNotFoundTitle", {revision: target.value.revision}))

    function stateFromError(error: KestraHttpError): PanelState {
        if (error.status === 403) return "forbidden"
        if (error.status === 404) return "notFound"
        return "error"
    }

    async function load() {
        const reference = target.value
        if (!reference) return
        const isLatest = startRequest()
        state.value = "loading"
        loadedRevision.value = undefined
        try {
            const flow = await flowStore.loadFlow({
                namespace: reference.namespace,
                id: reference.flowId,
                revision: reference.revision?.toString(),
                store: false,
            })
            if (!isLatest()) return
            source.value = flow.source ?? ""
            loadedRevision.value = flow.revision
            state.value = "loaded"
        } catch (e) {
            const error = e as KestraHttpError
            if (error.status !== 401) handled(error)
            if (!isLatest()) return
            state.value = stateFromError(error)
        }
    }

    async function copyFlowId() {
        if (!target.value) return
        await Utils.copy(target.value.flowId)
        toast.success(t("copied"))
    }

    const canOpenInNewTab = computed(() => target.value?.revision === undefined && state.value !== "forbidden" && state.value !== "notFound")

    function openInNewTab() {
        if (!target.value) return
        openFlowInNewTab({namespace: target.value.namespace, flowId: target.value.flowId, tab: "edit"}, router)
    }

    watch(target, load, {immediate: true})
</script>

<style scoped>
    .subflow-panel {
        display: flex;
        flex-direction: column;
        height: 100%;
        min-height: 0;
    }

    .subflow-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        border-bottom: var(--ks-border-width-thin) solid var(--ks-border-default);
    }

    .subflow-title {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        min-width: 0;
    }

    .subflow-actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        flex-shrink: 0;
    }

    .subflow-body {
        flex: 1;
        min-height: 0;
        display: flex;
        flex-direction: column;
    }

    .subflow-body > :not(.subflow-editor) {
        margin: var(--ks-spacing-3);
    }

    .subflow-editor {
        flex: 1;
        min-height: 0;
    }
</style>
