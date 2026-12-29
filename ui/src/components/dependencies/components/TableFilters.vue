<template>
    <section id="filtering">
        <KsSearch
            data-test="table-filters-search"
            v-model="search"
            :placeholder="$t(`dependency.search.placeholders.${assetView ? 'asset' : 'default'}`)"
            class="control"
            clearable
        />

        <KsSelect
            data-test="table-filters-namespace-select"
            v-model="namespace"
            :placeholder="$t('dependency.search.namespace.select')"
            class="control"
            clearable
            filterable
        >
            <KsOption
                v-for="item in namespaces"
                :key="item.value"
                :label="item.label"
                :value="item.value"
            />
        </KsSelect>

        <KsSelect
            v-if="assetView && tools?.length"
            v-model="tool"
            :placeholder="$t('dependency.search.tool.select')"
            clearable
            filterable
            class="control"
            data-test="tool-filter"
        >
            <KsOption
                v-for="item in tools"
                :key="item"
                :label="item"
                :value="item"
            />
        </KsSelect>

        <div class="filter-row">
            <KsSwitch
                data-test="table-filters-flow-switch"
                v-if="assetView"
                v-model="flow"
                size="small"
                :activeText="$t('dependency.search.flow.display')"
            />
            <KsText size="small" class="result-count">{{ shown }} / {{ total }}</KsText>
        </div>
    </section>
</template>

<script setup lang="ts">
    defineProps<{
        assetView: boolean;
        namespaces: {label: string; value: string}[];
        tools?: string[];
        shown: number;
        total: number;
    }>()

    const search = defineModel<string>("search", {required: true})
    const namespace = defineModel<string | undefined>("namespace", {required: true})
    const flow = defineModel<boolean>("flow", {required: true})
    const tool = defineModel<string | undefined>("tool")
</script>

<style scoped>
    section#filtering {
        position: sticky;
        top: 0;
        z-index: 10;
        padding: var(--ks-spacing-4);
        background-color: var(--ks-bg-input);
        border-bottom: 1px solid var(--ks-border-default);

        --ks-select-font-size: var(--ks-font-size-sm);

        & .control {
            margin-bottom: var(--ks-spacing-2);
            font-size: var(--ks-font-size-sm);
        }
    }

    .filter-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);

        .result-count {
            margin-left: auto;
            white-space: nowrap;
            color: var(--ks-text-muted);
        }
    }
</style>
