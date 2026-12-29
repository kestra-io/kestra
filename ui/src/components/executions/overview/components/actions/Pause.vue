<template>
    <NavBarAction
        v-bind="$attrs"
        :disabled="!enabled"
        :icon="Pause"
        @click="click"
    >
        {{ $t('pause') }}
    </NavBarAction>

    <KsDialog data-test="pause-is-drawer-open-dialog" v-if="isDrawerOpen" v-model="isDrawerOpen" destroyOnClose :appendToBody="true">
        <template #header>
            <span>
                <i18n-t keypath="pause title" tag="span" scope="global">
                    <template #id><code>{{ execution.id }}</code></template>
                </i18n-t>
                <br>
                {{ $t("pause note") }}
            </span>
        </template>
        <template #footer>
            <KsButton data-test="pause" :icon="Pause" type="primary" @click="pause()" nativeType="submit">
                {{ $t('pause') }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import Pause from "vue-material-design-icons/Pause.vue"
    import NavBarAction from "../../../../layout/NavBarAction.vue"
    import {useExecutionsStore} from "../../../../../stores/executions"
    import resource from "../../../../../models/resource"
    import action from "../../../../../models/action"
    import {State} from "@kestra-io/design-system"
    import {useAuthStore} from "override/stores/auth"
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import {useToast} from "../../../../../utils/toast"

    defineOptions({inheritAttrs: false})

    const props = defineProps({
        execution: {
            type: Object,
            required: true,
        },
    })

    const {t} = useI18n()
    const executionsStore = useExecutionsStore()
    const authStore = useAuthStore()
    const toast = useToast()

    const isDrawerOpen = ref(false)

    const enabled = computed(() => {
        if (!authStore.user?.isAllowed(resource.EXECUTION, action.UPDATE, props.execution.namespace)) {
            return false
        }
        return State.isRunning(props.execution.state.current) && !State.isPaused(props.execution.state.current) && props.execution.state.current !== "BREAKPOINT"
    })

    const click = () => {
        isDrawerOpen.value = true
    }

    const pause = () => {
        toast.confirm(t("pause confirm", {id: props.execution.id}), () => {
            return executionsStore
                .pause({
                    id: props.execution.id,
                })
                .then(() => {
                    isDrawerOpen.value = false
                    toast.success(t("pause done"))
                })
        })
    }
</script>
