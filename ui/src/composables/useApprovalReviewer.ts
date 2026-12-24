import {computed, ref, watch} from "vue"
import resource from "../models/resource"
import action from "../models/action"
import {findApprovalTask, findApprovalTaskRun} from "../utils/approval"
import {useExecutionsStore, type Execution} from "../stores/executions"
import {useAuthStore} from "override/stores/auth"

/** @param flow the flow of the execution, for a screen that shows it without loading it into the store: `null` while that screen is still loading it, `undefined` to read the store's flow */
export function useApprovalReviewer(execution: () => Execution | undefined, taskRunId?: () => string | undefined, flow?: () => unknown) {
    const executionsStore = useExecutionsStore()
    const currentFlow = () => {
        const hosted = flow?.()
        return hosted === undefined ? executionsStore.flow : hosted
    }
    const authStore = useAuthStore()

    const approval = computed(() => {
        const current = execution()
        if (current === undefined) {
            return undefined
        }
        const requestedId = taskRunId?.()
        if (requestedId === undefined) {
            return findApprovalTaskRun(current, currentFlow(), "PAUSED")
        }
        const taskRun = current.taskRunList?.find(candidate => candidate.id === requestedId)
        const task = taskRun?.state.current === "PAUSED" ? findApprovalTask(currentFlow(), taskRun.taskId) : undefined
        return taskRun && task ? {taskRun, task} : undefined
    })
    const permitted = computed(() => authStore.user?.isAllowed(resource.EXECUTION, action.REVIEW, execution()?.namespace) === true)
    const allowed = ref(false)
    const checkedTaskRunId = ref<string>()

    watch(
        [permitted, () => execution()?.id, () => approval.value?.taskRun.id],
        async ([isPermitted, id, approvalTaskRunId]) => {
            allowed.value = false
            checkedTaskRunId.value = undefined
            if (!isPermitted || id === undefined || approvalTaskRunId === undefined) {
                return
            }
            const isAllowed = await executionsStore.isReviewAllowed({id, taskRunId: approvalTaskRunId})
            if (id === execution()?.id && approvalTaskRunId === approval.value?.taskRun.id) {
                allowed.value = isAllowed
                checkedTaskRunId.value = approvalTaskRunId
            }
        },
        {immediate: true},
    )

    const checked = computed(() => !permitted.value || approval.value === undefined || checkedTaskRunId.value === approval.value.taskRun.id)
    const enabled = computed(() => approval.value !== undefined && permitted.value && allowed.value)

    return {approval, enabled, checked}
}
