<template>
    <KsAlert
        data-test="task-dict-duplicate-pair-alert"
        v-if="duplicatedKeys?.length"
        :title="$t('duplicate-pair', {label: $t('key'), key: duplicatedKeys[0]})"
        type="error"
        :closable="false"
        class="duplicate-alert"
    />
    <div class="task-collection" :class="{'task-collection--filled': currentValue.length > 0}">
        <template v-if="componentType">
            <Wrapper v-for="(item, index) in currentValue" :key="rowKey(item)" class="item-wrapper">
                <template #tasks>
                    <InputText
                        :ref="el => { if (el) keyInputRefs[index] = el as InstanceType<typeof InputText> }"
                        :modelValue="item[0]"
                        @update:model-value="onKey(index, $event)"
                        noMargin
                        :placeholder="$t('key')"
                        :haveError="duplicatedKeys.includes(item[0])"
                    />
                    <hr>
                    <component
                        ref="valueComponent"
                        :is="componentType"
                        :modelValue="item[1]"
                        @update:model-value="onValueChange(index, $event)"
                        :root="getKey(item[0])"
                        :schema="valueSchema"
                        :required="isRequired(item[0])"
                        :disabled
                        merge
                    />
                    <div class="delete-container">
                        <button data-test="task-dict-remove-item" @click="removeItem(index)" class="remove-entry">
                            {{ te(`no_code.remove.${root}`) ? $t(`no_code.remove.${root}`) : $t('no_code.remove.default') }} <Delete />
                        </button>
                    </div>
                </template>
            </Wrapper>
        </template>
        <template v-else>
            <KsRow v-for="(item, index) in currentValue" :key="rowKey(item)" :gutter="10" class="dict-row" style="align-items: center;" :data-testid="`task-dict-item-${item[0]}-${index}`">
                <KsCol :span="6">
                    <InputText
                        :ref="el => { if (el) keyInputRefs[index] = el as InstanceType<typeof InputText> }"
                        :modelValue="item[0]"
                        @update:model-value="onKey(index, $event)"
                        noMargin
                        :placeholder="$t('key')"
                        :haveError="duplicatedKeys.includes(item[0])"
                        :inputStyle="{minHeight: 'var(--kel-component-size)', padding: '7px 11px'}"
                    />
                </KsCol>
                <KsCol :span="16">
                    <TaskExpression
                        :modelValue="item[1]"
                        @update:model-value="onValueChange(index, $event)"
                        :root="getKey(item[0])"
                        :disabled
                    />
                </KsCol>
                <KsCol :span="2" class="delete">
                    <Delete data-test="task-dict-remove-item" @click="removeItem(index)" />
                </KsCol>
            </KsRow>
        </template>
        <Add v-if="!props.disabled" :to="addTargetName" @add="addItem()" />
    </div>
</template>

<script setup lang="ts">
    import {computed, ref, watch, nextTick, onBeforeUnmount} from "vue"
    import {rowKey, debounce, isDeepEqual} from "@kestra-io/design-system"
    import {useI18n} from "vue-i18n"
    import {Delete} from "../../utils/icons"

    import InputText from "../inputs/InputText.vue"
    import TaskExpression from "./TaskExpression.vue"
    import Add from "../Add.vue"
    import Wrapper from "./Wrapper.vue"
    import {useBlockComponent} from "./useBlockComponent"
    import type {Schema} from "./getTaskComponent"

    const {te} = useI18n()

    defineOptions({
        inheritAttrs: false,
    })

    const props = withDefaults(defineProps<{
        modelValue?: Record<string, unknown> | null;
        schema?: Schema;
        root?: string;
        disabled?: boolean;
    }>(), {
        disabled: false,
        modelValue: () => ({}),
        root: undefined,
        schema: () => ({type: "object"}),
    })

    const {getBlockComponent} = useBlockComponent()

    const addTargetName = computed(() =>
        props.root?.split(".").pop()?.replace(/\[\d+\]$/, "") || undefined)

    // A secret dict masks each value instead of turning the whole map into one masked field.
    const valueSchema = computed<Schema | undefined>(() => {
        const additionalProperties = props.schema?.additionalProperties
        const base = additionalProperties === true ? {} : additionalProperties || undefined
        if (props.schema?.$secret === true) {
            return {...(base ?? {type: "string"}), $secret: true}
        }
        return base
    })

    const componentType = computed(() =>
        valueSchema.value ? getBlockComponent.value(valueSchema.value, props.root) : undefined)

    const currentValue = ref<[string, unknown][]>([])
    const keyInputRefs: Record<number, InstanceType<typeof InputText>> = {}

    let lastEmitted: Record<string, unknown> | undefined

    // Rebuilding on the echo of an emitted value would drop the unfinished rows it leaves out.
    watch(
        () => props.modelValue,
        (newValue) => {
            if(lastEmitted !== undefined && isDeepEqual(newValue, lastEmitted)) {
                return
            }
            lastEmitted = undefined
            currentValue.value = newValue === undefined || newValue === null ? [] : Object.entries(newValue)
        },
        {
            immediate: true,
            deep: true,
        },
    )

    const duplicatedKeys = computed(() => {
        return currentValue.value.map(pair => pair[0])
            .filter(key => key !== "")
            .filter((key, index, self) =>
                self.indexOf(key) !== index,
            )
    })

    const emitUpdate = debounce(function () {
        if(duplicatedKeys.value?.length > 0) {
            return
        }
        lastEmitted = Object.fromEntries(currentValue.value.filter(pair => pair[0] !== "" && pair[1] !== undefined))
        emit("update:modelValue", lastEmitted)
    }, 200)

    // A debounced update still pending when the panel closes would be dropped, losing the user's last edit
    onBeforeUnmount(() => emitUpdate.flush())

    const emit = defineEmits<{
        "update:modelValue": [value: Record<string, unknown>];
    }>()

    function getKey(key: string) {
        if (!props.root) return key
        return key ? `${props.root}.${key}` : props.root
    }

    function isRequired(key: string) {
        return props.schema?.required?.includes(key)
    }

    function onKey(key: number, val: string) {
        currentValue.value[key][0] = val
        emitUpdate()
    }

    function onValueChange(key: number, val: unknown) {
        currentValue.value[key][1] = val
        emitUpdate()
    }

    function removeItem(index: number) {
        currentValue.value.splice(index, 1)
        emitUpdate()
    }

    function addItem() {
        currentValue.value.push(["", undefined])
        const newIndex = currentValue.value.length - 1
        emitUpdate()

        nextTick(() => {
            setTimeout(() => {
                keyInputRefs[newIndex]?.focus()
            }, 100)
        })
    }
</script>

<style scoped src="../../styles/code.css" />
<style scoped>
.task-container{
    margin-bottom: 1rem;
}

.delete-container{
    display: flex;
    align-items: center;
    margin-left: 1rem;
    justify-content: end;
}

.remove-entry{
    color: var(--ks-text-secondary);
    background-color: var(--ks-btn-secondary-bg-default);
    border: none;
    display: flex;
    align-items: center;
    gap: .5rem;
    opacity: 0.7;
    padding: 0;
    height: .75rem;
    &:hover {
        color: var(--ks-text-secondary);
        opacity: 1;
    }
}

.item-wrapper {
    margin: .25rem 0;
    background-color: var(--ks-bg-surface);
}

.duplicate-alert {
    margin-bottom: var(--ks-spacing-2);
}

.dict-row {
    width: 100%;
}

.delete {
    align-self: center;
}
</style>
