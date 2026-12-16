<template>
    <div :class="{'embed-top': showEmbed}">
        <KsRow class="filter-row" :class="{spaced: !showEmbed && !inline}" justify="center">
            <KsFilter
                class="filter"
                :configuration="blueprintFilter"
                :buttons="{
                    savedFilters: {shown: false},
                    tableOptions: {shown: false}
                }"
                :tableOptions="{
                    chart: {shown: false},
                    columns: {shown: false},
                    refresh: {shown: false}
                }"
                searchInputFullWidth
                @search="emit('search', $event)"
            />
            <slot v-if="showEmbed" name="beside-search" />
        </KsRow>

        <div v-if="showEmbed && tagList.length" class="embed-tag-pills">
            <KsCheckTag
                data-test="blueprints-filter-bar-blueprints-all-check-tag"
                pill
                :checked="modelValue.length === 0"
                @change="emit('update:modelValue', [])"
            >
                {{ $t("blueprints.all") }}
            </KsCheckTag>

            <KsCheckTag
                data-test="blueprints-filter-bar-check-tag"
                v-for="tag in tagList"
                :key="tag.id"
                pill
                :checked="modelValue.includes(tag.id)"
                @change="toggleTag(tag.id)"
            >
                {{ tag.name }}
            </KsCheckTag>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {KsFilter} from "@kestra-io/design-system"
    import {useBlueprintFilter} from "../../filter/configurations/blueprintFilter"
    import type {BlueprintTag} from "../../../stores/blueprints"

    const props = defineProps<{
        embed: boolean;
        system: boolean;
        tags?: Record<string, BlueprintTag>;
        modelValue: string[];
        inline?: boolean;
    }>()

    const emit = defineEmits<{
        search: [query: string];
        "update:modelValue": [value: string[]];
    }>()

    const blueprintFilter = useBlueprintFilter()

    const showEmbed = computed(() => props.embed && !props.system)
    const tagList = computed(() => Object.values(props.tags ?? {}))

    const toggleTag = (id: string) => {
        const isOnlySelected = props.modelValue.length === 1 && props.modelValue[0] === id
        emit("update:modelValue", isOnlySelected ? [] : [id])
    }
</script>

<style scoped>
    .spaced {
        margin-bottom: var(--ks-spacing-4);
    }

    .embed-top {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        margin-inline: calc(var(--ks-data-table-gutter) * -1);
        padding: var(--ks-spacing-5) 1.25rem;
        border-bottom: 1px solid var(--ks-border-default);

        .filter-row {
            flex-wrap: nowrap;
            align-items: center;
            gap: var(--ks-spacing-3);

            .filter {
                flex: 1;
                min-width: 0;
                margin-bottom: 0;
            }
        }
    }

    .embed-tag-pills {
        display: flex;
        flex-wrap: wrap;
        gap: var(--ks-spacing-2);
    }
</style>
