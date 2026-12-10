<template>
    <div class="trigger-flow-wrapper">
        <span data-onboarding-target="flow-execute-button">
            <slot name="button" :execute="() => onClick()" :disabled="isDisabled()">
                <KsButton
                    id="execute-button"
                    :icon="PlayIcon"
                    :type="type"
                    :disabled="isDisabled()"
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
                <KsFormItem :label="$t('namespace')">
                    <KsSelect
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
                    v-if="localNamespace && executionsStore.flowsExecutable.length > 0"
                    :label="$t('flow')"
                >
                    <KsSelect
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
                <KsFormItem v-if="localFlow" :label="$t('inputs')">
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
    import {ref, computed, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useToast} from "../../utils/toast"
    import {useApiStore} from "../../stores/api"
    import {useExecutionsStore, type ValidationResponse} from "../../stores/executions"
    import {useFlowStore} from "../../stores/flow"
    import FlowRun, {type ReplaySubmitOptions} from "./FlowRun.vue"
    import FlowRunActions from "./FlowRunActions.vue"
    import {useIsMobile} from "../../composables/useIsMobile"
    import FlowWarningDialog from "./FlowWarningDialog.vue"
    import PlayIcon from "vue-material-design-icons/Play.vue"
    import type {FlowForExecution} from "@kestra-io/kestra-sdk"

    const props = withDefaults(defineProps<{
        flowId?: string
        namespace?: string
        disabled?: boolean
        type?: "default" | "primary" | "success" | "warning" | "info" | "danger" | "text" | ""
        flowSource?: string | null
        submit?: ((options: ReplaySubmitOptions) => void | Promise<void>) | null
        lazy?: boolean
        renderLabels?: string[]
        compact?: boolean
        label?: string
        validate?: (formData?: FormData) => Promise<ValidationResponse>
        /** Opens the dialog in its publishing mode on a click, not only on a publish request. */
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

    // A request left by a save whose button never mounted must not open the dialog on a later page
    const EXECUTE_REQUEST_TTL_MS = 2000

    const {t} = useI18n({useScope: "global"})
    const isMobile = useIsMobile()
    const iconOnly = computed(() => props.compact && isMobile.value)
    const toast = useToast()
    const apiStore = useApiStore()
    const executionsStore = useExecutionsStore()
    const flowStore = useFlowStore()

    const isOpen = ref(false)
    const isSelectFlowOpen = ref(false)
    const flowRunRef = ref<InstanceType<typeof FlowRun> | null>(null)
    const flowRunActionsRef = ref<InstanceType<typeof FlowRunActions> | null>(null)
    const publishOnSubmit = ref(false)
    const selectFlowRunRef = ref<InstanceType<typeof FlowRun> | null>(null)
    const localFlow = ref<FlowForExecution | undefined>(undefined)
    const localNamespace = ref<string | undefined>(undefined)

    function trackExecutionAction(action: string) {
        apiStore.posthogEvents({
            type: "FLOW_EXECUTION",
            action,
        })
    }

    async function handleExecutionStart() {
        closeModal()
        // a caller that overrides the submission owns the user feedback too, otherwise it toasts twice
        if (!props.submit) {
            toast.success(t("execution_started"))
        }
    }

    function isDisabled() {
        return props.disabled || executionsStore.flow?.deleted
    }

    async function loadDefinition() {
        await executionsStore.loadFlowForExecution({
            flowId: props.flowId!,
            namespace: props.namespace!,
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
        }
        isOpen.value = newValue
    }

    // Without a revision the backend validates against the published one, which lacks the draft's inputs.
    function validateDraft(formData?: FormData) {
        const {namespace, id, revision} = executionsStore.flow!
        return executionsStore.validateExecution({namespace, id, revision, formData, labels: props.renderLabels})
    }

    function onOpened() {
        flowRunActionsRef.value?.focusExecute()
    }

    async function onClick(publish = props.publishFirst) {
        publishOnSubmit.value = publish && props.publish !== undefined
        if (publishOnSubmit.value && props.saveDraft && !(await props.saveDraft())) return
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
        (value, previous) => {
            if (!value) return
            const isStaleOnMount = previous === undefined && Date.now() - flowStore.executeFlowRequestedAt > EXECUTE_REQUEST_TTL_MS
            if (isStaleOnMount) {
                flowStore.executeFlow = false
            } else if (!isDisabled()) {
                flowStore.executeFlow = false
                onClick(value === "publish" || props.publishFirst)
            }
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
