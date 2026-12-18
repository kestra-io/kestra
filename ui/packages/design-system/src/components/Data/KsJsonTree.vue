<template>
    <div class="json-tree">
        <div
            data-test="ks-json-tree-select"
            v-if="rootLiteral !== undefined"
            class="json-tree__row"
            :style="{'--depth': 0}"
            @click="$emit('select', basePath ?? '', value)"
        >
            <span class="json-tree__gutter">1</span>
            <span class="json-tree__content">
                <span class="json-tree__value" :class="`json-tree__value--${valueType(value)}`">{{ rootLiteral }}</span>
            </span>
        </div>
        <div
            data-test="ks-json-tree-row"
            v-for="(row, index) in rows"
            :key="row.path"
            class="json-tree__row"
            :class="{
                'json-tree__row--selected': row.path === selectedPath,
                'json-tree__row--file': row.file,
            }"
            :style="{'--depth': row.depth}"
            @click="$emit('select', row.path, row.value)"
        >
            <span class="json-tree__gutter">{{ index + 1 }}</span>

            <span class="json-tree__content">
                <button
                    data-test="ks-json-tree-collapse"
                    v-if="row.isExpandable"
                    type="button"
                    class="json-tree__caret"
                    :aria-label="row.isExpanded ? $t('collapse') : $t('expand')"
                    @click.stop="toggle(row.path)"
                >
                    <ChevronDown v-if="row.isExpanded" :size="14" />
                    <ChevronRight v-else :size="14" />
                </button>
                <span v-else class="json-tree__caret-spacer" />

                <span class="json-tree__key">"{{ row.label }}"</span>
                <span class="json-tree__colon">:</span>

                <KsFileTag v-if="row.file" :uri="row.file.uri" :name="row.file.name" />
                <span v-else-if="!row.isExpandable" class="json-tree__value" :class="`json-tree__value--${row.type}`">
                    {{ row.display }}
                </span>
                <span
                    data-test="ks-json-tree-preview"
                    v-else-if="!row.isExpanded"
                    class="json-tree__preview"
                    @click="toggle(row.path)"
                >
                    {{ row.display }}
                </span>
            </span>

            <span v-if="$slots.actions" class="json-tree__actions" @click.stop>
                <slot name="actions" :path="row.path" :value="row.value" />
            </span>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import KsFileTag from "./KsFileTag.vue"
    import {isFileUri} from "../../utils/file"

    const {t} = useI18n({useScope: "global"})

    const props = defineProps<{
        value: unknown;
        basePath?: string;
        selectedPath?: string;
        defaultExpanded?: boolean,
    }>()

    defineEmits<{
        (e: "select", path: string, value: unknown): void;
    }>()

    defineSlots<{
        actions?: (props: {path: string; value: unknown}) => unknown;
    }>()

    interface TreeRow {
        path: string;
        depth: number;
        label: string;
        type: string;
        value: unknown;
        display: string;
        isExpandable: boolean;
        isExpanded: boolean;
        /** Set when the leaf is a storage URI, so the row shows a file symbol instead of the URI. */
        file?: {uri: string; name?: string};
    }

    function isValidVariable(key: string): boolean {
        return /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(key)
    }

    function formatStep(key: string): string {
        return isValidVariable(key) ? `.${key}` : `["${key}"]`
    }

    function valueType(value: unknown): string {
        if (value === null) return "null"
        if (Array.isArray(value)) return "array"
        return typeof value
    }

    function isExpandable(value: unknown): boolean {
        if (value === null || typeof value !== "object") return false
        return Array.isArray(value)
            ? value.length > 0
            : Object.keys(value as object).length > 0
    }

    function leafDisplay(value: unknown): string {
        if (value === null) return "null"
        if (typeof value === "string") return `"${value}"`
        // `String({})` is `[object Object]` and `String([])` is empty.
        if (Array.isArray(value)) return "[]"
        if (typeof value === "object") return "{}"
        return String(value)
    }

    function collapsedPreview(value: unknown): string {
        if (Array.isArray(value)) {
            return value.length === 1
                ? t("variable_explorer.one_item")
                : t("variable_explorer.n_items", {count: value.length})
        }
        const count = Object.keys(value as object).length
        return count === 1
            ? t("variable_explorer.one_key")
            : t("variable_explorer.n_keys", {count})
    }

    // Paths the user has manually toggled away from the default expansion state.
    const expanded = ref<Set<string>>(new Set())

    // Reset the toggle state whenever a brand new value is explored.
    watch(
        () => props.value,
        () => {
            expanded.value = new Set()
        },
    )

    function toggle(path: string) {
        const next = new Set(expanded.value)
        if (next.has(path)) {
            next.delete(path)
        } else {
            next.add(path)
        }
        expanded.value = next
    }

    function isExpanded(path: string): boolean {
        const defaultExpanded = props.defaultExpanded ?? true
        return expanded.value.has(path) ? !defaultExpanded : defaultExpanded
    }

    function buildRows(value: unknown, path: string, depth: number, rows: TreeRow[]) {
        const isArray = Array.isArray(value)
        const entries: [string, unknown][] = isArray
            ? value.map((item, index) => [String(index), item])
            : Object.entries(value as Record<string, unknown>)

        for (const [key, child] of entries) {
            const childPath = `${path}${formatStep(key)}`
            const expandable = isExpandable(child)
            const rowExpanded = expandable && isExpanded(childPath)

            rows.push({
                path: childPath,
                depth,
                label: key,
                type: valueType(child),
                value: child,
                display: expandable ? collapsedPreview(child) : leafDisplay(child),
                isExpandable: expandable,
                isExpanded: rowExpanded,
                // An array index is no name, so those rows fall back to the URI's own segment.
                file: isFileUri(child) ? {uri: child, name: isArray ? undefined : key} : undefined,
            })

            if (rowExpanded) {
                buildRows(child, childPath, depth + 1, rows)
            }
        }
    }

    const rows = computed<TreeRow[]>(() => {
        const value = props.value
        if (value === null || typeof value !== "object") {
            return []
        }
        const result: TreeRow[] = []
        buildRows(value, props.basePath ?? "", 0, result)
        return result
    })

    /** An empty root yields no rows, so the literal is rendered instead of nothing. */
    const rootLiteral = computed<string | undefined>(() =>
        !rows.value.length && props.value !== null && typeof props.value === "object"
            ? leafDisplay(props.value)
            : undefined,
    )
</script>

<style scoped>
.json-tree {
    font-family: var(--ks-font-family-mono);
    font-size: var(--ks-font-size-sm);
    line-height: 1.6;
    padding: var(--ks-spacing-2) 0;
}

.json-tree__row {
    display: flex;
    align-items: flex-start;
    cursor: pointer;

    &:hover {
        background-color: var(--ks-border-default);
    }
}

.json-tree__actions {
    display: inline-flex;
    flex: 0 0 auto;
    margin-left: auto;
    padding: 0 var(--ks-spacing-2);
    opacity: 0;
}

.json-tree__row:hover .json-tree__actions,
.json-tree__row:focus-within .json-tree__actions {
    opacity: 1;
}

@media (hover: none) {
    .json-tree__actions {
        opacity: 1;
    }
}

.json-tree__row--selected {
    background-color: var(--ks-border-default);
}

.json-tree__row--file + .json-tree__row--file {
    margin-top: var(--ks-spacing-2);
}

.json-tree__gutter {
    flex: 0 0 auto;
    width: 2.5rem;
    padding-right: var(--ks-spacing-3);
    text-align: right;
    color: var(--ks-text-secondary);
    user-select: none;
}

.json-tree__content {
    display: flex;
    align-items: center;
    min-width: 0;
    padding-left: calc(var(--depth) * var(--ks-spacing-4));
}

.json-tree__caret {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 1rem;
    height: 1rem;
    padding: 0;
    border: none;
    background: transparent;
    cursor: pointer;
    color: var(--ks-text-secondary);
}

.json-tree__caret-spacer {
    display: inline-block;
    width: 1rem;
}

.json-tree__key {
    color: var(--ks-text-primary);
}

.json-tree__colon {
    color: var(--ks-text-secondary);
    margin-right: var(--ks-spacing-2);
}

.json-tree__preview {
    color: var(--ks-text-secondary);
}

.json-tree__value {
    word-break: break-word;
}

.json-tree__value--string {
    color: var(--ks-text-success);
}

.json-tree__value--number,
.json-tree__value--boolean {
    color: var(--ks-text-info);
}

.json-tree__value--null {
    color: var(--ks-text-secondary);
    font-style: italic;
}
</style>
