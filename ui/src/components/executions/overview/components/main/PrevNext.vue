<template>
    <div v-if="canList" id="buttons" data-test="prev-next">
        <KsButton
            class="nav-button"
            data-test="prev-next-navigate"
            :icon="ChevronLeft"
            :disabled="!results.previous"
            @click="navigate('previous')"
        >
            {{ $t("prev_execution") }}
        </KsButton>

        <KsButton class="nav-button" data-test="prev-next-execution" :disabled="!results.next" @click="navigate('next')">
            {{ $t("next_execution") }}
            <KsIcon class="next-icon">
                <ChevronRight />
            </KsIcon>
        </KsButton>
    </div>
</template>

<script setup lang="ts">
    import {computed, onMounted, ref} from "vue"

    import {useRouter} from "vue-router"
    const router = useRouter()

    import type {ApiLightExecution} from "@kestra-io/kestra-sdk"
    import {
        Execution,
        useExecutionsStore,
    } from "../../../../../stores/executions"
    const store = useExecutionsStore()

    import {createLink} from "../../utils/links"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../../../../models/resource"
    import action from "../../../../../models/action"

    import ChevronLeft from "vue-material-design-icons/ChevronLeft.vue"
    import ChevronRight from "vue-material-design-icons/ChevronRight.vue"

    const props = defineProps<{ execution: Execution }>()

    const authStore = useAuthStore()
    const canList = computed(() => !authStore.user || authStore.user.hasAnyAction(resource.EXECUTION, action.LIST))

    // The search endpoint returns light executions; only the routing fields are read here.
    const results = ref<{
        previous: ApiLightExecution | null;
        current: Execution;
        next: ApiLightExecution | null;
    }>({
        previous: null,
        current: props.execution,
        next: null,
    })

    const loadExecutions = async () => {
        const baseParams = {
            "filters[namespace][EQUALS]": props.execution.namespace,
            "filters[flowId][EQUALS]": props.execution.flowId,
            size: 1,
        }

        const [newerRes, olderRes] = await Promise.all([
            // one execution AFTER (more recent than) current startDate
            store.findExecutions({
                ...baseParams,
                "filters[startDate][GREATER_THAN]": props.execution.state.startDate,
                sort: "state.startDate:asc",
            }),
            // one execution BEFORE (older than) current startDate
            store.findExecutions({
                ...baseParams,
                "filters[startDate][LESS_THAN]": props.execution.state.startDate,
                sort: "state.startDate:desc",
            }),
        ])

        results.value = {
            previous: newerRes.results?.[0] ?? null,
            current: props.execution,
            next: olderRes.results?.[0] ?? null,
        }
    }

    const navigate = async (direction: "previous" | "next") => {
        if (direction === "previous" && !results.value.previous) return
        if (direction === "next" && !results.value.next) return

        router.push(createLink("executions", results.value[direction]!))
    }

    onMounted(async () => {
        if (canList.value) {
            await loadExecutions()
        }
    })
</script>

<style scoped>

#buttons {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 1rem;

    .nav-button {
        font-size: var(--ks-font-size-sm);
    }

    .next-icon {
        margin-inline-start: var(--ks-spacing-1);
    }
}
</style>
