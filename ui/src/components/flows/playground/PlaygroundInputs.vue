<template>
    <KsCollapse v-if="flowInputs.length" v-model="openItems" class="playground-inputs" data-test="playground-inputs">
        <KsCollapseItem name="inputs">
            <template #title>
                <span class="inputs-title">
                    <KsText size="small" tag="strong">{{ $t("playground.reuse.inputs") }}</KsText>
                    <KsText size="small" type="secondary" truncated data-test="playground-inputs-preview">{{ preview }}</KsText>
                </span>
            </template>
            <KsAlert
                v-if="playgroundStore.inputsOverride && reusing"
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
            <KsForm v-if="openItems.includes('inputs')" labelPosition="top" :model="model" @submit.prevent="false">
                <InputsForm
                    :key="formKey"
                    ref="inputsFormRef"
                    v-model="model"
                    :initialInputs="flowInputs"
                    :flow="flowStore.flow"
                    @ready="prefill"
                />
            </KsForm>
        </KsCollapseItem>
    </KsCollapse>
</template>

<script setup lang="ts">
    import {computed, nextTick, ref, watch} from "vue"
    import {getPath} from "@kestra-io/design-system"
    import InputsForm from "../../inputs/InputsForm.vue"
    import {usePlaygroundStore} from "../../../stores/playground"
    import {useFlowStore} from "../../../stores/flow"
    import {ReuseMode} from "../../../stores/playgroundReuse"
    import {flattenInputs} from "../../../utils/inputs"
    import {normalizeInputValues} from "../../../utils/submitTask"

    const playgroundStore = usePlaygroundStore()
    const flowStore = useFlowStore()

    const openItems = ref<string[]>([])
    const model = ref<Record<string, unknown>>({})
    const formKey = ref(0)
    const baseline = ref<string>()
    const inputsFormRef = ref<InstanceType<typeof InputsForm> | null>(null)

    const flowInputs = computed(() => flowStore.flow?.inputs ?? [])
    const reusing = computed(() => playgroundStore.reuseMode !== ReuseMode.NONE && Boolean(playgroundStore.reuseSource))
    /** The run the form starts from: the reuse source, or the last playground run as a fresh run would. */
    const prefillSource = computed(() => playgroundStore.reuseSource ?? playgroundStore.latestExecution)

    const normalized = () => normalizeInputValues(flattenInputs(flowInputs.value), model.value) ?? {}

    const preview = computed(() => {
        const values = playgroundStore.inputsOverride ?? prefillSource.value?.inputs ?? {}
        return flattenInputs(flowInputs.value)
            .map(input => {
                const value = getPath(values, input.id) ?? input.defaults
                return value === undefined ? undefined : `${input.id}=${typeof value === "object" ? JSON.stringify(value) : String(value)}`
            })
            .filter(Boolean)
            .join(", ")
    })

    async function prefill() {
        const values = prefillSource.value?.inputs ?? {}
        for (const leaf of flattenInputs(flowInputs.value)) {
            const value = getPath(values, leaf.id)
            if (value !== undefined) inputsFormRef.value?.prefillInputValue(leaf, value)
        }
        await nextTick()
        baseline.value = JSON.stringify(normalized())
        playgroundStore.inputsOverride = undefined
    }

    function reset() {
        baseline.value = undefined
        playgroundStore.inputsOverride = undefined
        formKey.value++
    }

    watch(model, () => {
        if (baseline.value === undefined) return
        const current = normalized()
        playgroundStore.inputsOverride = JSON.stringify(current) === baseline.value ? undefined : current
    }, {deep: true})

    watch(() => prefillSource.value?.id, reset)
</script>

<style scoped>
    .playground-inputs {
        min-width: 0;
    }

    .inputs-title {
        display: flex;
        align-items: baseline;
        gap: var(--ks-spacing-2);
        min-width: 0;
    }
</style>
