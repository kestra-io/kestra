<template>
    <NavBarAction
        data-test="force-run"
        :disabled="!enabled"
        :icon="RunFast"
        @click="click"
    >
        {{ $t("force run") }}
    </NavBarAction>

    <KsDialog
        data-test="force-run-is-drawer-open-dialog"
        v-if="isDrawerOpen"
        v-model="isDrawerOpen"
        destroyOnClose
        :appendToBody="true"
    >
        <template #header>
            <i18n-t keypath="force run title" tag="span" scope="global">
                <template #id><code>{{ execution.id }}</code></template>
            </i18n-t>
        </template>
        <template #footer>
            <KsButton
                data-test="force-run-fast"
                :icon="RunFast"
                type="primary"
                @click="forceRun()"
                nativeType="submit"
            >
                {{ $t("force run") }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {ref, computed} from "vue"
    import {State} from "@kestra-io/design-system"
    import resource from "../../../../../models/resource"
    import action from "../../../../../models/action"
    import {useExecutionsStore, type Execution} from "../../../../../stores/executions"
    import {useAuthStore} from "override/stores/auth"

    import {useI18n} from "vue-i18n"
    import {useToast} from "../../../../../utils/toast"

    import RunFast from "vue-material-design-icons/RunFast.vue"
    import NavBarAction from "../../../../layout/NavBarAction.vue"

    const props = defineProps<{
        execution: Execution;
    }>()


    const isDrawerOpen = ref(false)

    const executionsStore = useExecutionsStore()
    const authStore = useAuthStore()

    const {t} = useI18n({useScope: "global"})
    const toast = useToast()

    const click = () => {
        toast.confirm(t("force run confirm", {id: props.execution.id}), () => {
            return forceRun()
        })
    }

    const forceRun = async () => {
        try {
            await executionsStore.forceRun({id: props.execution.id})
            isDrawerOpen.value = false
            toast.success(t("force run done"))
        } catch (err) {
            console.error(err)
        }
    }

    const enabled = computed(() => {
        const user = authStore.user

        if (
            !user?.isAllowed(
                resource.EXECUTION,
                action.FORCE_RUN,
                props.execution.namespace,
            )
        ) {
            return false
        }

        return (
            State.isRunning(props.execution.state.current) ||
            State.isQueued(props.execution.state.current)
        )
    })
</script>