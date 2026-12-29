<template>
    <KsButton dashed block class="add-value-btn" @click="emit('add', what)" data-test="add">
        {{
            what
                ? $t("no_code.adding", {what})
                : to
                    ? $t("no_code.adding_to", {what: to})
                    : $t("no_code.adding_default")
        }}
    </KsButton>
</template>

<script setup lang="ts">
    const emit = defineEmits<{
        (e: "add", what: string | undefined): void;
    }>()

    defineProps<{
        what?: string;
        to?: string;
    }>()
</script>
