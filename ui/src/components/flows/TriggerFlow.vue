<template>
    <div class="trigger-flow-wrapper">
        <span data-onboarding-target="flow-execute-button">
            <slot name="button" :execute="() => onClick()" :disabled="isDisabled()">
                <KsButton
                    data-test="trigger-flow-execute"
                    id="execute-button"
                    :icon="PlayIcon"
                    :type="type"
                    :disabled="isDisabled()"
                    :loading="savingDraft"
                    :square="iconOnly"
                    :aria-label="iconOnly ? (label ?? $t('execute')) : undefined"
                    @click="onClick()"
                >
                    <template v-if="!iconOnly" #default>
                        {{ label ?? $t("execute") }}
                    </template>
                </KsButton>
            </slot>
        </span>
        <KsDialog
            data-test="trigger-flow-dialog"
            id="execute-flow-dialog"
            v-model="isOpen"
            destroyOnClose
            :showClose="true"
            :dirty="flowRunRef?.isDirty"
            :dirtyMessage="$t('discard execution confirmation')"
            :beforeClose="beforeClose"
            :appendToBody="true"
            scrollable
            large
            @opened="onOpened"
        >
            <template #header>
                <i18n-t keypath="execute the flow" tag="span" scope="global">
                    <template #id><code>{{ flowId }}</code></template>
                </i18n-t>
            </template>
            <FlowRun
                :key="flowRunKey"
                ref="flowRunRef"
                :embed="true"
                :renderLabels="renderLabels"
                :replaySubmit="submit"
                :validate="publishOnSubmit ? validateDraft : validate"
                :beforeExecute="publishOnSubmit ? publish : undefined"
                :buttonText="publishOnSubmit ? 'publish_and_execute' : undefined"
                @execution-trigger="handleExecutionStart"
            />
            <template #footer>
                <FlowRunActions ref="flowRunActionsRef" :flowRun="flowRunRef" :onCancel="reset" />
            </template>
        </KsDialog>
        <KsDialog
            data-test="trigger-flow-is-select-flow-open-dialog"
            v-if="isSelectFlowOpen"
            v-model="isSelectFlowOpen"
            destroyOnClose
            :dirty="selectFlowRunRef?.isDirty"
            :dirtyMessage="$t('discard execution confirmation')"
            :beforeClose="beforeClose"
            :appendToBody="true"
            scrollable
            large
        >
            <KsForm
                labelPosition="top"
            >
                <KsFormItem data-test="trigger-flow-namespace-field" :label="$t('namespace')">
                    <KsSelect
                        data-test="trigger-flow-local-namespace-select"
                        v-model="localNamespace"
                    >
                        <KsOption
                            v-for="np in executionsStore.namespaces"
                            :key="np"
                            :label="np"
                            :value="np"
                        />
                    </KsSelect>
                </KsFormItem>
                <KsFormItem
                    data-test="trigger-flow-field"
                    v-if="localNamespace && executionsStore.flowsExecutable.length > 0"
                    :label="$t('flow')"
                >
                    <KsSelect
                        data-test="trigger-flow-local-flow-select"
                        v-model="localFlow"
                        valueKey="id"
                    >
                        <KsOption
                            v-for="exFlow in executionsStore.flowsExecutable"
                            :key="exFlow.id"
                            :label="exFlow.id"
                            :value="exFlow"
                        />
                    </KsSelect>
                </KsFormItem>
                <KsFormItem data-test="trigger-flow-inputs-field" v-if="localFlow" :label="$t('inputs')">
                    <div class="flow-inputs">
                        <FlowRun ref="selectFlowRunRef" :embed="true" @execution-trigger="handleExecutionStart" />
                    </div>
                </KsFormItem>
            </KsForm>
            <template #footer>
                <FlowRunActions :flowRun="selectFlowRunRef" :onCancel="reset" />
            </template>
        </KsDialog>
    </div>
</template>


<script setup lang="ts">
    import {ref, computed, nextTick, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import {useToast} from "../../utils/toast"
    import {useApiStore} from "../../stores/api"
    import {useExecutionsStore, type Execution, type ValidationResponse} from "../../stores/executions"
    import {useFlowStore} from "../../stores/flow"
    import FlowRun, {type ReplaySubmitOptions} from "./FlowRun.vue"
    import FlowRunActions from "./FlowRunActions.vue"
    import {useIsMobile} from "../../composables/useIsMobile"
    import FlowWarningDialog from "./FlowWarningDialog.vue"
    import {executionLocation} from "../../utils/submitTask"
    import PlayIcon from "vue-material-design-icons/Play.vue"
    import type {FlowForExecution} from "@kestra-io/kestra-sdk"

    const props = withDefaults(defineProps<{
        flowId?: string
        namespace?: string
        revision?: number
        disabled?: boolean
        type?: "default" | "primary" | "success" | "warning" | "info" | "danger" | "text" | ""
        flowSource?: string | null
        submit?: ((options: ReplaySubmitOptions) => void | Promise<void>) | null
        lazy?: boolean
        renderLabels?: string[]
        compact?: boolean
        label?: string
        answersExecuteRequest?: boolean
        validate?: (formData?: FormData) => Promise<ValidationResponse>
        publishFirst?: boolean
        saveDraft?: () => Promise<boolean>
        publish?: () => Promise<boolean>
    }>(), {
        disabled: false,
        type: "primary",
        flowSource: null,
        submit: null,
        lazy: false,
        renderLabels: undefined,
        compact: false,
        validate: undefined,
    })

    const {t} = useI18n({useScope: "global"})
    const isMobile = useIsMobile()
    const iconOnly = computed(() => props.compact && isMobile.value)
    const toast = useToast()
    const router = useRouter()
    const route = useRoute()
    const apiStore = useApiStore()
    const executionsStore = useExecutionsStore()
    const flowStore = useFlowStore()

    const isOpen = ref(false)
    const isSelectFlowOpen = ref(false)
    const flowRunRef = ref<InstanceType<typeof FlowRun> | null>(null)
    const flowRunActionsRef = ref<InstanceType<typeof FlowRunActions> | null>(null)
    const publishOnSubmit = ref(false)
    const flowRunKey = ref(0)
    const savingDraft = ref(false)
    const selectFlowRunRef = ref<InstanceType<typeof FlowRun> | null>(null)
    const localFlow = ref<FlowForExecution | undefined>(undefined)
    const localNamespace = ref<string | undefined>(undefined)

    function trackExecutionAction(action: string) {
        apiStore.posthogEvents({
            type: "FLOW_EXECUTION",
            action,
        })
    }

    async function handleExecutionStart(stayedExecution?: Execution) {
        closeModal()
        // a caller that overrides the submission owns the user feedback too, otherwise it toasts twice
        if (props.submit) return
        if (!stayedExecution) {
            toast.success(t("execution_started"))
            return
        }
        toast.success(t("execution_started"), undefined, {
            duration: 0,
            action: {
                label: t("view_execution"),
                onClick: () => {
                    window.open(router.resolve(executionLocation(stayedExecution, route.params.tenant)).href, "_blank")
                },
            },
        })
    }

    function isDisabled() {
        return props.disabled || executionsStore.flow?.deleted
    }

    async function loadDefinition() {
        await executionsStore.loadFlowForExecution({
            flowId: props.flowId!,
            namespace: props.namespace!,
            revision: props.revision,
            store: true,
        })
    }

    function closeModal() {
        isOpen.value = false
    }

    function reset() {
        isOpen.value = false
        isSelectFlowOpen.value = false
        localFlow.value = undefined
        localNamespace.value = undefined
    }

    function beforeClose(done: () => void) {
        reset()
        done()
    }

    async function toggleModal(newValue?: boolean) {
        if (newValue === undefined) {
            newValue = !isOpen.value
        }
        if (newValue) {
            // wait for flow to be set before opening the dialog
            await loadDefinition()
            if (isOpen.value) {
                flowRunKey.value++
                await nextTick()
                onOpened()
            }
        }
        isOpen.value = newValue
    }

    function validateDraft(formData?: FormData) {
        const {namespace, id, revision} = executionsStore.flow!
        return executionsStore.validateExecution({namespace, id, revision, formData, labels: props.renderLabels})
    }

    function onOpened() {
        if (publishOnSubmit.value) flowRunActionsRef.value?.focusExecute()
    }

    async function onClick(publish = props.publishFirst) {
        if (savingDraft.value || (publish && !props.publish)) return
        const wasPublishing = publishOnSubmit.value
        publishOnSubmit.value = publish
        if (publishOnSubmit.value && props.saveDraft) {
            savingDraft.value = true
            const saved = await props.saveDraft().finally(() => savingDraft.value = false)
            if (!saved) {
                publishOnSubmit.value = wasPublishing
                return
            }
        }
        trackExecutionAction("open_modal")
        if (checkForTrigger.value) {
            toast.confirm(FlowWarningDialog, () => toggleModal(), false, false)
        } else if (computedNamespace.value !== undefined && computedFlowId.value !== undefined) {
            toggleModal(true)
        } else {
            executionsStore.loadNamespaces()
            isSelectFlowOpen.value = !isSelectFlowOpen.value
        }
    }

    const computedFlowId = computed(() =>
        props.flowId ?? localFlow.value?.id,
    )

    const computedNamespace = computed(() =>
        props.namespace ?? localNamespace.value,
    )

    const checkForTrigger = computed(() => {
        if (props.flowSource) {
            const triggerRegex = /\{\{\s*\(?\s*(\|\||&&)?\s*trigger\s*(\.\w+|\|\s*\w+)?\s*\}\}/
            return triggerRegex.test(props.flowSource)
        }
        return false
    })

    watch(
        () => flowStore.executeFlow,
        (value) => {
            if (!value || !props.answersExecuteRequest) return
            flowStore.executeFlow = false
            if (!isDisabled()) onClick(value === "publish" || props.publishFirst)
        },
        {immediate: true},
    )

    watch(
        () => props.flowId,
        () => {
            if (!props.flowId) {
                return
            }
            
            loadDefinition()
        },
        {immediate: !props.lazy},
    )

    watch(
        localNamespace,
        () => {
            if (!localNamespace.value) {
                return
            }
            executionsStore.loadFlowsExecutable({
                namespace: localNamespace.value,
            })
        },
        {immediate: true},
    )

    watch(
        localFlow,
        () => {
            if (!localFlow.value) {
                return
            }
            executionsStore.flow = localFlow.value
        },
        {immediate: true},
    )
</script>

<style scoped>
    .trigger-flow-wrapper {
        display: inline;
    }

    .flow-inputs {
        width: 100%;
    }
</style>
