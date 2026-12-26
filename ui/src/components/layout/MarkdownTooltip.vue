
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
                <KsIconButton
                    :id="'tooltip-desc-' + id"
                    :aria-label="title || $t('description')"
                    :aria-expanded="isPreviewOpen"
                    @click.stop
                    @keydown.enter.stop.prevent="togglePreview()"
                    @keydown.space.stop.prevent="togglePreview()"
                    @keydown.esc.stop="isPreviewOpen = false"
                >
                    <HelpCircle title="" />
                </KsIconButton>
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

            <KsButton
                v-if="isOverflowing"
                data-test="read-more"
                type="primary"
                link
                @click.stop="open()"
            >
                {{ $t("show details") }}
            </KsButton>
        </KsPopover>

        <KsIconButton
            v-else
            :id="'tooltip-desc-' + id"
            :aria-label="title || $t('description')"
            @click="open()"
        >
            <HelpCircle title="" />
        </KsIconButton>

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
    import {ref, nextTick, watch} from "vue"
    import {
        useMediaQuery,
        useWindowSize,
        useResizeObserver,
    } from "@vueuse/core"
    import HelpCircle from "vue-material-design-icons/HelpCircle.vue"
    import {
        KsButton,
        KsIconButton,
        KsMarkdown,
        KsPopover,
    } from "@kestra-io/design-system"

    const props = defineProps({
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

    watch(
        [() => props.description, isPreviewOpen],
        async (_, __, onCleanup) => {
            let stale = false

            onCleanup(() => {
                stale = true
            })

            isOverflowing.value = false
            await nextTick()

            if (!stale && isPreviewOpen.value) {
                checkOverflow()
            }
        },
        {flush: "post"}
    )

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
    .description-preview {
        max-height: 10rem;
        overflow: auto;
    }
</style>
