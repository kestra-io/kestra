<template>
    <template v-if="flow">
        <KsAlert data-test="flow-run-disabled-flow-title-alert" v-if="flow.disabled" type="warning" :closable="false">
            <strong>{{ $t('disabled flow title') }}</strong><br>
            {{ $t('disabled flow desc') }}
        </KsAlert>
        <KsAlert data-test="flow-run-draft-alert" v-if="flow.draft" type="warning" showIcon :closable="false">
            <strong>{{ $t('draft') }}</strong><br>
            {{ beforeExecute ? $t('draft_flow_publish_warning') : $t('draft_flow_warning') }}
            <div v-if="canPublishDraft && !beforeExecute" class="draft-publish-action">
                <KsButton type="primary" size="small" :loading="publishing" data-test="publish-draft" @click="onPublishDraft">
                    {{ $t('publish_draft') }}
                </KsButton>
            </div>
        </KsAlert>
        <KsAlert v-if="showUnsavedAlert" type="warning" showIcon :closable="false" data-test="unsaved-changes-alert">
            <strong>{{ $t('unsaved changes') }}</strong><br>
            {{ $t(playgroundStore.available ? 'unsaved_changes_execute_warning_playground' : 'unsaved_changes_execute_warning', {revision: flow.revision}) }}
            <div v-if="editorActions.hasErrors.value" :id="unsavedErrorsId" class="unsaved-errors" data-test="unsaved-errors">
                <div class="unsaved-errors-header">
                    <KsIcon class="unsaved-errors-icon"><AlertCircle /></KsIcon>
                    <strong>{{ $t('error detected') }}</strong>
                    <span>{{ $t('flow_editor_stats.errors.label', {count: flowErrorLines.length}) }}</span>
                </div>
                <ul class="unsaved-errors-list">
                    <li v-for="(error, index) in visibleFlowErrors" :key="index" data-test="unsaved-error-line">{{ error }}</li>
                </ul>
                <KsButton
                    v-if="isFlowErrorsCollapsible"
                    size="small"
                    :aria-expanded="flowErrorsExpanded"
                    data-test="unsaved-errors-toggle"
                    @click="flowErrorsExpanded = !flowErrorsExpanded"
                >
                    {{ $t(flowErrorsExpanded ? 'collapse' : 'expand') }}
                </KsButton>
                <p class="unsaved-errors-blocked" data-test="unsaved-errors-blocked">{{ $t('unsaved_changes_execute_blocked') }}</p>
            </div>
            <div class="draft-publish-action">
                <KsTooltip
                    :disabled="!editorActions.hasErrors.value"
                    :content="$t('publish_and_execute_blocked')"
                    :trigger="['hover', 'focus']"
                >
                    <span :tabindex="editorActions.hasErrors.value ? 0 : undefined" class="publish-and-execute-anchor">
                        <KsButton
                            type="primary"
                            size="small"
                            :icon="PlayBoxOutline"
                            :disabled="editorActions.hasErrors.value || editorActions.isReadOnly.value"
                            :aria-describedby="editorActions.hasErrors.value ? unsavedErrorsId : undefined"
                            data-test="unsaved-publish-and-execute"
                            @click="editorActions.publishAndExecute"
                        >
                            {{ $t('publish_and_execute') }}
                        </KsButton>
                    </span>
                </KsTooltip>
            </div>
        </KsAlert>
        <KsForm labelPosition="top" :model="inputs" ref="form" @submit.prevent="false">
            <KsTabs data-test="flow-run-no-inputs-tabs" v-model="openTab" type="segmented">
                <KsTabPane data-test="flow-run-inputs-tab" name="inputs" :label="$t('inputs')" class="execution-pane">
                    <InputsForm
                        v-if="flow.inputs?.length"
                        ref="inputsFormRef"
                        :initialInputs="flow.inputs"
                        :selectedTrigger="selectedTrigger"
                        :flow="flow"
                        :renderLabels="renderLabels"
                        :validate
                        mode="wizard"
                        :hideRecapNavigation="!embed"
                        v-model="inputs"
                        :submitAttempted="executeClicked"
                        @confirm="onSubmit"
                        @ready="onInputsFormReady"
                        @update:model-value-no-default="values => inputsNoDefaults=values"
                        @update:checks="onChecksUpdate"
                        @update:on-recap="value => inputsOnRecap = value"
                    />
                    <KsText v-else type="info">
                        {{ $t('no inputs') }}
                    </KsText>
                </KsTabPane>
                <KsTabPane data-test="flow-run-advanced-configuration-tab" name="labels" :label="$t('advanced configuration')" class="execution-pane">
                    <KsFormItem
                        data-test="flow-run-execution-labels-field"
                        :label="$t('execution labels')"
                    >
                        <LabelInput
                            v-model:labels="executionLabels"
                        />
                    </KsFormItem>
                    <KsFormItem
                        data-test="flow-run-schedule-date-field"
                        :label="$t('scheduleDate')"
                    >
                        <KsDatePicker
                            data-test="flow-run-schedule-date"
                            v-model="scheduleDate"
                            type="datetime"
                            :disabledDate="isScheduleDayDisabled"
                        />
                    </KsFormItem>
                    <KsFormItem
                        data-test="flow-run-breakpoints-field"
                        :label="$t('breakpoints')"
                    >
                        <KsSelect
                            data-test="flow-run-breakpoints-select"
                            v-model="breakpoints"
                            multiple
                            filterable
                            :placeholder="$t('breakpoints')"
                        >
                            <KsOption
                                v-for="taskId in taskIds"
                                :key="taskId"
                                :label="taskId"
                                :value="taskId"
                            />
                        </KsSelect>
                    </KsFormItem>
                </KsTabPane>
                <KsTabPane data-test="flow-run-curl-command-tab" name="curl" :label="$t('curl.command')" class="execution-pane">
                    <Curl :flow="flow" :executionLabels="executionLabels" :inputs="inputs" :replay="replay" />
                </KsTabPane>
                <KsTabPane data-test="flow-run-webhook-curl-command-tab" v-if="hasWebhookTriggers" name="webhookCurl" :label="$t('webhook.curl_command')" class="execution-pane">
                    <WebhookCurl :flow="flow" />
                </KsTabPane>
            </KsTabs>

            <div class="failing-checks-footer">
                <FailingChecksAlert :checks="checks" />
            </div>

            <div class="bottom-buttons" v-if="!embed">
                <div class="secondary-actions">
                    <KsButton
                        data-test="flow-run-go-back"
                        v-if="openTab === 'inputs' && hasFormInputs && inputsOnRecap"
                        :icon="ChevronLeft"
                        @click="inputsFormRef?.goBack()"
                    >
                        {{ $t('back') }}
                    </KsButton>
                    <KsButton data-test="flow-run-fill-inputs-from-execution" v-if="canPrefill" :icon="ContentCopy" @click="fillInputsFromExecution">
                        {{ $t('prefill inputs') }}
                    </KsButton>
                </div>
                <div class="execute-row" v-if="!hasFormInputs || inputsOnRecap">
                    <ValidationMessages :messages="validationMessages" />
                    <KsTooltip :disabled="!hasBlockingChecks" :content="$t('checks_failing', {count: blockingChecksCount}, blockingChecksCount)">
                        <span data-onboarding-target="flow-execute-confirm-button">
                            <KsButton
                                :icon="buttonIcon"
                                :disabled="!flowCanBeExecuted || hasBlockingChecks"
                                :loading="submitting"
                                :data-test="buttonTestId"
                                class="flow-run-trigger-button"
                                type="primary"
                                nativeType="submit"
                                @click.prevent="() => { onSubmit(); executeClicked = true; }"
                            >
                                {{ $t(buttonText) }}
                            </KsButton>
                        </span>
                    </KsTooltip>
                </div>
            </div>
        </KsForm>
    </template>
</template>

<script setup lang="ts">
    import {ref, computed, watch, useId} from "vue"
    import type {Component} from "vue"
    import {useRouter, useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useToast} from "../../utils/toast"
    import type {KestraHttpError} from "../../utils/kestraHttp"
    import {buildScheduleDateParam, isPastScheduleDate, isScheduleDayDisabled} from "../../utils/scheduleDate"
    import {dateUtils} from "@kestra-io/design-system"
    import {useCoreStore} from "../../stores/core"
    import {useApiStore} from "../../stores/api"
    import {useMiscStore} from "override/stores/misc"
    import {useExecutionsStore} from "../../stores/executions"
    import {usePlaygroundStore} from "../../stores/playground"
    import {useFlowStore, isSuccessfulFlowSaveOutcome} from "../../stores/flow"
    import {useUnsavedChangesStore} from "../../stores/unsavedChanges"
    import {useFlowEditorActions} from "./useFlowEditorActions"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import type {Label, Execution, Check, ValidationResponse} from "../../stores/executions"
    import type {Flow} from "../../stores/flow"
    import {buildExecutionLabelStrings, hasForbiddenUserSystemLabels, hasInvalidLabelKeys, type ExecutionLabelInput} from "../../utils/executionLabels"
    import {executeTask, normalizeInputValues} from "../../utils/submitTask"
    import {getAllTaskIds} from "../../utils/flowUtils"
    import {executeFlowBehaviours, storageKeys} from "../../utils/constants"
    import {WEBHOOK_TRIGGER_TYPE} from "../../utils/webhook"
    import {flattenInputs} from "../../utils/inputs"
    import {getPath} from "@kestra-io/design-system"
    import type {FormInstance} from "@kestra-io/design-system"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import ChevronLeft from "vue-material-design-icons/ChevronLeft.vue"
    import AlertCircle from "vue-material-design-icons/AlertCircle.vue"
    import PlayBoxOutline from "vue-material-design-icons/PlayBoxOutline.vue"
    import Play from "vue-material-design-icons/Play.vue"
    import Curl from "./Curl.vue"
    import WebhookCurl from "./WebhookCurl.vue"
    import InputsForm from "../../components/inputs/InputsForm.vue"
    import LabelInput from "../../components/labels/LabelInput.vue"
    import ValidationMessages from "./ValidationMessages.vue"
    import FailingChecksAlert from "../inputs/FailingChecksAlert.vue"

    export interface ReplaySubmitOptions {
        formRef: FormInstance
        id: string
        namespace: string
        inputs: Record<string, unknown>
        labels: string[]
        scheduleDate: string | undefined
        breakpoints?: string[]
    }

    export interface SelectedTrigger {
        inputs?: Record<string, unknown>
    }

    const props = withDefaults(defineProps<{
        redirect?: boolean
        embed?: boolean
        replaySubmit?: ((options: ReplaySubmitOptions) => void | Promise<void>) | null
        selectedTrigger?: SelectedTrigger
        buttonText?: string
        buttonIcon?: Component
        buttonTestId?: string
        autoPrefill?: boolean
        renderLabels?: string[]
        replay?: {executionId: string; taskRunId?: string; revision?: number}
        validate?: (formData?: FormData) => Promise<ValidationResponse>
        beforeExecute?: () => Promise<boolean>
    }>(), {
        replay: undefined,
        redirect: true,
        embed: false,
        replaySubmit: null,
        selectedTrigger: undefined,
        buttonText: "launch execution",
        buttonIcon: () => Play as Component,
        buttonTestId: "execute-dialog-button",
        autoPrefill: false,
        validate: undefined,
        renderLabels: undefined,
    })

    const emit = defineEmits<{
        executionTrigger: [execution?: Execution]
        updateInputs: [inputs: Record<string, unknown>]
        updateInputsNoDefault: [inputs: Record<string, unknown>]
        updateLabels: [labels: ExecutionLabelInput[]]
    }>()

    const {t} = useI18n({useScope: "global"})
    const toast = useToast()
    const router = useRouter()
    const route = useRoute()
    const apiStore = useApiStore()
    const coreStore = useCoreStore()
    const miscStore = useMiscStore()
    const executionsStore = useExecutionsStore()
    const playgroundStore = usePlaygroundStore()
    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const unsavedChangesStore = useUnsavedChangesStore()
    const editorActions = useFlowEditorActions()

    const openTab = ref("inputs")
    const inputs = ref<Record<string, unknown>>({})
    const inputsNoDefaults = ref<Record<string, unknown>>({})
    const executionLabels = ref<ExecutionLabelInput[]>([])
    const scheduleDate = ref<string | undefined>(undefined)
    const breakpoints = ref<string[]>([])
    const taskIds = computed(() => {
        return getAllTaskIds(flow.value)
    })
    const newTab = ref(localStorage.getItem(storageKeys.EXECUTE_FLOW_BEHAVIOUR) === executeFlowBehaviours.NEW_TAB)
    const executeClicked = ref(false)
    const submitting = ref(false)
    const checks = ref<Check[]>([])
    // wizard recap state: the footer Execute button only appears once every step is filled
    const inputsOnRecap = ref(false)

    const form = ref<FormInstance | null>(null)
    const inputsFormRef = ref<InstanceType<typeof InputsForm> | null>(null)
    const publishing = ref(false)

    const flow = computed<Flow | undefined>(() => executionsStore.flow as Flow | undefined)
    const execution = computed<Execution | undefined>(() => executionsStore.execution)

    const isEditedFlow = computed(() =>
        Boolean(flow.value && flowStore.flow?.namespace === flow.value.namespace && flowStore.flow?.id === flow.value.id),
    )

    const showUnsavedAlert = computed(() =>
        Boolean(flow.value && !flow.value.draft && !props.beforeExecute && isEditedFlow.value && flowStore.haveChange && unsavedChangesStore.unsavedChange),
    )

    const FLOW_ERRORS_COLLAPSE_THRESHOLD = 3
    const unsavedErrorsId = `unsaved-errors-${useId()}`
    const flowErrorsExpanded = ref(false)
    const flowErrorLines = computed(() => flowStore.flowErrors ?? [])
    const isFlowErrorsCollapsible = computed(() => flowErrorLines.value.length > FLOW_ERRORS_COLLAPSE_THRESHOLD)
    const visibleFlowErrors = computed(() =>
        isFlowErrorsCollapsible.value && !flowErrorsExpanded.value
            ? flowErrorLines.value.slice(0, FLOW_ERRORS_COLLAPSE_THRESHOLD)
            : flowErrorLines.value,
    )
    watch(isFlowErrorsCollapsible, () => {
        flowErrorsExpanded.value = false
    })

    const canPublishDraft = computed(() =>
        Boolean(flow.value && authStore.user?.isAllowed(resource.FLOW, action.UPDATE, flow.value.namespace)),
    )

    async function onPublishDraft() {
        if (!flow.value) return
        publishing.value = true
        try {
            const {namespace, id} = flow.value
            const outcome = await flowStore.publishDraft(flow.value)
            if (isSuccessfulFlowSaveOutcome(outcome)) {
                await executionsStore.loadFlowForExecution({namespace, flowId: id, store: true})
            }
        } catch (error) {
            if ((error as KestraHttpError)?.status === 401) {
                toast.error(t("errors.401.content"), t("errors.401.title"), {duration: 2000})
            }
        } finally {
            publishing.value = false
        }
    }

    // a flow with FORM inputs renders the wizard; the footer Execute is gated on the recap step
    const hasFormInputs = computed(() => (flow.value?.inputs ?? []).some((input: {type?: string}) => input.type === "FORM"))

    const haveBadLabels = computed(() =>
        executionLabels.value.some(label => (label.key && !label.value) || (!label.key && label.value)),
    )

    const haveForbiddenSystemLabels = computed(() =>
        hasForbiddenUserSystemLabels(executionLabels.value),
    )

    const haveInvalidLabelKeys = computed(() =>
        hasInvalidLabelKeys(executionLabels.value),
    )

    const validationClock = ref(Date.now())

    const hasPastScheduleDate = computed(() =>
        isPastScheduleDate(scheduleDate.value, new Date(validationClock.value)),
    )

    const validationMessages = computed(() => {
        const messages: string[] = []
        if (haveBadLabels.value) {
            messages.push(t("wrong labels"))
        }
        if (haveForbiddenSystemLabels.value) {
            messages.push(t("forbidden system labels"))
        }
        if (haveInvalidLabelKeys.value) {
            messages.push(t("invalid label key"))
        }
        if (hasPastScheduleDate.value) {
            messages.push(t("scheduleDateInPast"))
        }
        return messages
    })

    const flowCanBeExecuted = computed(() =>
        Boolean(flow.value && !flow.value.disabled && !haveBadLabels.value && !haveForbiddenSystemLabels.value && !haveInvalidLabelKeys.value && !hasPastScheduleDate.value),
    )

    const isDirty = computed(() =>
        Object.keys(inputsNoDefaults.value).length > 0 ||
        executionLabels.value.some(label => label.key || label.value) ||
        scheduleDate.value !== undefined,
    )

    const hasWebhookTriggers = computed(() => {
        if (!flow.value?.triggers) {
            return false
        }
        return flow.value.triggers.some(trigger =>
            trigger.type === WEBHOOK_TRIGGER_TYPE &&
            ("disabled" in trigger ? trigger.disabled === undefined || trigger.disabled === false : true),
        )
    })

    const blockingChecksCount = computed(() =>
        checks.value.filter(check => check.behavior === "BLOCK_EXECUTION").length,
    )
    const hasBlockingChecks = computed(() => blockingChecksCount.value > 0)

    // The dialog-footer Execute (FlowRunActions) must follow the wizard: hidden until the recap when
    // the flow has FORM inputs, so only one primary button shows (Next in-step, Execute on recap).
    const showExecuteButton = computed(() => !hasFormInputs.value || inputsOnRecap.value)

    const canPrefill = computed(() =>
        (openTab.value === "inputs" || openTab.value === "labels") &&
        Boolean(execution.value && (execution.value.inputs || hasExecutionLabels())),
    )

    function submit() {
        onSubmit()
        executeClicked.value = true
    }

    defineExpose({
        isDirty,
        submit,
        prefill: fillInputsFromExecution,
        canPrefill,
        flowCanBeExecuted,
        hasBlockingChecks,
        blockingChecksCount,
        showExecuteButton,
        submitting,
        validationMessages,
        buttonText: props.buttonText,
        buttonIcon: props.buttonIcon,
        buttonTestId: props.buttonTestId,
    })

    function getExecutionLabels(): Label[] {
        if (!execution.value?.labels) {
            return []
        }
        const flowLabels = flow.value?.labels
        if (!flowLabels) {
            return execution.value.labels
        }
        return execution.value.labels.filter(label =>
            !flowLabels.some(flowLabel => flowLabel.key === label.key && flowLabel.value === label.value),
        )
    }

    function hasExecutionLabels() {
        return getExecutionLabels().length > 0
    }

    function onChecksUpdate(values: Check[]) {
        checks.value = values
    }

    let autoPrefilled = false
    function onInputsFormReady() {
        if (props.autoPrefill && !autoPrefilled && canPrefill.value) {
            autoPrefilled = true
            fillInputsFromExecution()
        }
    }

    function fillInputsFromExecution() {
        // Add all labels except the one from flow to prevent duplicates
        const toIgnore: string[] = miscStore.configs?.hiddenLabelsPrefixes ?? []
        executionLabels.value = getExecutionLabels().filter(item => !toIgnore.some(prefix => item.key.startsWith(prefix)))

        const inputsForm = inputsFormRef.value
        if (!inputsForm || !flow.value?.inputs) {
            return
        }

        // execution.inputs is nested (FORM groups -> {environment:{region:"EU"}}); the model is
        // flat-keyed by dotted leaf id, so walk each leaf's dotted path into the nested inputs.
        const executionInputs = execution.value?.inputs ?? {}
        flattenInputs(flow.value.inputs)
            .forEach(leaf => {
                const value = getPath(executionInputs, leaf.id)
                if (value === undefined) {
                    return
                }
                inputsForm.prefillInputValue(leaf, value)
            })
    }

    // Adapter object for the legacy executeTask utility
    const submitor = {
        $router: router,
        $route: route,
        $toast: () => toast,
        $t: t,
    }

    function onSubmit() {
        validationClock.value = Date.now()

        if (form.value && flowCanBeExecuted.value && !submitting.value) {
            checks.value = []
            executeClicked.value = false
            coreStore.message = undefined
            submitting.value = true
            form.value.validate(async (valid: boolean) => {
                if (!valid) {
                    submitting.value = false
                    return
                }

                apiStore.posthogEvents({
                    type: "FLOW_EXECUTION",
                    action: "submit",
                    // Replay-with-inputs bypasses triggerExecution, so it never emits a matching
                    // `executed`: flagged so it can be excluded from the submit/executed funnel.
                    is_replay: Boolean(props.replaySubmit),
                })

                const mergedInputs = props.selectedTrigger?.inputs
                    ? {...props.selectedTrigger.inputs, ...inputsNoDefaults.value}
                    : inputsNoDefaults.value

                const labelStrings = buildExecutionLabelStrings(executionLabels.value)
                let stayedExecution: Execution | undefined

                try {
                    if (props.replaySubmit) {
                        await props.replaySubmit({
                            formRef: form.value!,
                            id: flow.value!.id,
                            namespace: flow.value!.namespace,
                            inputs: mergedInputs,
                            labels: labelStrings,
                            scheduleDate: scheduleDate.value,
                            breakpoints: breakpoints.value,
                        })
                    } else {
                        if (flow.value) {
                            if (playgroundStore.showInputPrompt) {
                                const formData = normalizeInputValues(flattenInputs(flow.value.inputs), inputs.value)
                                await playgroundStore.runUntilTask(
                                    playgroundStore.actionOptions?.taskId, 
                                    playgroundStore.actionOptions?.runDownstreamTasks || false, 
                                    formData,
                                )
                                playgroundStore.showInputPrompt = false
                                playgroundStore.actionOptions = undefined
                            } else {
                                if (props.beforeExecute && !(await props.beforeExecute())) return
                                const keepEditorOpen = props.redirect && !newTab.value && isEditedFlow.value && unsavedChangesStore.unsavedChange
                                const started = await executeTask(submitor, flow.value, mergedInputs, {
                                    redirect: props.redirect && !keepEditorOpen,
                                    newTab: newTab.value,
                                    id: flow.value.id,
                                    namespace: flow.value.namespace,
                                    // Drafts are playground-only: omit the revision so the backend runs the latest published one.
                                    revision: flow.value.draft ? undefined : flow.value.revision,
                                    labels: labelStrings,
                                    scheduleDate: buildScheduleDateParam(
                                        scheduleDate.value,
                                        dateUtils.currentTimezone(),
                                    ),
                                    nextStep: true,
                                    breakpoints: breakpoints.value,
                                })
                                if (keepEditorOpen) stayedExecution = started
                            }
                        }
                    }
                    executeClicked.value = true
                    emit("executionTrigger", stayedExecution)
                } catch {
                    // API errors are surfaced by the global axios error handler
                } finally {
                    submitting.value = false
                }
            })
        }
    }

    watch(scheduleDate, () => {
        validationClock.value = Date.now()
    })

    watch(inputs, () => {
        emit("updateInputs", inputs.value)
    }, {deep: true})

    watch(inputsNoDefaults, () => {
        emit("updateInputsNoDefault", inputsNoDefaults.value)
    }, {deep: true})

    watch(executionLabels, () => {
        emit("updateLabels", executionLabels.value)
    }, {deep: true})
</script>

<style scoped>
    .failing-checks-footer {
        position: sticky;
        bottom: 0;
        z-index: var(--ks-z-sticky);
        background: var(--ks-bg-surface);
    }

    .draft-publish-action {
        margin-top: var(--ks-spacing-2);
    }

    .publish-and-execute-anchor {
        display: inline-block;
    }

    .unsaved-errors {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        gap: var(--ks-spacing-2);
        margin-top: var(--ks-spacing-2);
    }

    .unsaved-errors-header {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        color: var(--ks-text-error);
    }

    .unsaved-errors-icon {
        color: var(--ks-status-error);
    }

    .unsaved-errors-list {
        margin: 0;
        padding-left: var(--ks-spacing-5);
        color: var(--ks-text-error);
        overflow-wrap: break-word;
    }

    .unsaved-errors-blocked {
        margin: 0;
    }

    .bottom-buttons {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-4);
        margin-top: var(--ks-spacing-4);
    }

    .secondary-actions {
        display: grid;
        grid-auto-flow: column;
        grid-auto-columns: 1fr;
        gap: var(--ks-spacing-2);

        & > * {
            margin: 0;
        }
    }

    .execute-row {
        display: flex;
        align-items: center;
        justify-content: flex-end;
        flex-wrap: wrap;
        gap: var(--ks-spacing-2);
    }

    .execution-pane {
        margin-top: var(--ks-spacing-4);
    }
</style>
