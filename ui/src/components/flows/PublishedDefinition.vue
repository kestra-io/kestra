<template>
    <section v-if="published" class="published-definition" :class="{side}" data-test="published-definition">
        <header>
            <div class="heading">
                <h2 class="title">{{ $t("published_definition.title") }}</h2>
                <KsTag data-test="published-definition-revision">
                    {{ $t("published_definition.revision", {revision: published.revision}) }}
                </KsTag>
            </div>
            <div class="actions">
                <KsSegmented v-if="!isCollapsed" v-model="view" size="small" :options="viewOptions" />
                <KsIconButton
                    v-if="!side"
                    :aria-label="$t(collapsed ? 'expand' : 'collapse')"
                    :tooltip="$t(collapsed ? 'expand' : 'collapse')"
                    data-test="published-definition-toggle"
                    @click="collapsed = !collapsed"
                >
                    <ChevronDown v-if="collapsed" />
                    <ChevronUp v-else />
                </KsIconButton>
            </div>
        </header>

        <KsAlert
            v-if="hasDraft"
            type="info"
            fill
            :closable="false"
            :title="$t('published_definition.draft_pending', {revision: published.revision})"
            data-test="published-definition-draft"
        >
            <template #action>
                <KsButton :tag="RouterLink" :to="{name: 'flows/update/edit', params: route.params}">
                    {{ $t("published_definition.open_draft") }}
                </KsButton>
            </template>
        </KsAlert>

        <div v-if="!isCollapsed" v-ks-loading="view === 'topology' && !graph && !graphError" class="body">
            <KsEditor
                v-if="view === 'source'"
                v-bind="editorBindings"
                lang="yaml"
                readOnly
                :navbar="false"
                :options="EDITOR_OPTIONS"
                :modelValue="published.source"
            />
            <KsAlert
                v-else-if="graphError"
                type="warning"
                :closable="false"
                :title="$t('published_definition.graph_error')"
            />
            <Topology
                v-else-if="graph"
                :id="topologyId"
                :isHorizontal="!side"
                :source="published.source ?? ''"
                :flowGraph="graph"
                :flowId="published.id"
                :namespace="published.namespace"
                :icons="pluginsStore.icons"
                :loadIcon="pluginsStore.loadIcon"
            />
        </div>
    </section>
</template>

<script setup lang="ts">
    import {computed, defineAsyncComponent, onMounted, ref, useId, watch} from "vue"
    import {RouterLink, useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useLocalStorage} from "@vueuse/core"
    import {KsEditor} from "@kestra-io/design-system"
    import type {FlowGraph} from "@kestra-io/topology"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import ChevronUp from "vue-material-design-icons/ChevronUp.vue"

    import {useFlowStore, type FlowRevision} from "../../stores/flow"
    import {usePluginsStore} from "../../stores/plugins"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {storageKeys} from "../../utils/constants"

    const Topology = defineAsyncComponent(() => import("@kestra-io/topology").then(m => m.Topology))

    const EDITOR_OPTIONS = {fullHeight: true}

    const {t} = useI18n()
    const route = useRoute()
    const flowStore = useFlowStore()
    const pluginsStore = usePluginsStore()
    const editorBindings = useEditorBindings()
    const topologyId = `published-definition-${useId()}`

    const props = defineProps<{side?: boolean}>()

    const collapsed = useLocalStorage(storageKeys.FLOW_OVERVIEW_DEFINITION_COLLAPSED, false)
    const isCollapsed = computed(() => !props.side && collapsed.value)
    // Until the reader picks a view here, it follows their editor preference: only an explicit YAML choice opens on the source.
    const preferredView = localStorage.getItem(storageKeys.EDITOR_VIEW_TYPE) === "YAML" ? "source" : "topology"
    const view = useLocalStorage<"topology" | "source">(storageKeys.FLOW_OVERVIEW_DEFINITION_VIEW, preferredView, {writeDefaults: false})
    const viewOptions = computed(() => [
        {label: t("topology"), value: "topology"},
        {label: t("source"), value: "source"},
    ])

    const published = ref<FlowRevision>()
    const graph = ref<FlowGraph>()
    const graphError = ref(false)

    const flow = computed(() => flowStore.flow)
    const hasDraft = computed(() => Boolean(flow.value?.draft))
    const headKey = computed(() => flow.value?.id ? `${flow.value.namespace}/${flow.value.id}/${flow.value.revision}/${flow.value.draft}` : undefined)

    watch(headKey, async (key) => {
        const head = flow.value
        published.value = undefined
        if (!key || !head) return
        const revision = head.draft
            ? (await flowStore.loadRevisions({namespace: head.namespace, id: head.id, store: false})).findLast(r => !r.draft)
            : head as FlowRevision
        if (key === headKey.value) published.value = revision
    }, {immediate: true})

    watch(() => (isCollapsed.value || view.value !== "topology" ? undefined : published.value), async (target) => {
        if (!target?.source) return
        graph.value = undefined
        graphError.value = false
        try {
            const loaded = await flowStore.getGraphFromSourceResponse({flow: target.source})
            if (target === published.value) graph.value = loaded
        } catch {
            graphError.value = true
        }
    }, {immediate: true})

    onMounted(() => pluginsStore.fetchIcons())
</script>

<style scoped>
    .published-definition {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-3);
        margin: 0 var(--ks-spacing-6) var(--ks-spacing-4);
        padding: var(--ks-spacing-4);
        background: var(--ks-bg-surface);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        box-shadow: 0 2px 4px 0 var(--ks-shadow-element);
    }

    .published-definition.side {
        height: calc(100% - var(--ks-spacing-4));
        margin: 0 0 0 var(--ks-spacing-6);

        .body {
            flex: 1;
            height: auto;
        }
    }

    header,
    .heading,
    .actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
    }

    header {
        justify-content: space-between;
    }

    .title {
        margin: 0;
        font-size: var(--ks-font-size-lg);
        font-weight: var(--ks-font-weight-semibold);
        color: var(--ks-text-primary);
    }

    .body {
        position: relative;
        height: 20rem;
        overflow: hidden;
        border: 1px solid var(--ks-border-subtle);
        border-radius: var(--ks-radius-sm);
    }
</style>
