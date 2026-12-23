<template>
    <div class="details">
        <KsButton
            data-test="node-details-back"
            link
            size="small"
            class="back"
            @click="emit('close')"
        >
            <ArrowLeft />
            <span class="label">{{ $t("back") }}</span>
        </KsButton>

        <header class="heading">
            <KsText
                size="large"
                tag="h3"
                class="title"
            >
                {{ shortName }}
            </KsText>
            <span v-if="lifecycle || status" class="statuses">
                <KsTag
                    v-if="lifecycle"
                    :type="lifecycle.type"
                    size="small"
                    round
                    data-test="node-lifecycle"
                >
                    {{ lifecycle.label }}
                </KsTag>
                <span v-if="status" :class="['state', status]" data-test="node-freshness">
                    <KsIcon size="sm" :color="statusColor">
                        <component :is="statusIcon" />
                    </KsIcon>
                    {{ $t(`dependency.dag.status.${status}`) }}
                </span>
            </span>
        </header>

        <Link :node :subtype="node.metadata.subtype" />

        <section v-if="hasUnloadedRelations" class="hub">
            <KsAlert data-test="node-details-dependency-dag-hub-notice-alert" type="warning" :closable="false">
                {{ $t("dependency.dag.hub.notice", {count: totalDegree}) }}
            </KsAlert>
            <KsButton
                v-if="canExpand"
                size="small"
                :loading="loading"
                data-test="expand-hub"
                @click="emit('expand')"
            >
                {{ $t("dependency.dag.hub.expand") }}
            </KsButton>
        </section>

        <dl class="grid">
            <template v-for="row in rows" :key="row.label">
                <dt class="label">
                    {{ row.label }}
                </dt>
                <dd :class="['value', {mono: row.mono}]">
                    <KsDateAgo
                        v-if="row.date"
                        inverted
                        :date="row.value"
                    />
                    <template v-else>
                        {{ row.value }}
                    </template>
                </dd>
            </template>
            <template v-if="tools.length">
                <dt class="label">
                    {{ $t("dependency.dag.tools") }}
                </dt>
                <dd class="value" data-test="node-tools">
                    <AssetTools :tools="tools" />
                </dd>
            </template>
        </dl>

        <section v-if="runs.length" class="runs">
            <h4 class="label">
                {{ $t("dependency.dag.recent_runs") }}
            </h4>

            <RouterLink
                data-test="node-details-run-link"
                v-for="run in runs"
                :key="run.executionId"
                class="run"
                :to="executionRoute(run)"
            >
                <KsExecutionStatus
                    v-if="run.state"
                    :status="run.state"
                    size="small"
                />
                <span class="date">
                    <KsDateAgo
                        inverted
                        :date="run.created"
                    />
                </span>
            </RouterLink>
        </section>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute} from "vue-router"
    import {cardName} from "../utils/cardName"
    import ArrowLeft from "vue-material-design-icons/ArrowLeft.vue"
    import Link from "./Link.vue"
    import AssetTools from "../../assets/AssetTools.vue"
    import {assetTools} from "../../assets/assetTools"
    import {assetTypeLabel} from "../../assets/assetType"
    import {normalizeStatus, statusIconOf, statusColorOf} from "../utils/assetStatus"
    import {ASSET, FLOW} from "../utils/types"
    import type {Types, Node, AssetRun, AssetLifecycle} from "../utils/types"

    const props = defineProps<{
        node: Node;
        loading?: boolean;
    }>()

    const emit = defineEmits<{close: []; expand: []}>()

    const {t} = useI18n({useScope: "global"})
    const route = useRoute()

    const metadata = computed(() => props.node.metadata as {
        subtype: Types;
        displayName?: string;
        assetType?: string;
        producer?: string;
        system?: string;
        updated?: string;
        status?: string;
        runs?: AssetRun[];
        assetMetadata?: Record<string, unknown>;
        collapsed?: boolean;
        totalDegree?: number;
        expandable?: boolean;
        exhausted?: boolean;
        lifecycle?: AssetLifecycle;
    })

    const tools = computed(() => (metadata.value.subtype === ASSET ? assetTools(metadata.value.assetMetadata) : []))

    const shortName = computed(() => cardName(props.node.flow, metadata.value.displayName))

    const isCollapsed = computed(() => Boolean(metadata.value.collapsed))
    const hasUnloadedRelations = computed(() => isCollapsed.value && !metadata.value.exhausted)
    const totalDegree = computed(() => metadata.value.totalDegree ?? 0)
    // `expandable`, not `node.id`: the id falls back to the graph uid once anonymized.
    const canExpand = computed(() => (metadata.value.subtype === ASSET || metadata.value.subtype === FLOW) && Boolean(metadata.value.expandable))

    const lifecycle = computed(() => (metadata.value.subtype === ASSET ? metadata.value.lifecycle : undefined))
    // "Not tracked" next to the status the host gives would read as a second, contradicting status
    const status = computed(() => {
        if (metadata.value.subtype !== ASSET) return undefined
        const freshness = normalizeStatus(metadata.value.status)
        return lifecycle.value && freshness === "unknown" ? undefined : freshness
    })
    const statusIcon = computed(() => statusIconOf(status.value))
    const statusColor = computed(() => statusColorOf(status.value))

    const runs = computed(() => (metadata.value.runs ?? [])
        .filter((run) => run.executionId && run.namespace && run.flowId))

    const rows = computed(() => [
        {
            label: t("dependency.dag.last_update"),
            value: metadata.value.updated,
            date: true,
        },
        {
            label: t("type"),
            value: metadata.value.assetType ? assetTypeLabel(metadata.value.assetType) : undefined,
        },
        {
            label: t("plugins.names"),
            value: metadata.value.producer,
            mono: true,
        },
        {
            label: t("dependency.dag.system"),
            value: metadata.value.system,
        },
        {
            label: t("namespace"),
            value: props.node.namespace,
            mono: true,
        },
    ].filter((row) => Boolean(row.value)))

    const executionRoute = (run: AssetRun) => ({
        name: "executions/update",
        params: {
            tenant: route.params.tenant,
            namespace: run.namespace,
            flowId: run.flowId,
            id: run.executionId,
        },
    })
</script>

<style scoped>
    .details {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        padding: var(--ks-spacing-4);
        font-size: var(--ks-font-size-sm);
        line-height: 1.5;

        .back {
            align-self: flex-start;
            color: var(--ks-text-secondary);

            &:hover {
                color: var(--ks-text-primary);
            }

            .label {
                margin-left: var(--ks-spacing-1);
            }
        }

        .heading {
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: var(--ks-spacing-3);
        }

        .statuses {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-2);
        }

        .title {
            margin: 0;
            word-break: break-all;
        }

        .state {
            --ks-details-status: var(--ks-status-neutral);

            display: inline-flex;
            align-items: center;
            flex-shrink: 0;
            gap: var(--ks-spacing-2);
            padding: var(--ks-spacing-1) var(--ks-spacing-3);
            border: 1px solid color-mix(in srgb, var(--ks-details-status) 40%, transparent);
            border-radius: var(--ks-radius-lg);
            background: color-mix(in srgb, var(--ks-details-status) 12%, transparent);
            color: var(--ks-details-status);
            font-size: var(--ks-font-size-xs);
            font-weight: 600;
            text-transform: uppercase;

            &.fresh {
                --ks-details-status: var(--ks-status-success);
            }

            &.stale {
                --ks-details-status: var(--ks-status-warning);
            }

            &.failed {
                --ks-details-status: var(--ks-status-error);
            }
        }

        .grid {
            display: grid;
            grid-template-columns: 8rem 1fr;
            gap: var(--ks-spacing-2) var(--ks-spacing-3);
            margin: 0;
            padding-top: var(--ks-spacing-3);
            border-top: 1px solid var(--ks-border-subtle);
        }

        .label {
            margin: 0;
            font-size: var(--ks-font-size-xs);
            font-weight: 400;
            color: var(--ks-text-secondary);
        }

        .value {
            margin: 0;
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-primary);
            word-break: break-all;

            &.mono {
                font-family: var(--ks-font-family-mono);
                font-size: var(--ks-font-size-xs);
            }
        }

        .hub {
            display: flex;
            flex-direction: column;
            gap: var(--ks-spacing-2);
            padding-top: var(--ks-spacing-3);
            border-top: 1px solid var(--ks-border-subtle);
        }

        .runs {
            display: flex;
            flex-direction: column;
            gap: var(--ks-spacing-1);
            padding-top: var(--ks-spacing-3);
            border-top: 1px solid var(--ks-border-subtle);

            .label {
                padding-bottom: var(--ks-spacing-1);
            }
        }

        .run {
            display: flex;
            align-items: center;
            justify-content: space-between;
            gap: var(--ks-spacing-3);
            padding: var(--ks-spacing-2);
            border-radius: var(--ks-radius-sm);
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-primary);

            &:hover {
                background: var(--ks-bg-hover);
            }

            .date {
                color: var(--ks-text-secondary);
            }
        }
    }
</style>
