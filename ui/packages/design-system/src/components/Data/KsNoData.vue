<template>
    <div class="empty-state" data-test="no-data">
        <component :is="icon ?? FilterRemoveOutlineIcon" class="empty-icon" />
        <strong>{{ title ?? $t("ks_no_data.no_results") }}</strong>
        <p v-if="$slots.default"><slot /></p>
        <!-- eslint-disable-next-line vue/no-v-html -->
        <p v-else-if="description" v-html="description" /> <!-- nosemgrep: kestra-vue-avoid-v-html -- description is translated markup from the caller, who must escape any interpolated value. -->
        <template v-else>
            <p>{{ $t("ks_no_data.nothing_here") }}</p>
            <p>{{ $t("ks_no_data.will_appear") }}</p>
        </template>
    </div>
</template>

<script setup lang="ts">
    import type {NativeAttributes} from "../../utils/nativeAttributes"
    import type {Component, HTMLAttributes} from "vue"
    import FilterRemoveOutlineIcon from "vue-material-design-icons/FilterRemoveOutline.vue"

    defineProps<{
        title?: string
        description?: string
        icon?: Component
    } & /* @vue-ignore */ NativeAttributes<HTMLAttributes>>()

</script>

<style scoped>
    .empty-state {
        display: flex;
        flex-direction: column;
        justify-content: center;
        align-items: center;
        height: 100%;
        text-align: center;
        padding: var(--ks-spacing-4) 0;

        & strong {
            color: var(--ks-text-primary);
            font-size: var(--ks-font-size-md);
            line-height: 2rem;
            font-weight: var(--ks-font-weight-bold);
        }

        & p {
            line-height: 1rem;
            margin: 0;
            max-width: 320px;
            white-space: pre-line;
            font-size: var(--ks-font-size-2xs);
            font-weight: var(--ks-font-weight-regular);
            color: var(--ks-text-secondary);
        }

        & .empty-icon {
            height: 24px;
            width: 24px;
            margin: 8px;
            color: var(--ks-icon-muted);

            & :deep(.material-design-icon__svg) {
                width: 100%;
                height: 100%;
            }
        }
    }
</style>
