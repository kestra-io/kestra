<template>
    <KsAlert
        data-test="file-preview-form-file-preview-truncated-alert"
        v-if="truncated"
        type="warning"
        :closable="false"
        class="file-preview-alert"
    >
        {{ $t('file preview truncated') }}
    </KsAlert>

    <KsForm class="ks-horizontal max-size file-preview-form">
        <KsFormItem data-test="file-preview-form-row-count-field" :label="$t('row count')">
            <KsSelect
                data-test="file-preview-form-max-rows-select"
                v-model="maxRows"
                filterable
                clearable
                :required="true"
            >
                <KsOption
                    v-for="item in maxPreviewOptions"
                    :key="item"
                    :label="item"
                    :value="item"
                />
            </KsSelect>
        </KsFormItem>

        <KsFormItem data-test="file-preview-form-encoding-field" :label="$t('encoding')">
            <KsSelect
                data-test="file-preview-form-encoding-select"
                v-model="encoding"
                filterable
                clearable
                :required="true"
            >
                <KsOption
                    v-for="item in encodingOptions"
                    :key="item.value"
                    :label="item.label"
                    :value="item.value"
                />
            </KsSelect>
        </KsFormItem>

        <KsFormItem data-test="file-preview-form-preview-view-field" :label="($t('preview.view'))">
            <KsSwitch
                data-test="file-preview-form-force-editor-switch"
                v-model="forceEditor"
                :activeText="$t('preview.force-editor')"
                :inactiveText="$t('preview.auto-view')"
            />
        </KsFormItem>
    </KsForm>
</template>

<script lang="ts" setup>
    import {computed} from "vue"
    import {useMiscStore} from "override/stores/misc"

    const miscStore = useMiscStore()

    const encodingOptions = [
        {value: "UTF-8", label: "UTF-8"},
        {value: "ISO-8859-1", label: "ISO-8859-1/Latin-1"},
        {value: "Cp1250", label: "Windows 1250"},
        {value: "Cp1251", label: "Windows 1251"},
        {value: "Cp1252", label: "Windows 1252"},
        {value: "UTF-16", label: "UTF-16"},
        {value: "Cp500", label: "EBCDIC IBM-500"},
    ] as const

    export type EncodingOption = typeof encodingOptions[number]

    const configPreviewMaxRows = computed((): number => {
        return miscStore.configs?.preview?.max || 5000
    })

    const maxPreviewOptions = computed(() => {
        return [50, 100, 250, 500, 1000, 5000, 10000, 25000, 50000].filter(
            value => value <= configPreviewMaxRows.value,
        )
    })

    const encoding = defineModel<typeof encodingOptions[number]["value"]>("encoding")
    const maxRows = defineModel<number | undefined>("maxRows")
    const forceEditor = defineModel<boolean>("forceEditor")

    defineProps<{
        truncated?: boolean;
    }>()
</script>

<style scoped>
    .file-preview-alert {
        margin-bottom: var(--ks-spacing-2);
    }

    .file-preview-form {
        margin-top: var(--ks-spacing-4);
    }
</style>