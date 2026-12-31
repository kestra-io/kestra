<template>
    <NavBar :breadcrumb="routeInfo.breadcrumb" :title="routeInfo.title" :titleSiblings="routeInfo.titleSiblings" :bookmarkLabel="routeInfo.bookmarkLabel">
        <template #title>
            <template v-if="isDeleted">
                <Alert class="deleted-icon" /><span class="deleted-label">{{ $t('deleted_label') }}</span>
            </template>
            <Lock v-else-if="!isAllowedToEdit" class="lock-icon gray-700" />
            <span :class="{'body-color': isDeleted}">
                {{ routeInfo.title }}
                <Badge v-if="routeInfo.beta" :label="$t('plugins.beta')" />
                <Badge v-if="isDraft" :label="$t('draft')" :tooltip="draftTooltip" tooltipPlacement="right" :tooltipShowAfter="300" />
            </span>
        </template>
        <template #actions>
            <FlowSaveStatus />
            <Actions />
        </template>
    </NavBar>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {useI18n} from "vue-i18n"
    import Alert from "vue-material-design-icons/Alert.vue"
    import Lock from "vue-material-design-icons/Lock.vue"
    import Badge from "../global/Badge.vue"
    import Actions from "override/components/flows/Actions.vue"
    import FlowSaveStatus from "./FlowSaveStatus.vue"
    import NavBar from "../layout/TopNavBar.vue"
    import type {KsBreadcrumbItem, KsBreadcrumbLoader} from "@kestra-io/design-system"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import {useAuthStore} from "override/stores/auth"
    import {useFlowStore} from "../../stores/flow"

    defineProps<{
        routeInfo: {
            title: string;
            breadcrumb: KsBreadcrumbItem[];
            titleSiblings?: KsBreadcrumbLoader;
            bookmarkLabel?: string;
            beta?: boolean;
        };
    }>()

    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const {t} = useI18n()

    const isDeleted = computed(() => flowStore.flow?.deleted || false)
    const isDraft = computed(() => flowStore.flow?.draft || false)
    const draftTooltip = computed(() => {
        if (isDeleted.value || flowStore.hasPublishedRevision === undefined) return undefined
        const wording = flowStore.hasPublishedRevision ? "over_published" : "draft_only"
        return t(`flow_draft_tooltip.${wording}`)
    })
    const isAllowedToEdit = computed(() =>
        authStore.user?.isAllowed(resource.FLOW, action.UPDATE, flowStore.flow?.namespace),
    )
</script>

<style scoped>
.deleted-label {
    margin-inline-end: var(--ks-spacing-1);
}

.deleted-icon {
    color: var(--ks-text-warning);
    margin-right: var(--ks-spacing-2);
}

.lock-icon {
    margin-right: var(--ks-spacing-2);
}
</style>