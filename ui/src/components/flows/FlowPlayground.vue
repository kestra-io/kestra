<template>
    <section class="playground">
        <div class="playground-header">
            <PlaygroundReuseSource />
            <div class="extra-options">
                <KsButton
                    size="small"
                    :icon="Play"
                    :disabled="!playgroundStore.available || !playgroundStore.readyToStart"
                    data-test="playground-run-all"
                    @click="playgroundStore.runUntilTask()"
                >
                    {{ $t("playground.run_whole_flow") }}
                </KsButton>
                <Kill
                    v-if="executionsStore.execution"
                    :execution="executionsStore.execution"
                />
                <KsDropdown data-test="flow-playground-clear-history-dropdown" trigger="click" placement="bottom-end">
                    <KsButton data-test="flow-playground-actions" :icon="DotsVertical" link class="tab-icon" :aria-label="$t('playground actions')" />
                    <template #dropdown>
                        <KsDropdownMenu>
                            <KsDropdownItem data-test="flow-playground-clear-executions-item" :icon="Backspace" @click="playgroundStore.clearExecutions()">
                                <span class="small-text">{{ $t('playground.clear_history') }}</span>
                            </KsDropdownItem>
                        </KsDropdownMenu>
                    </template>
                </KsDropdown>
            </div>
        </div>
        <div class="playground-details">
            <KsText v-if="summary" size="small" data-test="playground-run-summary">
                {{ summary }}
            </KsText>
            <KsAlert
                v-if="playgroundStore.reuseBlocked"
                type="warning"
                showIcon
                :title="$t('playground.reuse.blocked_title', {task: playgroundStore.reuseBlocked.taskId})"
                :description="$t(`playground.reuse.blocker.${playgroundStore.reuseBlocked.blocker}`, {id: playgroundStore.reuseBlocked.sourceId, task: playgroundStore.reuseBlocked.taskId})"
                data-test="playground-reuse-blocked"
                @close="playgroundStore.reuseBlocked = undefined"
            >
                <template #action>
                    <KsButton size="small" data-test="playground-run-every-task" @click="runEveryTask">
                        {{ $t("playground.reuse.run_every_task") }}
                    </KsButton>
                </template>
            </KsAlert>
            <PlaygroundInputs />
        </div>
        <div class="content">
            <div class="current-run">
                <div class="current-run-header">
                    <div class="pillTabs">
                        <button
                            data-test="flow-playground-active-tab"
                            v-for="tab in tabs"
                            :key="tab.name"
                            type="button"
                            :class="[{activeTab: tab.name === activeTab.name}]"
                            @click="activeTab = tab"
                        >
                            {{ tab.title }}
                        </button>
                    </div>
                </div>
                <div v-if="activeTab?.component && playgroundStore.latestExecution" class="tab-content">
                    <component
                        :is="activeTab.component"
                        :key="activeTab.name"
                        v-bind="activeTab.props"
                    />
                </div>
                <div v-else class="empty-state">
                    <img :src="EmptyVisualPlayground">
                    <p>{{ $t("playground.run_task_info") }}</p>
                    <p>{{ $t("playground.play_icon_info") }}</p>
                </div>
                <PlaygroundFlowTriggers v-if="executionsStore.execution" :execution="executionsStore.execution" />
            </div>
            <div class="run-history" :class="{'history-visible': historyVisible}">
                <h3><HistoryIcon class="tab-icon" />{{ $t("playground.history") }}</h3>
                <PlaygroundLog :executions="playgroundStore.executions" />
            </div>
            <button data-test="flow-playground-toggle-history" class="toggle-history" @click="historyVisible = !historyVisible">
                <CloseIcon v-if="historyVisible" />
                <HistoryIcon v-else />
            </button>
        </div>
        <KsDialog
            data-test="flow-playground-show-input-prompt-dialog"
            v-if="playgroundStore.showInputPrompt"
            v-model="playgroundStore.showInputPrompt"
            destroyOnClose
            :appendToBody="true"
            scrollable
            large
            :title="$t('execute')"
        >
            <KsForm labelPosition="top">
                <KsFormItem data-test="flow-playground-inputs-field" :label="$t('inputs')">
                    <div class="flow-run-container">
                        <FlowRun 
                            ref="playgroundFlowRunRef" 
                            :embed="true" 
                            :redirect="false"
                            :autoPrefill="true"
                            @execution-trigger="playgroundStore.showInputPrompt = false" 
                        />
                    </div>
                </KsFormItem>
            </KsForm>
            <template #footer>
                <FlowRunActions :flowRun="playgroundFlowRunRef" />
            </template>
        </KsDialog>
    </section>
</template>

<script setup lang="ts">
    import {computed, ref, markRaw, watch, onUnmounted} from "vue"
    import {useI18n} from "vue-i18n"
    import Play from "vue-material-design-icons/Play.vue"
    import HistoryIcon from "vue-material-design-icons/History.vue"
    import Backspace from "vue-material-design-icons/Backspace.vue"
    import CloseIcon from "vue-material-design-icons/Close.vue"
    import DotsVertical from "vue-material-design-icons/DotsVertical.vue"
    import Gantt from "../executions/Gantt.vue"
    import Logs from "../executions/Logs.vue"
    import ExecutionVariableExplorer from "../executions/outputs/ExecutionVariableExplorer.vue"
    import ExecutionMetric from "../executions/ExecutionMetric.vue"
    import PlaygroundLog from "./playground/PlaygroundLog.vue"
    import PlaygroundContext from "./playground/PlaygroundContext.vue"
    import PlaygroundFlowTriggers from "./playground/PlaygroundFlowTriggers.vue"
    import {usePlaygroundStore} from "../../stores/playground"
    import EmptyVisualPlayground from "../../assets/empty_visuals/playground.png"
    import {useExecutionsStore} from "../../stores/executions"
    import Kill from "../executions/overview/components/actions/Kill.vue"
    import FlowRun from "./FlowRun.vue"
    import FlowRunActions from "./FlowRunActions.vue"
    import PlaygroundReuseSource from "./playground/PlaygroundReuseSource.vue"
    import PlaygroundInputs from "./playground/PlaygroundInputs.vue"
    import {runSummary} from "../../stores/playgroundReuse"
    import {State} from "@kestra-io/design-system"

    const {t} = useI18n()

    const playgroundFlowRunRef = ref()

    const tabs = computed(() => ([
        {
            name: "logs",
            title: t("logs"),
            component: markRaw(Logs),
            props: {playground: true},
        },
        {
            name: "gantt",
            title: t("gantt"),
            component: markRaw(Gantt),
        },
        {
            name: "outputs",
            title: t("outputs"),
            component: markRaw(ExecutionVariableExplorer),
            props: {hideDebugger: true},
        },
        {
            name: "metrics",
            title: t("metrics"),
            component: markRaw(ExecutionMetric),
            props: {fitHeight: false},
        },
        {
            name: "context",
            title: t("playground.context"),
            component: markRaw(PlaygroundContext),
        },
    ]))

    const playgroundStore = usePlaygroundStore()
    const executionsStore = useExecutionsStore()

    watch(() => playgroundStore.latestExecution?.id, (newValue, oldValue) => {
        if (newValue && newValue !== oldValue) {
            executionsStore.followExecution(playgroundStore.latestExecution, t)
        }
    })

    const activeTab = ref(tabs.value[0])

    onUnmounted(() => {
        executionsStore.closeSSE()
    })

    const historyVisible = ref(false)

    const summary = computed(() => {
        const latest = playgroundStore.latestExecution
        if (!latest) return undefined
        const {state, taskId, ran, reused} = runSummary(latest, executionsStore.reusedTaskRunIdsOf(latest.id))
        if (taskId && state === State.BREAKPOINT) return t("playground.reuse.summary_stopped", {task: taskId, ran, reused})
        if (taskId && State.isFailed(state)) return t("playground.reuse.summary_failed", {task: taskId, ran, reused})
        return t("playground.reuse.summary_other", {state, ran, reused})
    })

    function runEveryTask() {
        const blocked = playgroundStore.reuseBlocked
        if (!blocked) return
        playgroundStore.runUntilTask(blocked.taskId, blocked.runDownstreamTasks, undefined, {reuse: false})
    }
</script>

<style scoped>

    .tab-icon{
        color: var(--ks-text-inactive);
        margin-right: 4px;
    }

    .small-text {
        font-size: var(--ks-font-size-sm);
    }

    .playground {
        height: 100%;
        display: flex;
        flex-direction: column;
        position: relative;
        color: var(--ks-text-secondary);
        background-color: var(--ks-bg-surface);
        overflow-y: auto;
    }

    .playground-header {
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        justify-content: flex-end;
        border-bottom: 1px solid var(--ks-border-default);
        padding: 8px;
        position: sticky;
        background-color: var(--ks-bg-surface);
        top: 0;
        z-index: var(--ks-z-sticky);
        gap: 1rem;
    }

    .playground-details {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        text-align: start;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2);
        border-bottom: 1px solid var(--ks-border-default);
    }

    .playground-details:empty {
        display: none;
    }

    .content{
        display: flex;
        flex: 1;
        align-items: stretch;
    }

    .current-run {
        display: flex;
        flex: 1;
        flex-direction: column;
    }

.extra-options{
        margin-left: auto;
        display: flex;
        gap: 8px;
        align-items: center;
        .tab-icon{
            color: var(--ks-text-inactive);
        }
    }

    .toggle-history{
        position: absolute;
        top: 56px;
        right: 12px;
        background-color: var(--ks-bg-surface);
        border: none;
        padding: 8px;
        border-radius: 50%;
        display: flex;
        z-index: calc(var(--ks-z-sticky) - 1);
        &:hover {
            background-color: var(--ks-bg-hover-elevated);
        }
    }

    .run-history{
        border-left: 1px solid transparent;
        width: 0;
        overflow: hidden;
        transition: width var(--ks-duration-base) var(--ks-ease-standard), border-color var(--ks-duration-base) var(--ks-ease-standard);

        @media (prefers-reduced-motion: reduce) {
            transition: none;
        }

        h3{
            display: flex;
            align-items: center;
            gap: .5rem;
            width: 268px;
            font-size: var(--ks-font-size-base);
            margin: .8rem 1rem;
            font-weight: normal;
            margin-bottom: 0.5rem;
            color: var(--ks-text-primary);
        }

        &.history-visible {
            width: 300px;
            overflow-y: auto;
            border-color: var(--ks-border-default);
        }
    }

    .current-run-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
    }

    .kill-run-button{
        margin-right: 4rem;
    }

    .pillTabs {
        display: flex;
        padding: 4px;
        background-color:var(--ks-bg-surface) ;
        margin: 1rem;
        border-radius: 6px;
        gap: 2px;
        button{
            padding: 0.2rem .5rem;
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-dim);
            background-color: transparent;
            border: none;
            border-radius: 4px;
            &.activeTab {
                color: var(--ks-btn-primary-text);
                background-color: var(--ks-btn-primary-bg-default);
            }
        }
    }

    .tab-content{
        flex: 1;
        overflow: auto;
        padding: 1rem;
        background-color: var(--ks-bg-surface);
    }

    .empty-state{
        display: flex;
        flex-direction: column;
        align-items: center;
        justify-content: center;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-6) var(--ks-spacing-4);
        img {
            width: 120px;
            height: 120px;
            margin-bottom: var(--ks-spacing-2);
        }
        p {
            margin: 0;
            max-width: 26rem;
            text-align: center;
            font-size: var(--ks-font-size-sm);
            line-height: var(--ks-line-height-base);
            color: var(--ks-text-secondary);
            &:first-of-type {
                font-size: var(--ks-font-size-base);
                font-weight: var(--ks-font-weight-medium);
                color: var(--ks-text-primary);
            }
        }
    }
    .flow-run-container {
        width: 100%;
    }
</style>
