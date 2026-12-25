<template>
    <ul class="structural-impact" :aria-label="$t('gantt_panel.tabs.structure')">
        <li
            v-for="node in nodes"
            :key="node.taskRun.id"
            class="structural-node"
        >
            <div class="structural-node__bar">
                <KsSelectableListItem
                    data-test="failure-structural-node-focus"
                    class="structural-node__item"
                    :selected="node.taskRun.id === focusedId"
                    :subtitle="$t(`gantt_panel.relation.${node.relation}`)"
                    @click="node.taskRun.id !== focusedId && emit('focus', node.taskRun.id)"
                >
                    <template #leading>
                        <span class="structural-node__icon">
                            <TaskIcon :cls="taskTypeById[node.taskRun.id]" onlyIcon :loadIcon="pluginsStore.loadIcon" />
                        </span>
                    </template>
                    <code class="structural-node__name">{{ node.taskRun.taskId }}</code>
                </KsSelectableListItem>
                <KsExecutionStatus size="small" :status="node.taskRun.state.current" tabindex="-1" />
                <KsIconButton
                    v-if="node.relation !== 'focused' && rawBlocks?.[node.taskRun.id]"
                    :tooltip="expandedIds.has(node.taskRun.id) ? $t('gantt_panel.hide_definition') : $t('gantt_panel.view_definition')"
                    placement="top"
                    @click="toggleExpanded(node.taskRun.id)"
                >
                    <ChevronDown v-if="expandedIds.has(node.taskRun.id)" />
                    <ChevronRight v-else />
                </KsIconButton>
            </div>
            <div v-if="expandedIds.has(node.taskRun.id) && rawBlocks?.[node.taskRun.id]" class="structural-node__definition">
                <KsMarkdown :content="`\`\`\`yaml\n${rawBlocks[node.taskRun.id]}\n\`\`\``" />
            </div>
        </li>
    </ul>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {KsExecutionStatus, KsIconButton, KsMarkdown, KsSelectableListItem} from "@kestra-io/design-system"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import TaskIcon from "../../plugins/TaskIcon.vue"
    import * as FlowUtils from "../../../utils/flowUtils"
    import {usePluginsStore} from "../../../stores/plugins"
    import type {StructuralNode} from "./types"

    const props = defineProps<{
        nodes: StructuralNode[]
        focusedId?: string
        flow?: unknown
        rawBlocks?: Record<string, string | undefined>
    }>()

    const emit = defineEmits<{
        focus: [taskRunId: string]
    }>()

    const pluginsStore = usePluginsStore()

    const taskTypeById = computed<Record<string, string | undefined>>(() =>
        Object.fromEntries(
            props.nodes.map((node) => [node.taskRun.id, FlowUtils.findTaskById(props.flow, node.taskRun.taskId)?.type]),
        ),
    )

    const expandedIds = ref<Set<string>>(new Set())

    function toggleExpanded(taskRunId: string) {
        const next = new Set(expandedIds.value)
        if (next.has(taskRunId)) {
            next.delete(taskRunId)
        } else {
            next.add(taskRunId)
        }
        expandedIds.value = next
    }
</script>

<style scoped>
    .structural-impact {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-1);
        margin: 0;
        padding: 0;
        list-style: none;
    }

    .structural-node__bar {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .structural-node__definition {
        margin-top: var(--ks-spacing-2);
    }

    .structural-node__item {
        flex: 1;
        min-width: 0;
    }

    .structural-node__icon {
        flex-shrink: 0;
        display: inline-flex;
        align-items: center;
        justify-content: center;
        width: 1.5rem;
        height: 1.5rem;
        padding: var(--ks-spacing-1);
        border: var(--ks-border-width-thin) solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        background: var(--ks-bg-plugin-icon);
    }

    .structural-node__name {
        color: var(--ks-text-primary);
        font-size: var(--ks-font-size-sm);
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
    }
</style>
