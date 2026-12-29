<template>
    <a
        data-test="download-logo-pack-download-logos-link"
        download
        :href="docStore.resourceUrl('kestra-logo-kit.zip')"
    >
        <LinkVariant />   {{ $t('download_logos') }}
    </a>
</template>

<script setup lang="ts">
    import {useDocStore} from "../../stores/doc"
    import LinkVariant from "vue-material-design-icons/LinkVariant.vue"

    const docStore = useDocStore()
</script>