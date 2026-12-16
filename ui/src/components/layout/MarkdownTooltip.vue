<template>
    <span v-if="description">
        <a data-test="markdown-tooltip-help-circle-link" :id="'tooltip-desc-' + id" @click="open()">
            <HelpCircle title="" />
        </a>

        <KsDrawer
            data-test="markdown-tooltip-is-open-drawer"
            v-if="isOpen"
            v-model="isOpen"
            :title="title"
        >
            <KsMarkdown class="markdown-tooltip" :content="description" />
        </KsDrawer>
    </span>
</template>

<script setup lang="ts">
    import {ref} from "vue"
    import HelpCircle from "vue-material-design-icons/HelpCircle.vue"
    import {KsMarkdown} from "@kestra-io/design-system"

    defineProps({
        id: {
            type: String,
            required: true,
        },
        title: {
            type: String,
            default: "",
        },
        description: {
            type: String,
            default: "",
        },
    })

    const isOpen = ref(false)

    const open = (): void => {
        isOpen.value = true
    }
</script>

<style scoped>
    a {
        cursor: pointer;
    }
</style>