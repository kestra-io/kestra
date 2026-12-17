<template>
    <div class="ks-password">
        <KsInput
            :modelValue="props.modelValue"
            @update:modelValue="(value: string) => emit('update:modelValue', value)"
            :class="hidden || disabled ? 'ks-password--masked' : ''"
            v-bind="({...filteredProps(), ...$attrs} as KsInputProps)"
            @change="emit('change', $event)"
            autosize
            resize="none"
            type="textarea"
        >
            <template v-if="$slots.prepend" #prepend>
                <slot name="prepend" />
            </template>
            <template v-if="$slots.suffix" #suffix>
                <slot name="suffix" />
            </template>
            <template v-if="$slots.default" #default>
                <slot />
            </template>
        </KsInput>
        <KsButton data-test="ks-password-show" class="hide" link v-if="!disabled && props.modelValue" :aria-label="hidden ? $t('ks_password.show') : $t('ks_password.hide')" :icon="hidden ? EyeOffOutline : EyeOutline" @click="toggle" />
    </div>
</template>

<script setup lang="ts">
    import {ref, watch} from "vue"
    import {useFilteredProps} from "../../utils/filteredProps"
    import type KsInputComponent from "./KsInput.vue"
    import EyeOutline from "vue-material-design-icons/EyeOutline.vue"
    import EyeOffOutline from "vue-material-design-icons/EyeOffOutline.vue"

    defineOptions({inheritAttrs: false})

    type KsInputProps = InstanceType<typeof KsInputComponent>["$props"]

    const props = defineProps<{
        modelValue?: string
        placeholder?: string
        disabled?: boolean
    }>()

    const emit = defineEmits<{
        "update:modelValue": [value: string]
        change: [value: string]
    }>()

    defineSlots<{
        prepend?(): unknown
        suffix?(): unknown
        default?(): unknown
    }>()

    const hidden = ref(true)

    const filteredProps = useFilteredProps(props, ["modelValue"])

    watch(() => props.disabled, newVal => {
        if (newVal) {
            hidden.value = true
        }
    })

    const toggle = () => {
        hidden.value = !hidden.value
        emit("change", props.modelValue ?? "")
    }
</script>

<style scoped>
    @font-face {
        font-family: 'DiscFont';
        src: url('../../assets/fonts/obscure-disc.woff2') format('woff2');
    }

    .ks-password {
        position: relative;
        width: 100%;

        & .hide {
            top: 5px;
            right: 5px;
            position: absolute;
        }
    }

    .ks-password--masked:deep(textarea:not(:placeholder-shown)) {
        font-family: 'DiscFont', serif;
    }
</style>
