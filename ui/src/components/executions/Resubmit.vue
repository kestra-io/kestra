<template>
    <component
        :is="component"
        :icon="Refresh"
        :disabled="!enabled"
        data-test="task-run-resubmit"
        @click="confirmResubmit"
    >
        <span v-if="labeled || component !== 'KsButton'">{{ $t("resubmit") }}</span>
    </component>
</template>

<script setup lang="ts">
    import {computed, h} from "vue"
    import {I18nT, useI18n} from "vue-i18n"
    import Refresh from "vue-material-design-icons/Refresh.vue"
    import {State} from "@kestra-io/design-system"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import {type Execution, useExecutionsStore} from "../../stores/executions"
    import {useToast} from "../../utils/toast"
    import type {ExecutionTaskRun} from "./executionTaskRun"

    const props = withDefaults(defineProps<{
        component?: string
        labeled?: boolean
        execution: Execution
        taskRun: ExecutionTaskRun
    }>(), {
        component: "KsButton",
        labeled: false,
    })

    const emit = defineEmits<{
        follow: []
    }>()

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const authStore = useAuthStore()
    const toast = useToast()

    const enabled = computed(() => {
        if (!(authStore.user?.isAllowed(resource.EXECUTION, action.UPDATE, props.execution.namespace))) {
            return false
        }

        if ((props.taskRun as {resubmitted?: boolean}).resubmitted) {
            return false
        }

        return !State.isTerminated(props.execution.state.current) && props.taskRun.state.current === State.SUBMITTED
    })

    function confirmResubmit() {
        const message = () => h(I18nT, {keypath: "resubmit confirm", tag: "span", scope: "global"}, {
            task: () => h("code", props.taskRun.taskId),
            id: () => h("code", props.execution.id),
        })

        toast.confirm(message, async () => {
            await executionsStore.resubmit({
                executionId: props.execution.id,
                taskRunId: props.taskRun.id,
            })
            emit("follow")
            toast.success(t("resubmit done"))
        })
    }
</script>
