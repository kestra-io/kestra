<template>
    <KsSelect
        data-test="plugin-select-no-code-select-default-select"
        v-model="modelValue"
        :placeholder="$te(`no_code.select.${blockType}`) ? $t(`no_code.select.${blockType}`) : $t('no_code.select.default')"
        filterable
        :loading="schemaLoader?.isLoading.value"
        :filterMethod="onFilter"
        clearable
        fitInputWidth
        :fallbackPlacements="['bottom-start', 'top-start']"
        @visible-change="onVisibleChange"
    >
        <KsOption
            v-for="item in renderedTaskModels"
            class="plugin-option"
            :key="item.cls"
            :label="item.cls"
            :value="item.cls"
        >
            <span class="options">
                <TaskIcon
                    v-if="isPluginClass(item?.cls)"
                    :cls="item?.cls"
                    :onlyIcon="true"
                    :loadIcon="pluginsStore.loadIcon"
                />
                <div class="option-content">
                    <div class="cls">{{ item?.cls }}</div>
                    <div v-if="item?.title && item?.title !== item?.cls" class="title">
                        {{ item?.title }}
                    </div>
                </div>
            </span>
        </KsOption>

        <template #prefix>
            <TaskIcon
                v-if="isPluginClass(modelValue)"
                :cls="modelValue"
                :onlyIcon="true"
                :loadIcon="pluginsStore.loadIcon"
            />
        </template>
    </KsSelect>
</template>

<script setup lang="ts">
    import {computed, inject, onBeforeMount, ref, type Ref} from "vue"
    import TaskIcon from "./TaskIcon.vue"
    import {removeRefPrefix, usePluginsStore} from "../../stores/plugins"
    import {
        FULL_SCHEMA_INJECTION_KEY,
        PARENT_PATH_INJECTION_KEY,
        SCHEMA_DEFINITIONS_INJECTION_KEY,
        SCHEMA_LOADER_INJECTION_KEY,
    } from "../no-code/injectionKeys"
    import {getValueAtJsonPath} from "../../utils/utils"
    import {isPluginClass} from "../../utils/pluginUtils"

    const pluginsStore = usePluginsStore()

    interface SchemaNode {
        $deprecated?: boolean;
        $ref?: string;
        allOf?: SchemaNode[];
        anyOf?: SchemaNode[];
        const?: string;
        definitions?: Record<string, SchemaNode>;
        enum?: string[];
        properties?: Record<string, SchemaNode>;
        title?: string;
    }

    const parentPath = inject(PARENT_PATH_INJECTION_KEY, "")
    const fullSchema = inject(FULL_SCHEMA_INJECTION_KEY, ref({definitions: {}, $ref: ""})) as Ref<SchemaNode>
    const rootDefinitions = inject(SCHEMA_DEFINITIONS_INJECTION_KEY, ref({})) as Ref<Record<string, SchemaNode>>
    const schemaLoader = inject(SCHEMA_LOADER_INJECTION_KEY, undefined)

    const blockType = (parentPath.split(".").pop() ?? "").replace(/\[\d+\]$/, "")
    const isPluginBlock = ["tasks", "triggers", "conditions", "taskRunners"].includes(blockType)

    const fieldDefinition = computed<SchemaNode | undefined>(() => {
        if (props.blockSchemaPath.length === 0) {
            console.error("Definition key is required for PluginSelect component")
        }
        return getValueAtJsonPath(fullSchema.value, props.blockSchemaPath) as SchemaNode | undefined
    })

    onBeforeMount(() => {
        if (isPluginBlock) {
            pluginsStore.listWithSubgroup()
        }
        pluginsStore.fetchIcons()
    })

    const allRefs = computed(() => fieldDefinition.value?.anyOf?.map(item => {
        if (item.allOf) {
            // if the item is an allOf, we need to find the first item that has a $ref
            const refItem = item.allOf.find(definition => definition.$ref)
            if (refItem?.$ref) {
                return removeRefPrefix(refItem.$ref)
            }
        }
        return removeRefPrefix(item.$ref)
    }) || [])

    const taskModelsSets = computed(() => {
        return allRefs.value.reduce((acc: Map<string, string>, item: string) => {
            const def = rootDefinitions.value?.[item]

            if (!def || def.$deprecated) {
                return acc
            }

            const consolidatedType = def.allOf
                ? def.allOf.find(definition => definition.properties?.type)?.properties?.type
                : def.properties?.type

            if (consolidatedType?.const) {
                acc.set(consolidatedType.const, def.title ?? consolidatedType.const)
            }

            if (consolidatedType?.enum) {
                const val = consolidatedType.enum[0]

                acc.set(val, def.title ?? val)
            }
            return acc
        }, new Map<string, string>())
    })

    const taskModels = computed(() => {
        const entries = (Array.from(taskModelsSets.value) as [string, string][])
            .map(([cls, title]) => ({cls, title}))

        const unique = Array.from(new Map(entries.map(e => [e.cls, e])).values())
        return unique.sort((a, b) => a.cls.localeCompare(b.cls))
    })
    
    const query = ref("")
    const onFilter = (value: string) => {
        query.value = value ?? ""
    }

    const filteredTaskModels = computed(() => {
        const q = query.value.trim().toLowerCase()
        if (!q) {
            return taskModels.value
        }
        return taskModels.value.filter(({cls}) => cls.toLowerCase().includes(q))
    })

    const hasOpened = ref(false)
    const onVisibleChange = (visible: boolean) => {
        if (visible) hasOpened.value = true
    }

    const renderedTaskModels = computed(() => {
        if (hasOpened.value) return filteredTaskModels.value
        const selected = taskModels.value.find(({cls}) => cls === modelValue.value)
        return selected ? [selected] : []
    })

    const modelValue = defineModel<string | undefined>({default: ""})

    const props = defineProps<{
        blockSchemaPath: string,
    }>()
</script>

<style scoped>
    div.task-icon {
        display: inline-block;
        width: var(--ks-font-size-lg);
        height: var(--ks-font-size-lg);
        margin-right: 1rem;
    }

    .plugin-option {
        height: fit-content;
        line-height: normal;
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
    }

    .options {
        display: flex;
        align-items: center;
        gap: 0.5rem;

        & .task-icon {
            width: 2rem;
            height: 2rem;
        }

        .option-content {
            display: flex;
            flex-direction: column;
            overflow: hidden;
            gap: 0.25rem;

            .cls {
                font-weight: var(--ks-font-weight-semibold);
                line-height: 1.2;
                white-space: normal;
                overflow-wrap: anywhere;
            }

            .title {
                font-size: var(--ks-font-size-xs);
                color: var(--ks-text-secondary);
                line-height: 1.2;
                white-space: normal;
            }
        }
    }

</style>
