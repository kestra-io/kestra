<template>
    <div id="topologyWrapper" v-ks-loading="isLoading" class="vue-flow">
        <KsAlert
            v-if="flowGraph && invalidGraph"
            :title="$t('topology-graph.invalid')"
            type="error"
            class="stale-graph"
            :closable="false"
            data-test="topology-stale-graph"
        >
            {{ $t('topology-graph.invalid_description') }}
        </KsAlert>
        <LowCodeEditor
            v-if="flowGraph"
            :flowGraph="flowGraph"
            :flowId="flowId"
            :namespace="namespace"
            :isReadOnly="isReadOnly"
            :source="flowYaml"
            :isAllowedEdit="isAllowedEdit"
            :expandedSubflows="expandedSubflows"
            remembersLanes
            @loading="loadingState"
            @expand-subflow="onExpandSubflow"
        />
        <div v-else-if="invalidGraph">
            <KsAlert
                data-test="low-code-editor-wrapper-invalid-graph-alert"
                :title="$t('topology-graph.invalid')"
                type="error"
                class="invalid-graph"
                :closable="false"
            >
                {{ $t('topology-graph.invalid_description') }}
            </KsAlert>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import LowCodeEditor from "./LowCodeEditor.vue"
    import {useFlowStore} from "../../stores/flow"
    import {useToast} from "../../utils/toast"

    const flowStore = useFlowStore()
    const toast = useToast()
    const {t} = useI18n()

    function nonEmptyMetadataValue(value: unknown): string | undefined {
        if (typeof value === "string") {
            const trimmed = value.trim()
            return trimmed.length > 0 ? trimmed : undefined
        }
        if (typeof value === "number" || typeof value === "boolean") {
            return String(value)
        }
        return undefined
    }

    const flowYaml = computed(() => flowStore.flowYaml)
    const flowGraph = computed(() => flowStore.flowGraph)
    const invalidGraph = computed(() => flowStore.invalidGraph)
    const flowId = computed<string | undefined>((previous) => {
        if (!flowStore.isCreating) {
            return flowStore.flow?.id
        }
        return nonEmptyMetadataValue(flowStore.flowParsed?.id) ?? previous ?? flowStore.flow?.id
    })
    const namespace = computed<string | undefined>((previous) => {
        if (!flowStore.isCreating) {
            return flowStore.flow?.namespace
        }
        return nonEmptyMetadataValue(flowStore.flowParsed?.namespace) ?? previous ?? flowStore.flow?.namespace
    })
    const expandedSubflows = computed<string[]>(() => flowStore.expandedSubflows)
    const isAllowedEdit = computed(() => flowStore.isAllowedEdit)
    const isReadOnly = computed(() => flowStore.isReadOnly)

    const isLoading = ref(false)

    function loadingState(loading: boolean) {
        isLoading.value = loading
    }

    const onExpandSubflow = async (subflows: string[]) => {
        const previousExpandedSubflows = flowStore.expandedSubflows
        isLoading.value = true
        flowStore.expandedSubflows = subflows
        try {
            await flowStore.fetchGraph()
        } catch (error) {
            flowStore.expandedSubflows = previousExpandedSubflows
            const status = (error as {status?: number}).status
            if (![404, 422].includes(status ?? 0)) {
                toast.error(t("topology-graph.load_error"))
            }
            console.error("Failed to fetch expanded subflow graph:", error)
        } finally {
            isLoading.value = false
        }
    }
</script>

<style scoped>
    .vue-flow {
        height: 100%;
        position: relative;
        --ks-topology-panel-bottom: 2rem;
    }
    .stale-graph {
        position: absolute;
        z-index: 2;
        top: var(--ks-spacing-2);
        left: var(--ks-spacing-2);
        right: var(--ks-spacing-2);
        width: auto;
    }
    .invalid-graph {
        margin: 1rem;
        width: auto;
    }
</style>
