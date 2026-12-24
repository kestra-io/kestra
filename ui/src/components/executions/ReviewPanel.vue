<template>
    <Teleport v-if="shown" to="#app-body">
        <aside v-show="open" class="review-panel" :aria-label="$t('approval.review')" data-test="review-panel">
            <header class="header">
                <span>{{ $t("approval.review") }}</span>
                <KsIconButton :aria-label="$t('close')" data-test="review-panel-close" @click="open = false">
                    <Close />
                </KsIconButton>
            </header>

            <ReviewForm
                v-if="waiting"
                :key="shown.taskRun.id"
                class="body"
                :execution
                :taskRun="shown.taskRun"
                :task="shown.task"
                :afterReview
                :readonly="!enabled"
                @reviewed="reviewedId = shown.taskRun.id"
            >
                <template #default="{due, outputs}">
                    <component :is="approvalReviewDetailsComponent" v-if="approvalReviewDetailsComponent" :execution :taskRun="shown.taskRun" :outputs />
                    <div v-if="due" class="field">
                        <span class="field-label">{{ $t("approval.deadline") }}</span>
                        <KsDateAgo :date="due" />
                    </div>
                    <KsAlert v-if="checked && !enabled" type="info" :closable="false" :title="$t('approval.not reviewer')" data-test="review-panel-refused" />
                </template>
            </ReviewForm>
            <ReviewOutcome v-else :key="`${shown.taskRun.id}-outcome`" class="body" :execution :taskRun="shown.taskRun" />
        </aside>
    </Teleport>
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useRoute, useRouter} from "vue-router"
    import {useMediaQuery} from "@vueuse/core"
    import {State} from "@kestra-io/design-system"
    import Close from "vue-material-design-icons/Close.vue"
    import ReviewForm from "./ReviewForm.vue"
    import ReviewOutcome from "./ReviewOutcome.vue"
    import {useApprovalReviewer} from "../../composables/useApprovalReviewer"
    import {findApprovalTask, findApprovalTaskRun} from "../../utils/approval"
    import {useExecutionsStore, type Execution} from "../../stores/executions"
    import {approvalReviewDetailsComponent, useReviewReturn, type ApprovalLink} from "override/components/executions/overview/OverviewExtensions"

    const props = defineProps<{
        execution: Execution;
    }>()

    const open = defineModel<boolean>("open", {default: false})

    const route = useRoute()
    const router = useRouter()
    const coversPage = useMediaQuery("(max-width: 1023px)")
    const executionsStore = useExecutionsStore()
    const reviewReturn = useReviewReturn()

    const shownId = ref<string>()
    const reviewedId = ref<string>()
    const afterReview = ref<ApprovalLink>()

    const find = (id: string | undefined) => {
        const taskRun = id === undefined ? undefined : props.execution.taskRunList?.find(candidate => candidate.id === id)
        const task = taskRun && findApprovalTask(executionsStore.flow, taskRun.taskId)
        return task ? {taskRun, task} : undefined
    }

    const shown = computed(() => find(shownId.value))
    const waiting = computed(() => shown.value?.taskRun.state.current === State.PAUSED && reviewedId.value !== shown.value.taskRun.id)
    const {enabled, checked} = useApprovalReviewer(() => props.execution, () => shownId.value ?? "")

    const pendingId = computed(() => findApprovalTaskRun(props.execution, executionsStore.flow, State.PAUSED)?.taskRun.id)
    const requestedId = computed(() => typeof route.query.review === "string" ? route.query.review : undefined)

    const isUnknownRequest = computed(() => requestedId.value !== undefined
        && props.execution.taskRunList !== undefined
        && executionsStore.flow?.namespace === props.execution.namespace
        && executionsStore.flow?.id === props.execution.flowId
        && find(requestedId.value) === undefined)

    const readyRequestId = computed(() => {
        const requested = find(requestedId.value)
        return requested && (requested.taskRun.state.current as string) !== State.PAUSING ? requested.taskRun.id : undefined
    })

    function clearRequest() {
        const {review: _review, ...query} = route.query
        router.replace({query})
    }

    function showPending() {
        if (pendingId.value !== undefined) {
            shownId.value = pendingId.value
            open.value = !coversPage.value
        }
    }

    watch(pendingId, () => {
        if (requestedId.value === undefined) {
            showPending()
        }
    }, {immediate: true})

    watch(readyRequestId, (id) => {
        if (id === undefined) {
            return
        }
        afterReview.value = reviewReturn()
        shownId.value = id
        open.value = true
        clearRequest()
    }, {immediate: true})

    watch(isUnknownRequest, (unknown) => {
        if (unknown) {
            showPending()
            clearRequest()
        }
    }, {immediate: true})
</script>

<style scoped>
    .review-panel {
        display: flex;
        flex: none;
        flex-direction: column;
        width: 22rem;
        border-left: 1px solid var(--ks-border-default);
        background: var(--ks-bg-surface);
    }

    .header {
        display: flex;
        flex: none;
        align-items: center;
        justify-content: space-between;
        padding: var(--ks-spacing-4);
        background-color: var(--ks-bg-base);
        border-bottom: 1px solid var(--ks-border-default);
        color: var(--ks-text-primary);
        font-weight: var(--ks-font-weight-bold);
    }

    .body {
        min-height: 0;
        padding: var(--ks-spacing-4);
        overflow-y: auto;
    }

    .field {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-1);
    }

    .field-label {
        font-size: var(--ks-font-size-xs);
        font-weight: var(--ks-font-weight-semibold);
        text-transform: uppercase;
        letter-spacing: 0.04em;
        color: var(--ks-text-secondary);
    }

    /* Too narrow to sit next to the page: the negative margin lays the panel over it. */
    @media (max-width: 1023px) {
        .review-panel {
            position: relative;
            z-index: var(--ks-z-dropdown);
            margin-left: -22rem;
        }
    }

    @media (max-width: 767px) {
        .review-panel {
            position: absolute;
            inset: 0;
            width: auto;
            margin-left: 0;
            border-left: 0;
        }
    }
</style>
