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
            <KsButton type="primary" data-test="playground-inputs-confirm" @click="confirm">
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

    function confirm() {
        const run = playgroundStore.inputsDialog?.run
        const values = inputsRef.value?.values()
        const edited = inputsRef.value?.edited
        playgroundStore.inputsDialog = undefined
        if (run) {
            playgroundStore.runUntilTask(run.taskId, run.runDownstreamTasks, values)
        } else {
            playgroundStore.inputsOverride = edited
        }
    }
</script>
