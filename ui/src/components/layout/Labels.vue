<template>
    <span v-if="props.labels.length" class="labels-container" :class="{wrap}">
        <KsCheckTag
            v-for="(label, index) in visibleLabels"
            :key="index"
            :disabled="readOnly"
            :checked="isChecked(label)"
            @change="updateLabel(label)"
            class="label"
            data-test="label"
        >
            <span class="label-text" :title="wrap ? undefined : text(label)">{{ text(label) }}</span>
        </KsCheckTag>
        <KsPopover
            data-test="labels-popover"
            v-if="hiddenLabels.length"
            trigger="click"
            placement="top"
            :width="360"
        >
            <Labels
                :labels="hiddenLabels"
                :readOnly="readOnly"
                :filterType="filterType"
                wrap
                class="labels-popover"
                data-test="labels-overflow-content"
            />
            <template #reference>
                <button
                    type="button"
                    class="label-more"
                    :aria-label="$t('show more labels', {count: hiddenLabels.length})"
                    data-test="labels-overflow"
                >
                    +{{ hiddenLabels.length }}
                </button>
            </template>
        </KsPopover>
    </span>
</template>

<script setup lang="ts">
    import {computed, watch} from "vue"

    import {useRouter, useRoute, type LocationQueryRaw} from "vue-router"
    const router = useRouter()
    const route = useRoute()

    interface Label {
        key?: string;
        value: string;
        /** Replaces the displayed value, keeping the `key:` prefix. */
        display?: string;
        /** Drops the `key:` prefix when false, for a column already titled with the key. */
        keyPrefix?: boolean;
    }

    const props = withDefaults(
        defineProps<{
            labels?: Label[];
            readOnly?: boolean;
            filterType?: "labels" | "metadata" | "type" | "details";
            wrap?: boolean;
            max?: number;
        }>(),
        {
            labels: () => [],
            readOnly: false,
            filterType: "labels",
            wrap: false,
            max: 0,
        },
    )

    // Collapsing a single extra label costs more room than showing it, so `max` is a soft cap:
    // the popover only appears once it hides at least two.
    const overflows = computed(() => props.max > 0 && props.labels.length > props.max + 1)
    const visibleLabels = computed(() => (overflows.value ? props.labels.slice(0, props.max) : props.labels))
    const hiddenLabels = computed(() => (overflows.value ? props.labels.slice(props.max) : []))

    const text = (label: Label) => {
        const value = label.display ?? label.value
        return label.key && label.keyPrefix !== false ? `${label.key}:${value}` : value
    }

    import {decodeSearchParams, type DecodedParam} from "@kestra-io/design-system"
    let query: DecodedParam[] = []
    watch(
        () => route.query,
        (q) => (query = decodeSearchParams(q)),
        {immediate: true},
    )

    const isChecked = (label: Label) => {
        return query.some((l) => {
            if (props.filterType === "type") {
                return l.field === props.filterType && l.operation === "EQUALS" && typeof l.value === "string" && l.value === label.value
            }

            if (typeof l?.value !== "string") return false

            const [key, value] = l.value.split(":")
            return l.field === props.filterType && l.operation === "EQUALS" && key === label.key && value === label.value
        })
    }

    const updateLabel = (label: Label) => {
        const getKey = (key?: string) => (props.filterType === "type"
            ? `filters[${props.filterType}][EQUALS]`
            : `filters[${props.filterType}][EQUALS][${key}]`)

        if (isChecked(label)) {
            const replacementQuery: LocationQueryRaw = {...route.query}
            delete replacementQuery[props.filterType === "type" ? getKey() : getKey(label.key)]
            replacementQuery.page = "1"
            router.replace({query: replacementQuery})
        } else {
            const newQuery: LocationQueryRaw = {...route.query, page: "1"}
            if (props.filterType === "type") {
                newQuery[getKey()] = label.value
            } else {
                newQuery[getKey(label.key)] = label.value
            }
            router.replace({query: newQuery})
        }
    }
</script>

<style scoped>
.label.kel-check-tag,
.label-more {
    background-color: var(--ks-bg-tag);
    color: var(--ks-text-primary);
    font-size: var(--ks-font-size-xs);
    line-height: 1;
    padding: 4px 6px;
    border-radius: 6px;
    font-weight: 400;
    white-space: nowrap;
    display: inline-flex;
    align-items: center;
}

.labels-container {
    display: flex;
    gap: var(--ks-spacing-1);
    overflow: hidden;
    flex-wrap: nowrap;
    min-width: 0;

    &.wrap {
        flex-wrap: wrap;
        overflow: visible;
    }
}

.labels-container:not(.wrap) .label-text {
    display: inline-block;
    max-width: 12rem;
    overflow: hidden;
    text-overflow: ellipsis;
    vertical-align: bottom;
}

.labels-container:not(.wrap) .label.kel-check-tag {
    min-width: 0;
}

.labels-container.wrap .label.kel-check-tag {
    min-width: 0;
    max-width: 100%;
}

.labels-container.wrap .label-text {
    overflow: hidden;
    text-overflow: ellipsis;
}

.label-more {
    flex-shrink: 0;
    border: 0;
    font-family: inherit;
    cursor: pointer;
}

.labels-popover .label.kel-check-tag {
    max-width: 100%;
    white-space: normal;
    overflow-wrap: anywhere;
}

.label.kel-check-tag.is-checked {
    background-color: var(--ks-bg-tag-active);
    color: var(--ks-text-primary);
    font-weight: var(--ks-font-weight-medium);
}
</style>
