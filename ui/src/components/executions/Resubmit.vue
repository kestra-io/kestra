<template>
    <component
        :is="component"
        :icon="Refresh"
        :disabled="!enabled || resubmitting"
        data-test="task-run-resubmit"
        @click="confirmResubmit"
    >
        <span v-if="labeled || component !== 'KsButton'">{{ $t("resubmit") }}</span>
    </component>
</template>

<script setup lang="ts">
    import {computed, h, ref} from "vue"
    import {I18nT, useI18n} from "vue-i18n"
    import Refresh from "vue-material-design-icons/Refresh.vue"
    import {State} from "@kestra-io/design-system"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import {type Execution, useExecutionsStore} from "../../stores/executions"
    import type {Flow} from "../../stores/flow"
    import {findTaskById} from "../../utils/flowUtils"
    import {useToast} from "../../utils/toast"
    import type {ExecutionTaskRun} from "./executionTaskRun"

    const props = withDefaults(defineProps<{
        component?: string
        labeled?: boolean
        execution: Execution
        taskRun: ExecutionTaskRun
        flow?: Partial<Pick<Flow, "afterExecution">>
    }>(), {
        component: "KsButton",
        labeled: false,
        flow: undefined,
    })

    const emit = defineEmits<{
        follow: []
    }>()

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const authStore = useAuthStore()
    const toast = useToast()
    const resubmitting = ref(false)

    const enabled = computed(() => {
        if (!(authStore.user?.isAllowed(resource.EXECUTION, action.UPDATE, props.execution.namespace))) {
            return false
        }

        const isAfterExecution = findTaskById(props.flow?.afterExecution, props.taskRun.taskId) !== undefined

        return (!State.isTerminated(props.execution.state.current) || isAfterExecution)
            && props.execution.state.current !== State.KILLING
            && props.taskRun.state.current === State.SUBMITTED
    })

    async function confirmResubmit() {
        if (!enabled.value || resubmitting.value) {
            return
        }

        resubmitting.value = true
        const executionId = props.execution.id
        const taskRunId = props.taskRun.id
        const message = () => h(I18nT, {keypath: "resubmit confirm", tag: "span", scope: "global"}, {
            task: () => h("code", props.taskRun.taskId),
            id: () => h("code", executionId),
        })

        try {
            await toast.confirm(message, async () => {
                if (!enabled.value || executionId !== props.execution.id || taskRunId !== props.taskRun.id) {
                    return
                }
                await executionsStore.resubmit({executionId, taskRunId})
                emit("follow")
                toast.success(t("resubmit done"))
            })
        } finally {
            resubmitting.value = false
        }
    }
</script>
