<template>
    <GanttTaskIcon :taskType="taskType" />
    <KsTooltip placement="top-start">
        <template #content>
            <code>{{ name }}</code>
            <small v-if="value"><br>{{ value }}</small>
        </template>
        <span class="task-name" :class="{'is-truncated': !compact}" data-test="gantt-task-name">
            <code>{{ name }}</code>
            <small v-if="value"> {{ value }}</small>
        </span>
    </KsTooltip>
    <KsTooltip v-if="attempts > 1" placement="right">
        <template #content>
            <span>{{ $t("this_task_has") }} {{ attempts }} {{ $t("attempts").toLowerCase() }}.</span>
        </template>
        <KsIcon class="attempt-warning" size="sm">
            <Warning />
        </KsIcon>
    </KsTooltip>
    <slot />
</template>

<script setup lang="ts">
    import Warning from "vue-material-design-icons/Alert.vue"
    import {KsIcon, KsTooltip} from "@kestra-io/design-system"
    import GanttTaskIcon from "./GanttTaskIcon.vue"
    import {useGanttTree} from "./ganttTree"

    withDefaults(defineProps<{
        name: string;
        value?: string;
        taskType?: string;
        attempts?: number;
    }>(), {
        value: undefined,
        taskType: undefined,
        attempts: 1,
    })

    const {compact} = useGanttTree()
</script>

<style scoped>
    .task-name {
        min-width: 0;
        overflow: hidden;
        overflow-wrap: anywhere;
        text-overflow: ellipsis;
        white-space: var(--gantt-task-name-white-space, normal);

        code {
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-primary);
        }

        small {
            margin-left: var(--ks-spacing-1);
            font-family: var(--ks-font-family-mono);
            font-size: var(--ks-font-size-xs);
        }
    }

    .task-name.is-truncated {
        min-width: 0;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }

    .attempt-warning {
        flex-shrink: 0;
        color: var(--ks-text-warning);
    }
</style>
