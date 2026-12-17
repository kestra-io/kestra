<template>
    <div class="next-run" data-test="playground-next-run">
        <div class="next-run-line">
            <KsText size="small" tag="strong" class="next-run-fixed">{{ $t("playground.next_run.title") }}</KsText>
            <span class="next-run-summary" data-test="playground-next-run-summary">
                <KsText v-for="part in summary" :key="part" size="small" type="secondary" class="next-run-part">{{ part }}</KsText>
            </span>
            <KsButton
                v-if="!expanded"
                link
                type="primary"
                size="small"
                class="next-run-fixed"
                data-test="playground-next-run-toggle"
                @click="open"
            >
                {{ $t("playground.next_run.change") }}
            </KsButton>
            <KsButton
                size="small"
                :icon="Play"
                class="run-whole-flow"
                :disabled="!playgroundStore.available || !playgroundStore.readyToStart"
                data-test="playground-run-all"
                @click="playgroundStore.runUntilTask()"
            >
                {{ $t("playground.run_whole_flow") }}
            </KsButton>
        </div>
        <!-- Kept mounted once opened: remounting the inputs form would drop what the user edited. -->
        <div v-if="opened" v-show="expanded" class="next-run-settings">
            <div class="next-run-fields">
                <PlaygroundReuseSource />
                <PlaygroundInputs />
            </div>
            <!-- A form item gives the button the fields' trailing margin, so it lines up with the last control. -->
            <KsFormItem>
                <KsButton type="primary" data-test="playground-next-run-set" @click="expanded = false">
                    {{ $t("playground.next_run.set") }}
                </KsButton>
            </KsFormItem>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import {getPath} from "@kestra-io/design-system"
    import Play from "vue-material-design-icons/Play.vue"
    import PlaygroundReuseSource from "./PlaygroundReuseSource.vue"
    import PlaygroundInputs from "./PlaygroundInputs.vue"
    import {usePlaygroundStore} from "../../../stores/playground"
    import {useFlowStore} from "../../../stores/flow"
    import {ReuseMode} from "../../../stores/playgroundReuse"
    import {flattenInputs} from "../../../utils/inputs"

    const {t} = useI18n()
    const playgroundStore = usePlaygroundStore()
    const flowStore = useFlowStore()

    const expanded = ref(false)
    const opened = ref(false)

    function open() {
        expanded.value = true
        opened.value = true
    }

    const inputParts = computed(() => {
        const values = playgroundStore.inputsOverride ?? (playgroundStore.reuseSource ?? playgroundStore.latestExecution)?.inputs ?? {}
        return flattenInputs(flowStore.flow?.inputs ?? []).flatMap(input => {
            const value = getPath(values, input.id) ?? input.defaults
            return value === undefined ? [] : [`${input.id} = ${typeof value === "object" ? JSON.stringify(value) : String(value)}`]
        })
    })

    const reusePart = computed(() => {
        const source = playgroundStore.reuseSource
        if (playgroundStore.reuseMode === ReuseMode.NONE || !source) return t("playground.next_run.no_reuse")
        if (playgroundStore.inputsOverride) return t("playground.next_run.inputs_edited")
        return playgroundStore.reuseMode === ReuseMode.LAST_RUN
            ? t("playground.next_run.reuses_last_run")
            : t("playground.next_run.reuses_execution", {id: source.id.slice(0, 8), state: source.state.current})
    })

    const summary = computed(() => [
        ...(flowStore.flow?.revision ? [t("playground.next_run.revision", {revision: flowStore.flow.revision})] : []),
        ...inputParts.value,
        reusePart.value,
    ])
</script>

<style scoped>
    .next-run {
        border-bottom: 1px solid var(--ks-border-default);
        background-color: var(--ks-bg-base);
    }

    .next-run-line {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
    }

    .next-run-summary {
        display: flex;
        min-width: 0;
        overflow: hidden;
        white-space: nowrap;
    }

    .next-run-part + .next-run-part::before {
        content: "·";
        margin-inline: var(--ks-spacing-2);
    }

    .next-run-fixed {
        flex-shrink: 0;
        white-space: nowrap;
    }

    .run-whole-flow {
        margin-left: auto;
        flex-shrink: 0;
    }

    .next-run-settings {
        display: grid;
        grid-template-columns: minmax(0, 1fr) auto;
        align-items: end;
        gap: var(--ks-spacing-3);
        padding: 0 var(--ks-spacing-3) var(--ks-spacing-3);
    }

    .next-run-fields {
        display: grid;
        grid-template-columns: repeat(auto-fit, minmax(16rem, 1fr));
        align-items: start;
        gap: var(--ks-spacing-3);
    }
</style>
