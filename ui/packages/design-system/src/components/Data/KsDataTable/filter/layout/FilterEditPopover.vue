<template>
    <div ref="containerRef" class="edit-container">
        <Teleport to="body">
            <Transition name="filter-popup" appear>
                <div
                    data-test="filter-edit-popover-close-dialog"
                    v-if="isDialogVisible && !!filterKey"
                    class="edit-overlay"
                    @click="closeDialog"
                >
                    <div
                        data-test="filter-edit-popover-filter-edit-popper"
                        class="edit-popup"
                        :style="positionStyle"
                        @click.stop
                    >
                        <FilterEditPopper
                            v-if="filterKey"
                            :filter="filter"
                            :filterKey="filterKey"
                            :showComparatorSelection="shouldShowComparatorInPopper"
                            @update="handleUpdate"
                            @close="closeDialog"
                            @remove="handleRemove"
                        />
                    </div>
                </div>
            </Transition>
        </Teleport>
    </div>
</template>

<script setup lang="ts">
    import {nextTick, onMounted, onUnmounted, ref} from "vue"
    import type {AppliedFilter, FilterKeyConfig} from "../utils/filterTypes"
    import FilterEditPopper from "./FilterEditPopper.vue"

    const props = defineProps<{
        filter: AppliedFilter;
        filterKey?: FilterKeyConfig | null;
        shouldShowComparatorInPopper?: boolean;
    }>()

    const emits = defineEmits<{
        update: [filter: AppliedFilter];
        remove: [filterId: string];
    }>()

    const containerRef = ref<HTMLElement | null>(null)
    const positionStyle = ref({})
    const isDialogVisible = ref(false)

    const updatePosition = () => {
        if (!containerRef.value) return

        const chipElement = containerRef.value.closest(".chip")
        if (!chipElement) return

        const chipRect = chipElement.getBoundingClientRect()
        const scrollY = window.scrollY
        const scrollX = window.scrollX
        const popupWidth = 300

        positionStyle.value = {
            position: "absolute",
            top: `${chipRect.bottom + scrollY + 8}px`,
            left: `${chipRect.left + scrollX}px`,
            "min-width": `${popupWidth}px`,
        }
    }

    const toggleDialog = () => {
        if (isDialogVisible.value) {
            closeDialog()
        } else {
            isDialogVisible.value = true
            nextTick(updatePosition)
        }
    }

    const isEmptyValue = (value: AppliedFilter["value"]) =>
        value == null || value === "" || (Array.isArray(value) && value.length === 0)

    const closeDialog = () => {
        // Clean up a filter left empty on close, unless it's shown by default (stays as "in any").
        if (props.filter && isEmptyValue(props.filter.value) && !props.filterKey?.visibleByDefault) {
            emits("remove", props.filter.id)
        }
        isDialogVisible.value = false
    }

    const handleUpdate = (updatedFilter: AppliedFilter) => {
        // Live apply: keep the popover open so the user can keep adjusting; close is explicit.
        emits("update", updatedFilter)
    }

    const handleRemove = (filterId: string) => {
        emits("remove", filterId)
        isDialogVisible.value = false
    }

    onMounted(() => {
        const handleResize = () => {
            if (isDialogVisible.value) updatePosition()
        }

        window.addEventListener("resize", handleResize)
        window.addEventListener("scroll", handleResize, true)

        onUnmounted(() => {
            window.removeEventListener("resize", handleResize)
            window.removeEventListener("scroll", handleResize, true)
        })
    })

    defineExpose({toggleDialog, isDialogVisible})
</script>
<style scoped>
.edit-container {
    display: contents;
}

.edit-overlay {
    position: absolute;
    top: 0;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: var(--ks-z-dropdown);

    & .edit-popup {
        background: var(--ks-bg-elevated);
        border: 1px solid var(--ks-border-default);
        border-radius: 8px;
        box-shadow: 0 3px 12px var(--ks-shadow-elevated);
        padding: 0;
        min-height: var(--ks-font-size-lg);
        max-width: 480px;
        position: relative;
    }
}

.filter-popup-enter-active {
    transition: opacity var(--ks-duration-fast) var(--ks-ease-out), transform var(--ks-duration-fast) var(--ks-ease-out);
}

.filter-popup-leave-active {
    transition: opacity var(--ks-duration-fast) var(--ks-ease-in), transform var(--ks-duration-fast) var(--ks-ease-in);
}

.filter-popup-enter-from {
    opacity: 0;
    transform: translateY(-4px);
}

.filter-popup-enter-to,
.filter-popup-leave-from {
    opacity: 1;
    transform: translateY(0);
}

.filter-popup-leave-to {
    opacity: 0;
    transform: translateY(-4px);
}

@media (prefers-reduced-motion: reduce) {
    .filter-popup-enter-active,
    .filter-popup-leave-active {
        transition: opacity var(--ks-duration-fast) var(--ks-ease-standard);
    }

    .filter-popup-enter-from,
    .filter-popup-leave-to {
        transform: none;
    }
}
</style>
