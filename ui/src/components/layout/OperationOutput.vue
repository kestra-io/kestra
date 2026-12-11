<template>
    <div class="output" data-test="operation-output">
        <dl v-if="fields.length > 0" class="fields" data-test="operation-output-fields">
            <template v-for="field in fields" :key="field.key">
                <dt>{{ humanizeKey(field.key) }}</dt>
                <dd>
                    <KsDateAgo
                        v-if="isInstant(field.value)"
                        :date="field.value"
                        format="L LTS"
                        inverted
                    />
                    <template v-else>
                        {{ cellText(field.value) }}
                    </template>
                </dd>
            </template>
        </dl>

        <section v-for="list in tables" :key="list.key" class="list">
            <h5>{{ humanizeKey(list.key) }} ({{ list.rows.length }})</h5>
            <KsTable :data="list.rows" :defaultSort="{prop: list.columns[0], order: 'ascending'}">
                <KsTableColumn
                    v-for="column in list.columns"
                    :key="column"
                    :prop="column"
                    :label="humanizeKey(column)"
                    sortable
                    showOverflowTooltip
                >
                    <template #default="{row}">
                        {{ cellText(row[column]) }}
                    </template>
                </KsTableColumn>
            </KsTable>
        </section>

        <section v-for="nested in objects" :key="nested.key" class="list">
            <h5>{{ humanizeKey(nested.key) }}</h5>
            <OperationOutput :value="nested.value" />
        </section>
    </div>
</template>

<script setup lang="ts">
    import {computed} from "vue"

    type Row = Record<string, unknown>

    const props = defineProps<{value: Record<string, unknown>}>()

    const ISO_INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/

    function isObject(value: unknown): value is Row {
        return typeof value === "object" && value !== null && !Array.isArray(value)
    }

    function isTable(value: unknown): value is Row[] {
        return Array.isArray(value) && value.length > 0 && value.every(isObject)
    }

    function isInstant(value: unknown): value is string {
        return typeof value === "string" && ISO_INSTANT.test(value)
    }

    function humanizeKey(key: string) {
        const words = key.replace(/([a-z0-9])([A-Z])/g, "$1 $2").replace(/[_-]+/g, " ").toLowerCase()
        return words.charAt(0).toUpperCase() + words.slice(1)
    }

    function cellText(value: unknown): string {
        if (value === null || value === undefined) return ""
        if (Array.isArray(value)) return value.every(item => !isObject(item)) ? value.join(", ") : String(value.length)
        if (isObject(value)) return JSON.stringify(value)
        return String(value)
    }

    const entries = computed(() => Object.entries(props.value).sort(([a], [b]) => a.localeCompare(b)))

    const fields = computed(() => entries.value
        .filter(([, value]) => !isTable(value) && !isObject(value))
        .map(([key, value]) => ({key, value})))

    const tables = computed(() => entries.value
        .filter((entry): entry is [string, Row[]] => isTable(entry[1]))
        .map(([key, rows]) => ({key, rows, columns: [...new Set(rows.flatMap(row => Object.keys(row)))]})))

    const objects = computed(() => entries.value
        .filter((entry): entry is [string, Row] => isObject(entry[1]))
        .map(([key, value]) => ({key, value})))
</script>

<style scoped>
    .output {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
    }

    .fields {
        display: grid;
        grid-template-columns: max-content 1fr;
        gap: var(--ks-spacing-2) var(--ks-spacing-4);
        margin: 0;
        font-size: var(--ks-font-size-sm);

        dt {
            color: var(--ks-text-secondary);
        }

        dd {
            margin: 0;
            color: var(--ks-text-primary);
            overflow-wrap: anywhere;
        }
    }

    .list h5 {
        margin: 0 0 var(--ks-spacing-2);
        font-size: var(--ks-font-size-sm);
        font-weight: var(--ks-font-weight-semibold);
        color: var(--ks-text-primary);
    }
</style>
