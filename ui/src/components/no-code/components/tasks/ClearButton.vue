<template>
    <KsButton link type="primary" class="clear-button" :icon="CloseIcon" @click="emit('click')">
        {{ $t("no_code.clearSelection") }}
    </KsButton>
</template>

<script setup lang="ts">
    import CloseIcon from "vue-material-design-icons/Close.vue"
    const emit = defineEmits(["click"])
</script>
