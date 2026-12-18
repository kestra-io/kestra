<template>
    <div class="label-input">
        <div class="label-input-header">
            <div class="label-input-header-content">
                <slot name="header" />
            </div>
            <div class="label-input-header-actions">
                <KsButton data-test="label-input-add-item" class="label-input-add" :icon="Plus" @click="addItem">
                    {{ $t("add label") }}
                </KsButton>
                <slot name="header-end" />
            </div>
        </div>

        <div
            class="label-input-item"
            data-test="label-input-item"
            v-for="(label, index) in locals"
            :key="rowKey(label)"
        >
            <div class="label-input-row">
                <KsInput
                    data-test="label-input-key-input"
                    class="label-input-field"
                    :placeholder="$t('key')"
                    :modelValue="(label.key as string | undefined)"
                    :disabled="existingRows.has(label)"
                    @update:model-value="update(index, $event, 'key')"
                />
                <KsInput
                    data-test="label-input-field-input"
                    class="label-input-field"
                    :placeholder="$t('value')"
                    :modelValue="(label.value as string | undefined)"
                    @update:model-value="update(index, $event, 'value')"
                />
                <KsButton
                    data-test="label-input-remove-item"
                    :icon="Minus"
                    :tooltip="$t('remove label')"
                    @click="removeItem(index)"
                />
            </div>
            <KsText v-if="label.key && !isValidLabelKey(label.key)" type="danger" size="small" data-test="label-key-error">
                {{ $t("invalid label key") }}
            </KsText>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, onMounted, watch} from "vue"
    import {rowKey} from "@kestra-io/design-system"
    import Plus from "vue-material-design-icons/Plus.vue"
    import Minus from "vue-material-design-icons/Minus.vue"
    import {isValidLabelKey, type ExecutionLabelInput} from "../../utils/executionLabels"


    const props = defineProps<{
        labels: ExecutionLabelInput[];
        existingLabels?: ExecutionLabelInput[];
    }>()

    const emit = defineEmits<{
        (e: "update:labels", value: ExecutionLabelInput[]): void;
    }>()

    defineSlots<{
        header?(): unknown
        "header-end"?(): unknown
    }>()

    const locals = ref<ExecutionLabelInput[]>([])
    const existingRows = ref<Set<ExecutionLabelInput>>(new Set())

    const addItem = () => {
        locals.value.push({key: null, value: null})
        emit("update:labels", locals.value)
    }

    const removeItem = (index: number) => {
        locals.value.splice(index, 1)
        emit("update:labels", locals.value)
    }

    const update = (index: number, value: string | number | undefined, prop: keyof ExecutionLabelInput) => {
        locals.value[index][prop] = value !== "" && value !== undefined ? String(value) : null
        emit("update:labels", locals.value)
    }

    const syncFromProps = (labels: ExecutionLabelInput[]) => {
        if (labels.length === 0) {
            locals.value = [{key: null, value: null}]
        } else {
            locals.value = labels
        }
    }

    onMounted(() => {
        if (props.labels.length === 0) {
            addItem()
        } else {
            syncFromProps(props.labels)
            if (locals.value.length === 0) {
                addItem()
            }
        }

        const existingKeys = new Set((props.existingLabels ?? []).map((label) => label.key ?? ""))
        existingRows.value = new Set(
            locals.value
                .filter((label) => label.key != null && existingKeys
                    .has(label.key)),
        )
    })

    watch(
        () => props.labels,
        (labels) => {
            if (labels === locals.value) {
                return
            }
            syncFromProps(labels)
        },
    )
</script>

<style scoped>
    .label-input {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-2);
    }

    .label-input-header {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        margin-bottom: var(--ks-spacing-2);
    }

    .label-input-header-content {
        flex: 1;
        min-width: 0;
    }

    .label-input-header-actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        flex-shrink: 0;
    }

    .label-input-item {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-1);
    }

    .label-input-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .label-input-field {
        flex: 1;
        min-width: 0;
    }
</style>
