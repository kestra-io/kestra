<template>
    <KsButton
        data-test="file-preview-drawer-selected-preview"
        size="small"
        type="primary"
        :icon="EyeOutline"
        @click="selectedPreview = value; isPreviewOpen = true"
        :disabled="isZipFile"
    >
        {{ $t("preview.label") }}
    </KsButton>
    <KsDrawer
        data-test="file-preview-drawer-is-preview-open-drawer"
        v-if="selectedPreview === value"
        v-model="isPreviewOpen"
    >
        <template #header>
            {{ $t("preview.label") }}
        </template>
        <template #default>
            <FilePreview 
                v-if="executionId"
                :path="value"
                :executionId="executionId"
            />
        </template>
    </KsDrawer>
</template>

<script setup lang="ts">
    import {ref, computed} from "vue"
    import EyeOutline from "vue-material-design-icons/EyeOutline.vue"
    import FilePreview from "./FilePreview.vue"

    const props = defineProps({
        value: {
            type: String,
            required: true,
        },
        executionId: {
            type: String,
            required: false,
            default: undefined,
        },
    })

    const isPreviewOpen = ref(false)
    const selectedPreview = ref<string | null>(null)

    const isZipFile = computed(() => {
        return props.value?.toLowerCase().endsWith(".zip")
    })


</script>