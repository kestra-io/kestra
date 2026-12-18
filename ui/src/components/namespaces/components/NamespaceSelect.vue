<template>
    <KsSelect
        :class="{'fit-text': !fit && !multiple, 'with-tags': multiple && visibleTags.length > 0}"
        v-model="modelValue"
        :multiple
        :singleLineTags="multiple"

        :disabled="readOnly"
        :clearable="clearable"
        :allowCreate="taggable"
        filterable
        remote
        remoteShowSuffix
        :remoteMethod="onSearch"
        :fit="fit"
        :placeholder="placeholder ?? $t('namespaces')"
        :suffixIcon="suffixIcon"
    >
        <template #tag>
            <KsTag
                v-for="value in visibleTags"
                :key="value"
                closable
                @close="modelValue = (modelValue as string[]).filter(v => v !== value) as T"
            >
                <FolderOpenOutline />
                <span class="tag-label" :title="value">{{ value }}</span>
            </KsTag>
            <KsTooltip v-if="hiddenTags.length > 0" placement="top">
                <template #content>
                    <div v-for="value in hiddenTags" :key="value">{{ value }}</div>
                </template>
                <KsTag class="tag-counter">
                    +{{ hiddenTags.length }}
                </KsTag>
            </KsTooltip>
        </template>
        <KsOption
            v-for="item in options"
            :key="item.id"
            :label="item.label"
            :value="item.id"
        />
    </KsSelect>
</template>

<script setup lang="ts" generic="T extends string | string[] = string">
    import {computed, onMounted, watch} from "vue"
    import {useNamespacesStore} from "override/stores/namespaces"
    import FolderOpenOutline from "vue-material-design-icons/FolderOpenOutline.vue"
    import Lock from "vue-material-design-icons/Lock.vue"
    import {defaultNamespace} from "../../../composables/useNamespaces"

    const props = withDefaults(defineProps<{
        modelValue?: T,
        multiple?: boolean,
        readOnly?: boolean,
        clearable?: boolean,
        taggable?: boolean
        placeholder?: string | undefined
        fit?: boolean
        autoDefault?: boolean
        maxVisibleTags?: number
    }>(), {
        multiple: false,
        clearable: true,
        placeholder: undefined,
        autoDefault: true,
        maxVisibleTags: 3,
    })

    const suffixIcon = computed(() => props.readOnly ? Lock : undefined)

    defineOptions({
        inheritAttrs: false,
    })

    // A single select can be cleared; a multiple one always sends its array.
    type Selection = T extends string[] ? T : T | undefined

    const emit = defineEmits<{
        "update:modelValue": [value: Selection]
    }>()

    const modelValue = computed({
        get: () => props.modelValue,
        set: (value) => emit("update:modelValue", value as Selection),
    })

    const namespacesStore = useNamespacesStore()

    const validValues = computed(() =>
        [modelValue.value].flat().filter(Boolean) as string[],
    )

    const visibleTags = computed(() => validValues.value.slice(0, props.maxVisibleTags))

    const hiddenTags = computed(() => validValues.value.slice(props.maxVisibleTags))

    const options = computed(() => {
        return namespacesStore.autocomplete === undefined ? [] : namespacesStore.autocomplete
            .map((value) => {
                return {id: value, label: value}
            })
    })

    const onSearch = (q: string) => {
        namespacesStore.loadAutocomplete(
            {
                q,
                ids: validValues.value,
            },
        )
    }

    watch(() => props.readOnly, (readOnly) => {
        if (!readOnly) {
            namespacesStore.loadAutocomplete({ids: validValues.value})
        }
    }, {immediate: true})

    onMounted(() => {
        if (props.autoDefault && modelValue.value !== null && !modelValue.value?.length) {
            const defaultNamespaceVal = defaultNamespace()
            if (Array.isArray(modelValue.value)) {
                if (defaultNamespaceVal != null) {
                    modelValue.value = [defaultNamespaceVal] as T
                }
            } else {
                modelValue.value = (defaultNamespaceVal ?? modelValue.value) as T
            }
        }
    })
</script>

<style scoped>
    .tag-label {
        max-width: 12.5rem;
        min-width: 5ch;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }

    .tag-counter {
        flex-shrink: 0;
    }

    .with-tags {
        --ks-select-padding: var(--ks-spacing-1) var(--ks-spacing-3) var(--ks-spacing-1) var(--ks-spacing-1);
    }
</style>
