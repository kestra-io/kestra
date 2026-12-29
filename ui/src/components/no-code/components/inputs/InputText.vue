<template>
    <span v-if="required" class="required-mark">*</span>
    <label v-if="label" class="label" :for="uid">{{ label }}</label>
    <div class="wrapper" :class="[{'no-margin': props.noMargin}, props.class]">
        <KsInput
            data-test="input-text-input"
            ref="elInputRef"
            :modelValue="(input as string | number | undefined)"
            @update:model-value="input = $event"
            :id="uid"
            :placeholder
            :disabled
            :readonly="readonly"
            :type="(disabled || readonly) ? '' : 'textarea'"
            :autosize="{minRows: 1}"
            :inputStyle="{...(haveError ? {boxShadow: '0 0 6px var(--ks-border-error)'} : {}), ...inputStyle}"
            :suffixIcon="SuffixIcon"
        />
    </div>
</template>

<script setup lang="ts">
    import {useId, computed, useTemplateRef} from "vue"
    import {KsInput} from "@kestra-io/design-system"
    import Lock from "vue-material-design-icons/Lock.vue"

    const SuffixIcon = computed(() => {
        if (props.disabled || props.readonly) {
            return Lock
        }

        return undefined
    })

    defineOptions({inheritAttrs: false})

    const uid = useId()
    const elInputRef = useTemplateRef<InstanceType<typeof KsInput>>("elInputRef")

    const emits = defineEmits(["update:modelValue"])
    const props = defineProps({
        modelValue: {type: [String, Number, Boolean], default: undefined},
        label: {type: String, default: undefined},
        placeholder: {type: String, default: ""},
        required: {type: Boolean, default: false},
        disabled: {type: Boolean, default: false},
        readonly: {type: Boolean, default: false},
        noMargin: {type: Boolean, default: false},
        class: {type: String, default: undefined},
        haveError: {type: Boolean, default: false},
        inputStyle: {type: Object, default: () => ({})},
    })

    const input = computed({
        get: () => props.modelValue,
        set: (value) => {
            emits("update:modelValue", value)
        },
    })

    defineExpose({
        focus: () => {
            elInputRef.value?.focus()
        },
    })
</script>

<style scoped src="../../styles/code.css" />
<style scoped>
.required-mark {
    margin-right: var(--ks-spacing-1);
    color: var(--ks-text-error);
}

.wrapper {
    --ks-input-icon-color: var(--ks-text-inactive);
    width: var(--input-text-width, auto);
    margin-top: var(--ks-spacing-1);
    margin-bottom: var(--ks-spacing-2);
}

.no-margin {
    margin: 0;
}
</style>
