<template>
    <section v-if="failed || preview?.listeners" class="flow-triggers" data-test="playground-flow-triggers">
        <KsAlert data-test="playground-flow-triggers-error-alert" v-if="failed" type="error" :title="$t('playground.flow_triggers.error')">
            <template #action>
                <KsButton data-test="playground-flow-triggers-reload" size="small" @click="reload">
                    {{ $t("retry") }}
                </KsButton>
            </template>
        </KsAlert>
        <KsCollapse data-test="playground-flow-triggers-may-start-collapse" v-else-if="preview" v-model="section">
            <KsCollapseItem data-test="playground-flow-triggers-may-start-section" name="open">
                <template #title>
                    <span class="row">
                        <span class="summary">
                            <KsIcon><PlayOutline /></KsIcon>
                            <strong data-test="playground-flow-triggers-title">{{ title }}</strong>
                            <KsText v-if="count('MAY_START')" type="secondary" size="small">
                                {{ $t("playground.flow_triggers.may_start_count", {count: count("MAY_START")}) }}
                            </KsText>
                            <span v-if="count('WOULD_FAIL')" class="failing">
                                {{ $t("playground.flow_triggers.would_fail_count", {count: count("WOULD_FAIL")}) }}
                            </span>
                        </span>
                        <KsTag v-if="preview.flows.length" size="small">
                            {{ $t("playground.flow_triggers.not_started") }}
                        </KsTag>
                    </span>
                </template>

                <KsScrollbar maxHeight="30vh">
                    <div v-if="!preview.evaluated" class="hint">
                        <KsText tag="p" type="secondary" size="small">
                            {{ $t("playground.flow_triggers.stopped_before_end") }}
                        </KsText>
                        <KsButton data-test="playground-flow-triggers-run-until-task" type="primary" size="small" :icon="Play" :disabled="!playgroundStore.readyToStart" @click="playgroundStore.runUntilTask()">
                            {{ $t("playground.run_whole_flow") }}
                        </KsButton>
                    </div>
                    <template v-else>
                        <KsText tag="p" type="secondary" size="small">
                            {{ $t(execution.state.current === State.PAUSED ? "playground.flow_triggers.paused" : "playground.flow_triggers.ended_in", {state: execution.state.current}) }}
                        </KsText>
                        <KsCollapse data-test="playground-flow-triggers-input-count-collapse" v-if="preview.flows.length" v-model="openedFlows">
                            <KsCollapseItem v-for="flow in preview.flows" :key="rowKey(flow)" :name="rowKey(flow)" :data-test="`playground-flow-trigger-${flow.flowId}`">
                                <template #title>
                                    <span class="row">
                                        <span class="flow">
                                            <KsText type="secondary" size="small">{{ flow.namespace }}</KsText>
                                            <KsText type="secondary" size="small">/</KsText>
                                            <span>{{ flow.flowId }}</span>
                                        </span>
                                        <KsText type="secondary" size="small">
                                            {{ flow.inputs.length ? $t("playground.flow_triggers.input_count", flow.inputs.length) : $t("playground.flow_triggers.no_inputs") }}
                                        </KsText>
                                        <KsTag v-if="flow.outcome === 'MAY_START'" type="warning" size="small">
                                            {{ $t("playground.flow_triggers.may_start") }}
                                        </KsTag>
                                        <KsTag v-else-if="flow.outcome === 'WOULD_FAIL'" type="error" size="small">
                                            {{ $t("playground.flow_triggers.would_fail") }}
                                        </KsTag>
                                    </span>
                                </template>

                                <div class="detail">
                                    <i18n-t keypath="playground.flow_triggers.trigger_of" tag="span" scope="global" class="trigger">
                                        <template #trigger>
                                            <code>{{ flow.triggerId }}</code>
                                        </template>
                                        <template #flow>
                                            <KsEntityLink data-test="playground-flow-triggers-entity-link" entity="flow" :value="flow.flowId" :to="flowRoute(flow, 'edit')" />
                                        </template>
                                    </i18n-t>
                                    <KsText v-if="flow.outcome === 'MAY_START'" class="note" type="secondary" size="small">
                                        {{ flow.uncertainty === "OTHER_FLOWS"
                                            ? $t("playground.flow_triggers.waits_for", {flows: flow.waitsFor.map(waited => waited.flowId ?? waited.namespace).join(", ")})
                                            : $t(flow.uncertainty === "CONDITION" ? "playground.flow_triggers.condition" : "playground.flow_triggers.time_window") }}
                                    </KsText>
                                    <PlaygroundFlowTriggerInputs v-if="flow.inputs.length" :inputs="flow.inputs" :flowId="flow.flowId" />
                                    <KsText v-if="flow.outcome === 'WOULD_FAIL'" class="note" size="small">
                                        {{ $t("playground.flow_triggers.would_fail_reason", {flow: flow.flowId}) }}
                                    </KsText>
                                </div>
                            </KsCollapseItem>
                        </KsCollapse>
                    </template>

                    <footer>
                        <KsText type="secondary" size="small">
                            <template v-if="otherListeners">
                                {{ $t("playground.flow_triggers.other_listeners", otherListeners) }}
                            </template>
                            {{ $t("playground.flow_triggers.only_readable") }}
                        </KsText>
                        <KsButton data-test="playground-flow-triggers-dependencies" link size="small" :tag="RouterLink" :to="flowRoute(execution, 'dependencies')">
                            {{ $t("dependencies") }}
                        </KsButton>
                    </footer>
                </KsScrollbar>
            </KsCollapseItem>
        </KsCollapse>
    </section>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {RouterLink, useRoute, type RouteLocationRaw} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useStorage} from "@vueuse/core"
    import {State} from "@kestra-io/design-system"
    import Play from "vue-material-design-icons/Play.vue"
    import PlayOutline from "vue-material-design-icons/PlayOutline.vue"
    import PlaygroundFlowTriggerInputs from "./PlaygroundFlowTriggerInputs.vue"
    import {usePlaygroundStore} from "../../../stores/playground"
    import type {Execution} from "../../../stores/executions"
    import {storageKeys} from "../../../utils/constants"
    import {
        usePlaygroundFlowTriggers,
        type FlowTriggerOutcome,
        type FlowTriggerPreviewFlow,
    } from "../../../composables/playground/usePlaygroundFlowTriggers"

    const props = defineProps<{
        execution: Execution
    }>()

    const {t} = useI18n()
    const route = useRoute()
    const playgroundStore = usePlaygroundStore()
    const {preview, failed, reload} = usePlaygroundFlowTriggers(() => props.execution)

    const section = useStorage<string[]>(storageKeys.PLAYGROUND_FLOW_TRIGGERS_OPEN, ["open"])

    const rowKey = (flow: FlowTriggerPreviewFlow) => `${flow.namespace}/${flow.flowId}/${flow.triggerId}`

    const openedFlows = ref<string[]>([])
    watch(preview, value => {
        openedFlows.value = (value?.flows ?? []).filter(flow => flow.outcome === "WOULD_FAIL").map(rowKey)
    })

    const count = (outcome: FlowTriggerOutcome) => preview.value?.flows.filter(flow => flow.outcome === outcome).length ?? 0

    const otherListeners = computed(() => {
        const listed = new Set(preview.value?.flows.map(flow => `${flow.namespace}/${flow.flowId}`))
        return preview.value?.evaluated ? preview.value.listeners - listed.size : 0
    })

    const title = computed(() => {
        if (!preview.value?.evaluated) return t("playground.flow_triggers.listening", preview.value?.listeners ?? 0)
        const starting = count("WOULD_START")
        return starting || preview.value.flows.length ? t("playground.flow_triggers.would_start", starting) : t("playground.flow_triggers.none_would_start")
    })

    function flowRoute(flow: {namespace: string, flowId: string}, tab: "edit" | "dependencies"): RouteLocationRaw {
        return {
            name: `flows/update/${tab}`,
            params: {
                namespace: flow.namespace,
                id: flow.flowId,
                ...(route.params.tenant ? {tenant: route.params.tenant} : {}),
            },
        }
    }
</script>

<style scoped>
    .flow-triggers {
        position: sticky;
        bottom: 0;
        z-index: var(--ks-z-sticky);
        border-top: 1px solid var(--ks-border-strong);
        background: var(--ks-bg-elevated);
        --ks-collapse-header-bg: var(--ks-bg-elevated);
    }

    .row {
        display: flex;
        flex: 1;
        align-items: center;
        gap: var(--ks-spacing-2);
        min-width: 0;
        margin-right: var(--ks-spacing-2);
    }

    .summary,
    .flow {
        display: flex;
        flex: 1;
        align-items: baseline;
        flex-wrap: wrap;
        gap: var(--ks-spacing-1) var(--ks-spacing-2);
        min-width: 0;
    }

    .flow {
        gap: var(--ks-spacing-1);
        font-family: var(--ks-font-family-mono);
        font-size: var(--ks-font-size-sm);
    }

    .note {
        align-self: flex-start;
    }

    .failing {
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-error);
    }

    .hint,
    .detail {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        gap: var(--ks-spacing-2);
    }

    .detail > .inputs {
        align-self: stretch;
    }

    .trigger {
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }

    p {
        margin: 0 0 var(--ks-spacing-2);
    }

    footer {
        display: flex;
        align-items: center;
        justify-content: space-between;
        flex-wrap: wrap;
        gap: var(--ks-spacing-1) var(--ks-spacing-3);
        margin-top: var(--ks-spacing-2);
        padding-top: var(--ks-spacing-2);
        border-top: 1px solid var(--ks-border-default);
    }
</style>
