<template>
    <NavBarAction
        data-test="restart-action"
        :data-value="isReplay ? 'replay' : 'restart'"
        v-if="trigger && asItem && hasPermission && (isReplay || enabled)"
        :icon="icon"
        :disabled="!enabled || isSubmitting"
        @click="isOpen = !isOpen"
    >
        {{ $t(replayOrRestart) }}
    </NavBarAction>
    <KsTooltip
        v-else-if="trigger && hasPermission && (isReplay || enabled)"
        :placement="tooltipPosition"
        :enterable="false"
        :content="tooltip"
        popperClass="ks-restart-tooltip--no-pointer"
        rawContent
    >
        <component
            data-test="restart-action"
            :data-value="isReplay ? 'replay' : 'restart'"
            v-if="component !== 'KsDropdownItem'"
            v-bind="$attrs"
            :is="component"
            :icon="icon"
            :disabled="!enabled || isSubmitting"
            :class="componentClass"
            @click="isOpen = !isOpen"
        >
            {{ $t(replayOrRestart) }}
        </component>
        <span v-else>
            <component
                data-test="restart-action"
                :data-value="isReplay ? 'replay' : 'restart'"
                v-bind="$attrs"
                :is="component"
                :icon="icon"
                :disabled="!enabled || isSubmitting"
                :class="componentClass"
                @click="isOpen = !isOpen"
            >
                {{ $t(replayOrRestart) }}
            </component>
        </span>
    </KsTooltip>

    <KsDialog
        data-test="restart-dialog"
        v-if="enabled && isOpen && !isReplay"
        v-model="isOpen"
        destroyOnClose
        :appendToBody="true"
    >
        <template #header>
            <div class="modal-header">
                <h3 class="modal-title">
                    {{ $t("restart execution title") }}
                </h3>
                <KsDivider class="divider" />
            </div>
        </template>

        <div class="modal-body">
            <i18n-t keypath="restart confirm" tag="p" scope="global" data-test="restart-confirm">
                <template #id><code>{{ execution.id }}</code></template>
                <template #revision><code>{{ execution.flowRevision }}</code></template>
            </i18n-t>
            <KsAlert
                v-if="parentLink"
                type="warning"
                :closable="false"
                showIcon
                class="modal-alert"
                data-test="restart-subflow-warning"
            >
                <i18n-t keypath="restart subflow warning" tag="span" scope="global">
                    <template #parent>
                        <router-link data-test="restart-parent-link" :to="parentLink" @click="isOpen = false">{{ $t("restart subflow warning link") }}</router-link>
                    </template>
                </i18n-t>
            </KsAlert>
        </div>

        <template #footer>
            <KsButton data-test="restart-cancel" @click="isOpen = false">
                {{ $t("cancel") }}
            </KsButton>
            <KsButton data-test="restart-execute" type="primary" :disabled="isSubmitting" @click="handleRestartExecute">
                {{ $t("restart") }}
            </KsButton>
        </template>
    </KsDialog>

    <KsDialog
        data-test="restart-replay-execution-title-dialog"
        v-if="enabled && isOpen && isReplay"
        v-model="isOpen"
        destroyOnClose
        :appendToBody="true"
        scrollable
    >
        <template #header>
            <div class="modal-header">
                <h3 class="modal-title">
                    {{ $t("replay execution title") }}
                </h3>
                <KsDivider class="divider" />
            </div>
        </template>

        <div class="modal-body">
            <p>
                {{ $t("replay execution description") }}
            </p>
            <KsId :value="execution.id" :shrink="false" />

            <h4 class="section-title">
                {{ $t("replay using") }}:
            </h4>

            <KsRadioGroup data-test="restart-replay-revision-mode-radios" v-model="replayRevisionMode" class="radio-vertical">
                <KsRadio data-test="restart-flow-revision-original-radio" value="original" class="radio-item">
                    {{ $t("flow revision original") }}
                </KsRadio>
                <KsRadio data-test="restart-flow-revision-latest-radio" value="latest" class="radio-item">
                    {{ $t("flow revision latest") }}
                </KsRadio>
                <KsRadio data-test="restart-flow-revision-specific-radio" value="specific" class="radio-item">
                    {{ $t("flow revision specific") }}
                </KsRadio>
            </KsRadioGroup>

            <KsForm
                v-if="replayRevisionMode === 'specific' && revisionsOptions?.length"
                class="revision-form"
            >
                <KsFormItem data-test="restart-field">
                    <KsSelect data-test="restart-revisions-selected-select" v-model="revisionsSelected">
                        <KsOption
                            v-for="item in revisionsOptions"
                            :key="item.value"
                            :label="item.text"
                            :value="item.value"
                        />
                    </KsSelect>
                </KsFormItem>
            </KsForm>

            <KsAlert
                v-if="replayCheck.status === 'checking'"
                type="info"
                :closable="false"
                showIcon
                class="modal-alert"
                data-test="replay-check-checking"
                :title="$t('replayCheck.checking', checkParams)"
            />
            <KsAlert
                v-else-if="replayCheck.status === 'error'"
                type="warning"
                :closable="false"
                showIcon
                class="modal-alert"
                data-test="replay-check-error"
                :title="$t('replayCheck.error_title', checkParams)"
                :description="$t('replayCheck.error_description')"
            />
            <KsAlert
                v-else-if="replayCheck.status === 'valid'"
                type="success"
                :closable="false"
                showIcon
                class="modal-alert"
                data-test="replay-check-valid"
                :title="$t('replayCheck.valid_title', checkParams)"
                :description="$t('replayCheck.valid_description')"
            />
            <template v-else-if="replayCheck.status === 'refused'">
                <KsAlert
                    v-if="replayWhole"
                    type="info"
                    :closable="false"
                    showIcon
                    class="modal-alert"
                    data-test="replay-check-whole"
                    :title="$t('replayCheck.whole_title', checkParams)"
                    :description="$t('replayCheck.whole_description', checkParams)"
                />
                <KsAlert
                    v-else
                    type="error"
                    :closable="false"
                    showIcon
                    class="modal-alert"
                    data-test="replay-check-refused"
                    :title="$t('replayCheck.refused_title', checkParams)"
                    :description="replayCheck.detail || $t('replayCheck.refused_description')"
                />
                <KsButton v-if="!replayWhole" class="replay-whole-btn" data-test="replay-whole-instead" @click="replayWhole = true">
                    {{ $t("replayCheck.whole_action") }}
                </KsButton>
            </template>

            <template v-if="hasInputs">
                <template v-if="!replayTaskRun">
                    <h4 class="section-title">
                        {{ $t("replay inputs") }}:
                    </h4>

                    <KsRadioGroup data-test="restart-input-mode-radios" v-if="canReuseInputs" v-model="inputMode" class="radio-vertical">
                        <KsRadio data-test="restart-reuse-original-inputs-radio" value="reuse" class="radio-item">
                            {{ $t("reuse original inputs") }}
                        </KsRadio>
                        <KsRadio data-test="restart-modify-inputs-radio" value="modify" class="radio-item">
                            {{ $t("modify inputs") }}
                        </KsRadio>
                    </KsRadioGroup>
                </template>
                <p v-if="!canReuseInputs" class="execution-description">
                    {{ $t("replay inputs new required") }}
                </p>
            </template>
        </div>

        <template #footer>
            <KsButton data-test="restart-replay-cancel" @click="isOpen = false">
                {{ $t("cancel") }}
            </KsButton>
            <KsButton type="primary" :disabled="replayBlocked || isSubmitting" data-test="replay-confirm" @click="handleReplayExecute">
                {{ replayTaskRun ? $t("replayCheck.confirm_from_task", {taskId: replayTaskRun.taskId}) : $t("replayCheck.confirm_whole") }}
            </KsButton>
        </template>
    </KsDialog>

    <KsDialog
        data-test="restart-is-replay-with-inputs-open-dialog"
        v-if="isReplayWithInputsOpen"
        v-model="isReplayWithInputsOpen"
        destroyOnClose
        :appendToBody="true"
        scrollable
    >
        <template #header>
            <i18n-t keypath="replay the execution" tag="span" scope="global">
                <template #executionId><code>{{ execution.id }}</code></template>
                <template #flowId><code>{{ execution.flowId }}</code></template>
            </i18n-t>
        </template>

        <ReplayWithInputs
            :execution="execution"
            :taskRun="replayTaskRun"
            :revision="effectiveRevision"
            @execution-trigger="closeReplayWithInputsModal"
        />
    </KsDialog>
</template>

<script setup lang="ts">
    import {ref, computed, watch, inject, type PropType} from "vue"
    import {useRouter} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useToast} from "../../../../../utils/toast"
    import {State, type KsTooltipProps} from "@kestra-io/design-system"
    import {useFlowStore} from "../../../../../stores/flow"
    import {useAuthStore} from "override/stores/auth"
    import {useExecutionsStore} from "../../../../../stores/executions"
    import {asProblem, type FlowForExecution} from "@kestra-io/kestra-sdk"
    import {handled} from "../../../../../utils/kestraHttp"
    import action from "../../../../../models/action"
    import resource from "../../../../../models/resource"
    import ReplayWithInputs from "../../../ReplayWithInputs.vue"
    import {EXECUTION_PARENT_ROUTE} from "../../../executionTabs"
    import RestartIcon from "vue-material-design-icons/Restart.vue"
    import PlayBoxMultiple from "vue-material-design-icons/PlayBoxMultiple.vue"
    import {KsId} from "@kestra-io/design-system"
    import NavBarAction from "../../../../layout/NavBarAction.vue"
    import {asItemKey} from "../../../../layout/navBarActionsContext"

    defineOptions({inheritAttrs: false})

    const asItem = inject(asItemKey, false)

    const props = defineProps({
        component: {type: String, default: "KsButton"},
        isReplay: {type: Boolean, default: false},
        isButton: {type: Boolean, default: true},
        execution: {type: Object, required: true},
        taskRun: {type: Object, required: false, default: undefined},
        attemptIndex: {type: Number, required: false, default: undefined},
        tooltipPosition: {type: String as PropType<KsTooltipProps["placement"]>, default: "bottom"},
        trigger: {type: Boolean, default: true},
    })

    const {t} = useI18n()
    const toast = useToast()
    const router = useRouter()
    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const executionsStore = useExecutionsStore()

    const SUBFLOW_TRIGGER_TYPE = "io.kestra.plugin.core.flow.Subflow"

    const isOpen = ref(false)
    const isReplayWithInputsOpen = ref(false)
    const isSubmitting = ref(false)
    const revisionsSelected = ref<number | undefined>(undefined)

    const replayRevisionMode = ref<"original" | "latest" | "specific">("original")
    const inputMode = ref<"reuse" | "modify">("reuse")

    const icon = computed(() => !props.isReplay ? RestartIcon : PlayBoxMultiple)
    const componentClass = computed(() => !props.isReplay ? "restart" : "")
    const replayOrRestart = computed(() => props.isReplay ? "replay" : "restart")

    const parentLink = computed(() => {
        const trigger = props.execution.trigger
        const variables = trigger?.variables
        if (trigger?.type !== SUBFLOW_TRIGGER_TYPE || !variables?.executionId) return undefined

        return {
            name: EXECUTION_PARENT_ROUTE,
            params: {
                namespace: variables.namespace,
                flowId: variables.flowId,
                id: variables.executionId,
            },
        }
    })

    const currentFlow = ref<FlowForExecution | undefined>(undefined)
    const hasInputs = computed(() => (currentFlow.value?.inputs?.length ?? 0) > 0)
    const hasOriginalInputs = computed(() => {
        const inputs = props.execution.inputs
        return inputs != null && Object.keys(inputs).length > 0
    })
    const canReuseInputs = computed(() => hasInputs.value && hasOriginalInputs.value)

    const effectiveRevision = computed(() => {
        if (replayRevisionMode.value === "original") return props.execution.flowRevision
        if (replayRevisionMode.value === "latest") {
            const revisions = flowStore.revisions
            return revisions?.[revisions.length - 1]?.revision
        }
        return revisionsSelected.value
    })

    type ReplayCheck = {status: "idle" | "checking" | "valid" | "error"} | {status: "refused", detail?: string}

    const replayCheck = ref<ReplayCheck>({status: "idle"})
    const replayWhole = ref(false)
    let replayCheckSequence = 0

    const replayTaskRun = computed(() => props.isReplay && !replayWhole.value ? props.taskRun : undefined)
    const needsReplayCheck = computed(() =>
        props.isReplay
        && !!props.taskRun
        && effectiveRevision.value !== undefined
        && effectiveRevision.value !== props.execution.flowRevision,
    )
    const replayBlocked = computed(() =>
        replayCheck.value.status === "checking" || (replayCheck.value.status === "refused" && !replayWhole.value),
    )
    const checkParams = computed(() => ({revision: effectiveRevision.value, taskId: props.taskRun?.taskId}))

    const revisionsOptions = computed(() =>
        (flowStore.revisions || [])
            .map((revision) => ({
                value: revision.revision,
                text:
                    revision.revision +
                    (revision.revision === props.execution.flowRevision
                        ? ` (${t("current")})`
                        : ""),
            }))
            .reverse(),
    )

    // Split out of `enabled` so a missing permission hides the action entirely instead of
    // rendering it disabled: a permanently dead button in the nav bar would leave the user with
    // no reachable action at all in that slot.
    const hasPermission = computed(() => {
        if (!props.execution) return false

        return props.isReplay
            ? !!authStore.user?.isAllowed(resource.EXECUTION, action.REPLAY, props.execution.namespace)
            : !!authStore.user?.isAllowed(resource.EXECUTION, action.UPDATE, props.execution.namespace)
    })

    const enabled = computed(() => {
        if (!props.execution?.state) return false

        if (!hasPermission.value) return false

        if (
            props.isReplay &&
            props.taskRun?.attempts &&
            props.taskRun.attempts.length - 1 !== props.attemptIndex
        ) {
            return false
        }

        return props.isReplay
            ? State.isTerminated(props.execution.state.current)
            : props.execution.state.current === State.FAILED
    })

    const tooltip = computed(() =>
        props.isReplay
            ? props.taskRun?.id
                ? t("replay from task tooltip", {taskId: props.taskRun.taskId})
                : t("replay from beginning tooltip")
            : t("restart tooltip", {state: props.execution.state?.current}),
    )

    const openReplayWithInputsDialog = () => {
        isOpen.value = false
        loadFlowForReplay()
    }

    const closeReplayWithInputsModal = () => {
        isReplayWithInputsOpen.value = false
    }

    const loadFlowForReplay = async () => {
        const revision = replayRevisionMode.value !== "latest" ? effectiveRevision.value : undefined
        await executionsStore.loadFlowForExecution({
            flowId: props.execution.flowId,
            namespace: props.execution.namespace,
            revision,
            store: true,
        })
        isReplayWithInputsOpen.value = true
    }

    const loadRevision = async () => {
        revisionsSelected.value = props.execution.flowRevision
        currentFlow.value = undefined
        flowStore.loadRevisions({
            namespace: props.execution.namespace,
            id: props.execution.flowId,
        })
        currentFlow.value = await executionsStore.loadFlowForExecution({
            namespace: props.execution.namespace,
            flowId: props.execution.flowId,
            revision: props.execution.flowRevision,
            store: true,
        })
    }

    const restartLastRevision = () => {
        if (flowStore.revisions?.length) {
            revisionsSelected.value = flowStore.revisions[flowStore.revisions.length - 1].revision
        }
        return restart()
    }

    const handleRestartExecute = () => {
        isOpen.value = false
        return restart()
    }

    const handleReplayExecute = () => {
        isOpen.value = false

        if (hasInputs.value && (!canReuseInputs.value || (!replayTaskRun.value && inputMode.value === "modify"))) {
            openReplayWithInputsDialog()
            return
        }

        if (replayRevisionMode.value === "latest") {
            return restartLastRevision()
        }

        if (replayRevisionMode.value === "original") {
            revisionsSelected.value = props.execution.flowRevision
        }

        return restart()
    }

    const restart = async () => {
        if (isSubmitting.value) return
        isSubmitting.value = true

        try {
            const newExecution = props.isReplay
                ? await executionsStore.replayExecution({
                    executionId: props.execution.id,
                    taskRunId: replayTaskRun.value?.id,
                    revision: revisionsSelected.value,
                })
                : await executionsStore.restartExecution({executionId: props.execution.id})

            if (newExecution.id !== props.execution.id) {
                await router.push({
                    name: EXECUTION_PARENT_ROUTE,
                    params: {
                        namespace: newExecution.namespace,
                        flowId: newExecution.flowId,
                        id: newExecution.id,
                        tenant: router.currentRoute.value.params.tenant,
                    },
                })
            } else {
                executionsStore.resetExecutionState()
                executionsStore.execution = newExecution
                // Re-subscribe directly via the store instead of reloading the page.
                executionsStore.followExecution({id: newExecution.id}, t)
            }

            toast.success(t(props.isReplay ? "replayed" : "restarted"))
        } finally {
            isSubmitting.value = false
        }
    }

    watch(isOpen, (newValue) => newValue && props.isReplay && loadRevision())

    watch([isOpen, needsReplayCheck, effectiveRevision], async () => {
        const sequence = ++replayCheckSequence
        // A new revision needs its own verdict, so the whole-execution choice is dropped with it.
        if (isOpen.value) replayWhole.value = false

        if (!isOpen.value || !needsReplayCheck.value) {
            replayCheck.value = {status: "idle"}
            return
        }

        replayCheck.value = {status: "checking"}
        try {
            await executionsStore.validateReplay({
                executionId: props.execution.id,
                taskRunId: props.taskRun?.id,
                revision: effectiveRevision.value,
            })
            if (sequence === replayCheckSequence) replayCheck.value = {status: "valid"}
        } catch (error) {
            if (sequence === replayCheckSequence) {
                const problem = asProblem(error)
                if (problem?.status === 409) {
                    handled(error)
                    replayCheck.value = {status: "refused", detail: problem.detail}
                } else {
                    replayCheck.value = {status: "error"}
                }
            }
        }
    })

    watch(effectiveRevision, async (newRevision, oldRevision) => {
        if (!isOpen.value || newRevision === undefined || newRevision === oldRevision) return
        currentFlow.value = undefined
        currentFlow.value = await executionsStore.loadFlowForExecution({
            namespace: props.execution.namespace,
            flowId: props.execution.flowId,
            revision: newRevision,
            store: false,
        })
    })

    watch(canReuseInputs, (canReuse) => {
        inputMode.value = canReuse ? "reuse" : "modify"
    })

    defineExpose({
        open: () => {
            isOpen.value = true
        },
    })
</script>

<style scoped>
:global(.ks-restart-tooltip--no-pointer) {
    pointer-events: none;
}

.restart {
    margin-inline-end: var(--ks-spacing-1);
}

.modal-header {
    margin: 0;

    .modal-title {
        font-size: var(--ks-font-size-base);
        font-weight: 600;
        margin: 0;
        color: var(--ks-text-primary);
    }
}

.modal-body {
    padding: var(--ks-spacing-4);
    padding-top: 0;

    p {
        margin-bottom: 0;
    }
}

.modal-alert {
    margin-top: var(--ks-spacing-4);
}

.revision-form {
    margin-top: var(--ks-spacing-2);
}

.replay-whole-btn {
    margin-top: var(--ks-spacing-2);
}

.execution-description {
    font-size: var(--ks-font-size-xs);
    color: var(--ks-text-secondary);
    margin-top: var(--ks-spacing-2);
    margin-bottom: 0;
}

.section-title {
    font-size: var(--ks-font-size-sm);
    font-weight: 600;
    margin: 20px 0 12px 0;
    color: var(--ks-text-primary);
}

.radio-vertical {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
}

.modal-header .divider {
    margin-bottom: 8px;
}

.radio-item {
    --ks-radio-size: 18px;
    --ks-radio-dot-size: 8px;
    --ks-radio-label-font-size: var(--ks-font-size-xs);
}
</style>
