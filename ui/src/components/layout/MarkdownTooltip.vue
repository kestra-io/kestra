<template>
    <span v-if="description">
        <el-tooltip
            v-if="hoverPreview"
            placement="top"
            :show-after="200"
        >
            <template #content>
                <div class="markdown-tooltip-preview">
                    <KsMarkdown class="markdown-tooltip" :content="description" />
                    <a
                        class="markdown-tooltip-more"
                        role="button"
                        tabindex="0"
                        @click.stop="open()"
                        @keydown.enter.prevent="open()"
                    >
                        {{ $t("open") }}
                    </a>
                </div>
            </template>
            <a
                :id="'tooltip-desc-' + id"
                role="button"
                tabindex="0"
                @click="open()"
                @keydown.enter.prevent="open()"
            >
                <HelpCircle title="" />
            </a>
        </el-tooltip>

        <a v-else :id="'tooltip-desc-' + id" @click="open()">
            <HelpCircle title="" />
        </a>

        <KsDrawer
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
        hoverPreview: {
            type: Boolean,
            default: false,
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

    .markdown-tooltip-preview {
        max-width: 360px;
        max-height: 200px;
        overflow-y: auto;
    }

    .markdown-tooltip-more {
        display: inline-block;
        margin-top: 0.25rem;
        font-size: 0.75rem;
        text-decoration: underline;
    }
</style>