<template>
    <NavBarAction
        data-test="execution-api"
        v-if="isAllowedEdit"
        :icon="Api"
        :href="href"
        :download="filename"
    >
        {{ $t("api") }}
    </NavBarAction>
</template>

<script setup lang="ts">
    import {computed} from "vue"

    import {apiUrl} from "override/utils/route"

    import {Execution} from "../../../../../stores/executions"
    import {useAuthStore} from "override/stores/auth"

    import resource from "../../../../../models/resource"
    import action from "../../../../../models/action"

    import Api from "vue-material-design-icons/Api.vue"
    import NavBarAction from "../../../../layout/NavBarAction.vue"

    const props = defineProps<{ execution: Execution }>()

    const isAllowedEdit = computed(() => {
        return (
            props.execution &&
            useAuthStore().user?.isAllowed(
                resource.FLOW,
                action.UPDATE,
                props.execution.namespace,
            )
        )
    })

    const href = computed(() => `${apiUrl()}/executions/${props.execution.id}`)
    const filename = computed(() => `execution-${props.execution.id}.json`)
</script>
