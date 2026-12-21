<template>
    <KsDialog
        v-model="visible"
        :title="$t('inputs')"
        :dirty="Boolean(inputsRef?.edited)"
        destroyOnClose
        appendToBody
        scrollable
        data-test="playground-inputs-dialog"
    >
        <PlaygroundInputs ref="inputsRef" />
        <template #footer>
            <KsButton data-test="playground-inputs-cancel" @click="visible = false">
                {{ $t("cancel") }}
            </KsButton>
            <KsButton type="primary" :loading="submitting" :disabled="!inputsRef?.ready" data-test="playground-inputs-confirm" @click="confirm">
                {{ playgroundStore.inputsDialog?.run ? $t("execute") : $t("save") }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import PlaygroundInputs from "./PlaygroundInputs.vue"
    import {usePlaygroundStore} from "../../../stores/playground"

    const playgroundStore = usePlaygroundStore()
    const inputsRef = ref<InstanceType<typeof PlaygroundInputs> | null>(null)

    const visible = computed({
        get: () => Boolean(playgroundStore.inputsDialog),
        set: (value: boolean) => {
            if (!value) playgroundStore.inputsDialog = undefined
        },
    })

    const submitting = ref(false)

    async function confirm() {
        const inputs = inputsRef.value
        if (submitting.value || !inputs || !(await inputs.validate())) return
        const run = playgroundStore.inputsDialog?.run
        if (!run) {
            playgroundStore.inputsOverride = inputs.edited
            playgroundStore.inputsDialog = undefined
            return
        }
        submitting.value = true
        try {
            await playgroundStore.runUntilTask(run.taskId, run.runDownstreamTasks, inputs.values())
            playgroundStore.inputsDialog = undefined
        } catch {
        } finally {
            submitting.value = false
        }
    }
</script>
