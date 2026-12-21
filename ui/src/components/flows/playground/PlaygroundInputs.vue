<template>
    <div v-if="flowInputs.length" class="playground-inputs" data-test="playground-inputs">
        <KsAlert
            v-if="edited && reusing"
            type="warning"
            :closable="false"
            showIcon
            data-test="playground-inputs-edited"
        >
            {{ $t("playground.reuse.inputs_edited", {id: playgroundStore.reuseSource?.id}) }}
            <template #action>
                <KsButton size="small" @click="reset">
                    {{ $t("playground.reuse.inputs_reset") }}
                </KsButton>
            </template>
        </KsAlert>
        <KsForm ref="formRef" labelPosition="top" :model="model" @submit.prevent="false">
            <InputsForm
                :key="formKey"
                ref="inputsFormRef"
                v-model="model"
                :initialInputs="flowInputs"
                :flow="flowStore.flow"
                :submitAttempted
                @ready="prefill"
            />
        </KsForm>
    </div>
</template>

<script setup lang="ts">
    import {computed, nextTick, ref} from "vue"
    import {getPath} from "@kestra-io/design-system"
    import InputsForm from "../../inputs/InputsForm.vue"
    import {usePlaygroundStore} from "../../../stores/playground"
    import {useFlowStore} from "../../../stores/flow"
    import {ReuseMode} from "../../../stores/playgroundReuse"
    import {flattenInputs} from "../../../utils/inputs"
    import {normalizeInputValues} from "../../../utils/submitTask"

    const playgroundStore = usePlaygroundStore()
    const flowStore = useFlowStore()

    const model = ref<Record<string, unknown>>({})
    const formKey = ref(0)
    const baseline = ref<string>()
    const keepOverride = ref(true)
    const inputsFormRef = ref<InstanceType<typeof InputsForm> | null>(null)
    const formRef = ref<{validate: (callback: (valid: boolean) => void) => unknown} | null>(null)
    const submitAttempted = ref(false)

    const flowInputs = computed(() => flowStore.flow?.inputs ?? [])
    const reusing = computed(() => playgroundStore.reuseMode !== ReuseMode.NONE && Boolean(playgroundStore.reuseSource))

    const normalized = () => normalizeInputValues(flattenInputs(flowInputs.value), model.value) ?? {}

    /** The values when they differ from the run they started from, else undefined. */
    const edited = computed(() => {
        if (baseline.value === undefined) return undefined
        const current = normalized()
        return JSON.stringify(current) === baseline.value ? undefined : current
    })

    function apply(values: Record<string, unknown>) {
        for (const leaf of flattenInputs(flowInputs.value)) {
            const value = getPath(values, leaf.id)
            if (value !== undefined) inputsFormRef.value?.prefillInputValue(leaf, value)
        }
    }

    async function prefill() {
        apply(playgroundStore.inputsSource?.inputs ?? {})
        await nextTick()
        baseline.value = JSON.stringify(normalized())
        if (keepOverride.value && playgroundStore.inputsOverride) apply(playgroundStore.inputsOverride)
    }

    function reset() {
        baseline.value = undefined
        keepOverride.value = false
        formKey.value++
    }

    function validate(): Promise<boolean> {
        submitAttempted.value = true
        if (!formRef.value) return Promise.resolve(true)
        return new Promise(resolve => formRef.value!.validate(resolve))
    }

    const ready = computed(() => baseline.value !== undefined)

    defineExpose({edited, ready, values: normalized, validate})
</script>

<style scoped>
    .playground-inputs {
        display: grid;
        gap: var(--ks-spacing-2);
        min-width: 0;
    }
</style>
