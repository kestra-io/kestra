<template>
    <template v-if="enabled && asItem">
        <NavBarAction data-test="kill" :icon="StopCircleOutline" @click="kill(true)">{{ $t('kill parents and subflow') }}</NavBarAction>
        <NavBarAction data-test="kill-only-parents" :icon="StopCircleOutline" @click="kill(false)">{{ $t('kill only parents') }}</NavBarAction>
    </template>
    <KsDropdown data-test="kill-dropdown" v-else-if="enabled" placement="bottom-end" class="kill-dropdown">
        <KsButton data-test="kill-stop-circle-outline" :icon="StopCircleOutline" @click="kill(true)">
            {{ $t("kill") }}
        </KsButton>
        <template #dropdown>
            <KsDropdownMenu class="m-dropdown-menu">
                <KsDropdownItem
                    data-test="kill-item"
                    :icon="StopCircleOutline"
                    danger
                    @click="kill(true)"
                >
                    {{ $t('kill parents and subflow') }}
                </KsDropdownItem>
                <KsDropdownItem
                    data-test="kill-only-parents-item"
                    :icon="StopCircleOutline"
                    danger
                    @click="kill(false)"
                >
                    {{ $t('kill only parents') }}
                </KsDropdownItem>
            </KsDropdownMenu>
        </template>
    </KsDropdown>
</template>

<script setup lang="ts">
    import {computed, inject} from "vue"
    import {useI18n} from "vue-i18n"
    import StopCircleOutline from "vue-material-design-icons/StopCircleOutline.vue"
    import NavBarAction from "../../../../layout/NavBarAction.vue"
    import {asItemKey} from "../../../../layout/navBarActionsContext"

    import {State} from "@kestra-io/design-system"

    import {useExecutionsStore} from "../../../../../stores/executions"
    import {useAuthStore} from "override/stores/auth"
    import {useToast} from "../../../../../utils/toast"
    import action from "../../../../../models/action"
    import resource from "../../../../../models/resource"

    const props = defineProps({
        execution: {
            type: Object,
            required: true,
        },
    })

    const {t} = useI18n()
    const authStore = useAuthStore()
    const executionsStore = useExecutionsStore()
    const toast = useToast()

    const asItem = inject(asItemKey, false)

    const user = computed(() => authStore.user)

    const enabled = computed(() => {
        if (!(user.value && user.value.isAllowed(resource.EXECUTION, action.KILL, props.execution.namespace))) {
            return false
        }

        return State.isKillable(props.execution.state.current)
    })

    function kill(isOnKillCascade: boolean) {
        toast.confirm(t("killed confirm", {id: props.execution.id}), () => {
            return executionsStore
                .kill({
                    id: props.execution.id,
                    isOnKillCascade: isOnKillCascade,
                })
                .then(() => {
                    toast.success(t("killed done"))
                })
        })
    }
</script>

<style scoped>
    .kill-dropdown {
        width: 100%;
    }

    .m-dropdown-menu {
        width: fit-content !important;
        --ks-dropdown-danger-bg: var(--ks-log-background-error);
        --ks-dropdown-danger-color: var(--ks-status-error);
    }
</style>
