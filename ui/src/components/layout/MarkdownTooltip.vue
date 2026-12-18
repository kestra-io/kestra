
<template>
    <span v-if="description">
        <KsPopover
            v-if="hoverPreview"
            v-model:visible="isPreviewOpen"
            :trigger="supportsHover ? 'hover' : 'click'"
            :placement="supportsHover ? 'right' : 'bottom'"
            :width="Math.min(supportsHover ? 320 : 260, windowWidth - 32)"
        >
            <template #reference>
                <button
                    :id="'tooltip-desc-' + id"
                    class="help-icon"
                    type="button"
                    :aria-label="title || 'Description'"
                    :aria-expanded="isPreviewOpen"
                    @click.stop
                    @keydown.enter.stop.prevent="togglePreview()"
                    @keydown.space.stop.prevent="togglePreview()"
                    @keydown.esc.stop="isPreviewOpen = false"
                >
                    <HelpCircle title="" />
                </button>
            </template>

            <div
                ref="previewContainer"
                class="description-preview"
            >
                <div ref="previewContent">
                    <KsMarkdown
                        :content="description"
                        compact
                        dense
                    />
                </div>
            </div>

            <button
                v-if="isOverflowing"
                class="read-more"
                type="button"
                @click.stop="open()"
            >
                Read more
            </button>
        </KsPopover>

        <a
            v-else
            :id="'tooltip-desc-' + id"
            @click="open()"
        >
            <HelpCircle title="" />
        </a>

        <KsDrawer
            data-test="markdown-tooltip-drawer"
            v-if="isOpen"
            v-model="isOpen"
            :title="title"
        >
            <KsMarkdown
                class="markdown-tooltip"
                :content="description"
            />
        </KsDrawer>
    </span>
</template>

<script setup lang="ts">
    import {ref} from "vue"
    import {useMediaQuery, useWindowSize, useResizeObserver} from "@vueuse/core"
    import HelpCircle from "vue-material-design-icons/HelpCircle.vue"
    import {KsMarkdown, KsPopover} from "@kestra-io/design-system"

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
    const isPreviewOpen = ref(false)

    const previewContainer = ref<HTMLElement | null>(null)
    const previewContent = ref<HTMLElement | null>(null)
    const isOverflowing = ref(false)

    const checkOverflow = (): void => {
        const container = previewContainer.value

        isOverflowing.value = container !== null &&
            container.scrollHeight > container.clientHeight
    }

    useResizeObserver(
        [previewContainer, previewContent],
        checkOverflow
    )

    const supportsHover = useMediaQuery(
        "(hover: hover) and (pointer: fine)"
    )

    const {width: windowWidth} = useWindowSize()

    const togglePreview = (): void => {
        isPreviewOpen.value = !isPreviewOpen.value
    }

    const open = (): void => {
        isPreviewOpen.value = false
        isOpen.value = true
    }
</script>

<style scoped>
    a {
        cursor: pointer;
    }

    .help-icon {
        cursor: pointer;
        background: none;
        border: none;
        padding: 0;
        color: inherit;
    }

    .help-icon:focus-visible {
        outline: 2px solid currentColor;
        outline-offset: 3px;
        border-radius: 4px;
    }

    .description-preview {
        max-height: 160px;
        overflow: auto;
    }

    .read-more {
        cursor: pointer;
        background: none;
        border: none;
        color: var(--bs-primary);
        padding: 4px 0;
        font-size: 0.875rem;
        text-decoration: underline;
    }

    .read-more:hover {
        text-decoration: none;
    }
</style>
