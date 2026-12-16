<template>
    <KsDialog
        data-test="unsaved-changes-dialog-is-dialog-visible-dialog"
        v-model="unsavedChangesStore.isDialogVisible"
        :title="$t('unsaved changes')"
        alignCenter
        :closeOnClickModal="false"
        :closeOnPressEscape="false"
        :showClose="false"
    >
        <p>{{ $t('unsaved changes warning') }}</p>
        <template #footer>
            <KsButton data-test="unsaved-changes-dialog-cancel" @click="unsavedChangesStore.handleCancel">
                {{ $t('cancel') }}
            </KsButton>
            <KsButton data-test="unsaved-changes-dialog-leave" type="primary" @click="unsavedChangesStore.handleLeave">
                {{ $t('leave page') }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script lang="ts" setup>
    import {useUnsavedChangesStore} from "../stores/unsavedChanges"

    const unsavedChangesStore = useUnsavedChangesStore()
</script>
