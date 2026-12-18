<template>
    <span />
</template>
<script setup lang="ts">
    defineProps({
        permission: {
            type: String,
            required: true,
        },
        type: {
            type: String,
            default: undefined,
        },
        detail: {
            type: Object,
            required: true,
        },
        stacked: {
            type: Boolean,
            default: false,
        },
    })
</script>
