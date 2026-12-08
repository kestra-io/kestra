<template>
    <KsDropdown
        splitButton
        :disabled="isReadOnly || (!isPublishPrimary && !canSave)"
        :buttonProps="{disabled: isPublishPrimary && hasErrors}"
        @click="isPublishPrimary ? publish() : saveAsDraft()"
    >
        <KsTooltip :content="$t('flow_publish.description')" :disabled="!isPublishPrimary">
            <span>{{ isPublishPrimary ? $t("publish") : $t("save_draft") }}</span>
        </KsTooltip>
        <template #dropdown>
            <KsDropdownMenu>
                <KsDropdownItem v-if="isPublishPrimary" :icon="FileDocumentEditOutline" disabled>
                    {{ $t("save_draft") }}
                </KsDropdownItem>
                <KsDropdownItem v-else :icon="Publish" :disabled="hasErrors" data-test="flow-publish" @click="publish">
                    <KsTooltip :content="$t('flow_publish.description')" placement="left">
                        <span>{{ $t("publish") }}</span>
                    </KsTooltip>
                </KsDropdownItem>
                <KsDropdownItem
                    v-if="(haveChange || isDraft) && !flowStore.isCreating && !flowStore.isDraftOnly && canExecute"
                    :icon="PlayBoxOutline"
                    data-test="flow-publish-and-execute"
                    :disabled="hasErrors || isReadOnly"
                    @click="saveAndExecute"
                >
                    {{ $t("publish_and_execute") }}
                </KsDropdownItem>
            </KsDropdownMenu>
        </template>
    </KsDropdown>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import FileDocumentEditOutline from "vue-material-design-icons/FileDocumentEditOutline.vue"
    import PlayBoxOutline from "vue-material-design-icons/PlayBoxOutline.vue"
    import Publish from "vue-material-design-icons/Publish.vue"
    import {useFlowStore} from "../../stores/flow"
    import {useAuthStore} from "override/stores/auth"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import {useFlowEditorActions} from "./useFlowEditorActions"

    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const {haveChange, canSave, hasErrors, isReadOnly, isDraft, publish, saveAsDraft, saveAndExecute} = useFlowEditorActions()

    const canExecute = computed(() =>
        Boolean(authStore.user?.isAllowed(resource.FLOW, action.EXECUTE, flowStore.flow?.namespace)),
    )
    const isPublishPrimary = computed(() => isDraft.value && !haveChange.value && !flowStore.isCreating)
</script>
