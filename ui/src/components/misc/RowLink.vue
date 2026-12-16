<template>
    <div data-test="row-link-task-icon" class="row-link" @click.prevent="$emit('click')" :class="{clickable: clickable}">
        <TaskIcon
            v-if="icon"
            class="icon"
            :onlyIcon="true"
            :cls="icon"
            :icons="icons"
        />
        <span class="text">{{ text }}</span>
        <ChevronRight />
    </div>
</template>

<script setup lang="ts">
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import TaskIcon from "../plugins/TaskIcon.vue"
    import type {PluginIconMap} from "../../utils/pluginUtils"

    interface Props {
        icon?: string;
        text: string;
        icons?: PluginIconMap;
        clickable?: boolean;
    }

    withDefaults(defineProps<Props>(), {
        icon: undefined,
        icons: undefined,
        clickable: true,
    })

    defineEmits<{
        click: [];
    }>()
</script>

<style scoped>
    .row-link {
        display: flex;
        align-items: center;
        gap: 1rem;
        padding: 0.5rem 1.5rem;
        border-top: 1px solid var(--ks-border-default);
        background: var(--ks-bg-elevated);

        &:last-child {
            border-bottom: 1px solid var(--ks-border-default);
        }

        &.clickable {
            cursor: pointer;
        }

        .icon {
            height: 2.5rem;
            width: 2.5rem;
            flex-shrink: 0;
        }

        .text {
            flex: 1;
            color: var(--ks-text-primary);
            text-transform: capitalize;
            font-size: var(--ks-font-size-sm);
            line-height: var(--ks-line-height-base);
        }

        .chevron-right-icon {
            font-size: var(--ks-font-size-xl);
            color: var(--ks-text-dim);
        }
    }
</style>
