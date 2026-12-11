<template>
    <div :class="['card', status, cardState, {retired: data.lifecycle?.retired}]" :data-retired="data.lifecycle?.retired ? true : undefined">
        <Handle type="target" :position="Position.Left" />

        <div class="tile">
            <component
                :is="taskIconComponent"
                v-if="data.iconCls"
                :cls="data.iconCls"
                :icons="pluginsStore.icons"
                :loadIcon="pluginsStore.loadIcon"
                onlyIcon
                class="logo"
            />
            <KsIcon v-else size="sm">
                <component :is="data.isFlow ? Sitemap : PackageVariantClosed" />
            </KsIcon>
        </div>

        <div class="body">
            <div class="title">
                <span class="name" :title="id">{{ data.name }}</span>
                <AssetTools
                    v-if="tools.length"
                    :tools="tools"
                    compact
                    class="tools"
                />
            </div>

            <div v-if="!data.isFlow" class="meta">
                <KsIcon
                    size="sm"
                    class="state"
                    :color="statusColorOf(status)"
                    :tooltip="statusLabel"
                >
                    <component :is="statusIconOf(status)" />
                </KsIcon>
                <span v-if="data.updated" class="age"><KsDateAgo :date="data.updated" /></span>
                <KsText
                    v-else
                    size="small"
                    class="age"
                >{{ statusLabel }}</KsText>
                <KsTag
                    v-if="data.lifecycle"
                    :type="data.lifecycle.type"
                    size="small"
                    truncate
                    class="lifecycle"
                    data-test="asset-node-lifecycle"
                >
                    {{ data.lifecycle.label }}
                </KsTag>
                <KsText
                    v-if="typeName"
                    size="small"
                    class="kind"
                >{{ typeName }}</KsText>
            </div>

            <component
                :is="footer"
                v-if="footer && data.producer"
                :taskType="data.producer"
                :assetId="id"
                :assetType="data.assetType"
                :metadata="data.metadata"
                class="footer"
            />
        </div>

        <Handle type="source" :position="Position.Right" />
    </div>
</template>

<script setup lang="ts">
    import {computed, inject} from "vue"
    import {useI18n} from "vue-i18n"
    import {Handle, Position} from "@xyflow/vue"
    import {useTaskIcon} from "@kestra-io/design-system"
    import Sitemap from "vue-material-design-icons/Sitemap.vue"
    import PackageVariantClosed from "vue-material-design-icons/PackageVariantClosed.vue"
    import {usePluginsStore} from "../../../../stores/plugins"
    import AssetTools from "../../../assets/AssetTools.vue"
    import {assetTools} from "../../../assets/assetTools"
    import {assetTypeLabel} from "../../../assets/assetType"
    import {statusIconOf, statusColorOf, normalizeStatus} from "../../utils/assetStatus"
    import {DAG_SELECTED, DAG_HOVERED, DAG_TRACED, DAG_SHOWN, DAG_CARD_FOOTER} from "../../utils/dagConstants"
    import type {AssetLifecycle} from "../../utils/types"

    const props = defineProps<{
        id: string;
        data: {
            name: string;
            iconCls?: string;
            isFlow?: boolean;
            assetType?: string;
            producer?: string;
            metadata?: Record<string, unknown>;
            status: string;
            updated?: string;
            lifecycle?: AssetLifecycle;
        };
    }>()

    const {t} = useI18n({useScope: "global"})
    const taskIconComponent = useTaskIcon()
    const pluginsStore = usePluginsStore()

    const selected = inject(DAG_SELECTED)
    const hovered = inject(DAG_HOVERED)
    const traced = inject(DAG_TRACED)
    const shown = inject(DAG_SHOWN)
    const footer = inject(DAG_CARD_FOOTER, undefined)

    const status = computed(() => normalizeStatus(props.data.status))
    const tools = computed(() => assetTools(props.data.metadata))
    const typeName = computed(() => (props.data.assetType ? assetTypeLabel(props.data.assetType) : undefined))
    const statusLabel = computed(() => t(`dependency.dag.status.${status.value}`))

    /** One class, not several booleans: the states are exclusive and stacking them clashed. */
    const cardState = computed(() => {
        if (selected?.value === props.id) {
            return "selected"
        }
        if (hovered?.value === props.id) {
            return "hovered"
        }
        if (shown?.value && !shown.value.has(props.id)) {
            return "dimmed"
        }
        if (traced?.value) {
            return traced.value.has(props.id) ? "traced" : "faded"
        }
        return ""
    })
</script>

<style scoped>
    .card {
        --ks-dag-status: var(--ks-status-neutral);

        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        width: var(--ks-dag-card-width);
        height: var(--ks-dag-card-height);
        box-sizing: border-box;
        overflow: hidden;
        padding: var(--ks-spacing-2);
        border: 1px solid var(--ks-border-subtle);
        border-radius: var(--ks-radius-base);
        background: var(--ks-bg-surface);
        box-shadow: 0 0.125rem 0.25rem var(--ks-shadow-surface);
        transition: opacity var(--ks-duration-fast), filter var(--ks-duration-fast), border-color var(--ks-duration-fast);

        &.fresh {
            --ks-dag-status: var(--ks-status-success);
        }

        &.stale {
            --ks-dag-status: var(--ks-status-warning);
        }

        &.failed {
            --ks-dag-status: var(--ks-status-error);
        }

        &.selected {
            border-color: var(--ks-border-focus);
            box-shadow: 0 0 0 1px var(--ks-border-focus);
        }

        &.hovered {
            border-color: var(--ks-border-focus);
        }

        &.traced {
            border-color: var(--ks-border-default);
        }

        &.dimmed {
            opacity: 0.4;
            filter: grayscale(1);
        }

        &.faded {
            opacity: 0.6;
        }

        &.retired {
            background: var(--ks-bg-inactive);
            filter: grayscale(1);
        }

        &.retired .name {
            color: var(--ks-text-muted);
        }

        .tile {
            display: flex;
            align-items: center;
            justify-content: center;
            flex: 0 0 auto;
            width: var(--ks-spacing-7);
            height: var(--ks-spacing-7);
            box-sizing: border-box;
            border: 1px solid color-mix(in srgb, var(--ks-dag-status) 60%, transparent);
            border-radius: var(--ks-radius-lg);
            background: color-mix(in srgb, var(--ks-dag-status) 10%, var(--ks-bg-badge));
            color: var(--ks-dag-status);
        }

        .logo {
            width: var(--ks-spacing-5);
            height: var(--ks-spacing-5);
        }

        .body {
            display: flex;
            flex: 1 1 auto;
            flex-direction: column;
            justify-content: center;
            gap: var(--ks-spacing-1);
            min-width: 0;
        }

        .title {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-2);
            min-width: 0;
        }

        .name {
            flex: 1 1 auto;
            min-width: 0;
            font-family: var(--ks-font-family-mono);
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-primary);
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
        }

        .meta {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-2);
            min-width: 0;
        }

        .state {
            color: var(--ks-dag-status);
            flex: 0 0 auto;
        }

        .age {
            flex: 1 1 auto;
            min-width: 0;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
        }

        .tools {
            flex: 0 0 auto;
        }

        .lifecycle {
            flex: 0 1 auto;
            min-width: 0;
        }

        .kind {
            flex: 0 1 auto;
            min-width: 0;
            max-width: 40%;
            margin-left: auto;
            padding-left: var(--ks-spacing-2);
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-muted);
            overflow: hidden;
            text-overflow: ellipsis;
            white-space: nowrap;
        }

        &.fresh .age {
            color: var(--ks-text-success);
        }

        &.stale .age {
            color: var(--ks-text-warning);
        }

        &.failed .age {
            color: var(--ks-text-error);
        }

        &.stale .tile,
        &.failed .tile {
            border-color: var(--ks-dag-status);
            background: color-mix(in srgb, var(--ks-dag-status) 18%, var(--ks-bg-badge));
        }
    }

    @media (prefers-reduced-motion: reduce) {
        .card {
            transition: none;
        }
    }
</style>