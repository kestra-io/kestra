<template>
    <TopNavBar :title="routeInfo.title">
        <template #actions>
            <Actions />
        </template>
    </TopNavBar>
    <section class="full-container flush-top">
        <div v-if="setupError" class="flow-create-error" data-test="flow-create-error">
            <KsAlert
                data-test="flow-create-something-went-wrong-opening-flow-alert"
                type="error"
                :closable="false"
                :title="$t('something_went_wrong.opening_flow_editor')"
            >
                {{ setupError }}
            </KsAlert>
            <KsButton size="small" data-test="flow-create-error-retry" @click="retrySetup">
                {{ $t("something_went_wrong.retry") }}
            </KsButton>
        </div>
        <MultiPanelFlowEditorView v-else-if="flowStore.flow" />
    </section>
</template>

<script setup lang="ts">
    import {computed, onBeforeUnmount, ref, watch} from "vue"
    import {useRoute} from "vue-router"
    import {useI18n} from "vue-i18n"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import TopNavBar from "../../components/layout/TopNavBar.vue"
    import Actions from "override/components/flows/Actions.vue"
    import MultiPanelFlowEditorView from "./MultiPanelFlowEditorView.vue"
    import {useBlueprintsStore} from "../../stores/blueprints"
    import {getRandomID} from "../../utils/id"
    import {useFlowStore} from "../../stores/flow"
    import {useUnsavedChangesStore} from "../../stores/unsavedChanges"
    import {defaultNamespace} from "../../composables/useNamespaces"
    import useRouteContext from "../../composables/useRouteContext"

    import type {BlueprintType} from "../../stores/blueprints"
    import {useAuthStore} from "override/stores/auth"
    import {useMiscStore} from "override/stores/misc"
    import resource from "../../models/resource"
    import action from "../../models/action"
    import {COPILOT_DRAFT_KEY, ONBOARDING_FLOW_PRESET_KEY, RECIPE_PRESET_KEY} from "../../utils/storageKeys"
    import {resolveFlowTemplate} from "../../utils/newFlowTemplate"

    const route = useRoute()
    const {t} = useI18n()

    const blueprintsStore = useBlueprintsStore()
    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const miscStore = useMiscStore()
    const unsavedChangesStore = useUnsavedChangesStore()

    const setupError = ref<string>()

    const isRecord = (value: unknown): value is Record<string, unknown> => {
        return typeof value === "object" && value !== null && !Array.isArray(value)
    }

    const withGeneratedFlowMetadata = (source: string, parsedFlow: Record<string, unknown>, id: string, namespace: string) => {
        const metadata: string[] = []
        if (!("id" in parsedFlow)) {
            metadata.push(`id: ${id}`)
        }

        if (!("namespace" in parsedFlow)) {
            metadata.push(`namespace: ${namespace}`)
        }

        return metadata.length > 0 ? `${metadata.join("\n")}\n\n${source}`.trim() : source
    }

    const setupFlow = async () => {
        const blueprintId = route.query.blueprintId as string
        const blueprintSource = route.query.blueprintSource as BlueprintType
        const blueprintSourceYaml = route.query.blueprintSourceYaml as string
        const onboardingPresetFlow = route.query.onboardingPreset === "true"
            ? sessionStorage.getItem(ONBOARDING_FLOW_PRESET_KEY) ?? ""
            : ""
        const recipePresetFlow = route.query.recipePreset === "true"
            ? sessionStorage.getItem(RECIPE_PRESET_KEY) ?? ""
            : ""
        const copilotDraftFlow = route.query.copilotDraft
            ? sessionStorage.getItem(COPILOT_DRAFT_KEY) ?? ""
            : ""
        const implicitDefaultNamespace = authStore.user?.getNamespacesForAction(
            resource.FLOW,
            action.CREATE,
        )[0]
        let flowYaml = ""
        let shouldApplyGeneratedMetadata = false
        const id = getRandomID()
        const selectedNamespace = (route.query.namespace as string)
            ?? defaultNamespace()
            ?? implicitDefaultNamespace
            ?? "company.team"

        if (route.query.copy && flowStore.flow) {
            flowYaml = flowStore.flow.source
        } else if (recipePresetFlow) {
            flowYaml = recipePresetFlow
            sessionStorage.removeItem(RECIPE_PRESET_KEY)
        } else if (onboardingPresetFlow) {
            flowYaml = onboardingPresetFlow
            sessionStorage.removeItem(ONBOARDING_FLOW_PRESET_KEY)
        } else if (copilotDraftFlow) {
            flowYaml = copilotDraftFlow
            sessionStorage.removeItem(COPILOT_DRAFT_KEY)
        } else if (blueprintSourceYaml) {
            flowYaml = blueprintSourceYaml
        } else if(blueprintId && blueprintSource === "community"){
            flowYaml = await blueprintsStore.getBlueprintSource({
                type: blueprintSource,
                kind: "flow",
                id: blueprintId,
            })
        } else if (blueprintId) {
            const flowBlueprint = await blueprintsStore.getFlowBlueprint(blueprintId)
            if (flowBlueprint.source) {
                flowYaml = flowBlueprint.source
            }
        } else {
            flowYaml = resolveFlowTemplate(id, selectedNamespace, miscStore.configs?.flowTemplate)
            shouldApplyGeneratedMetadata = true
        }

        let parsedFlow: Record<string, unknown> = {}
        try {
            const parsed = YAML_UTILS.parse(flowYaml)
            parsedFlow = isRecord(parsed) ? parsed : {}
        } catch {
            parsedFlow = {}
        }

        if (shouldApplyGeneratedMetadata) {
            flowYaml = withGeneratedFlowMetadata(flowYaml, parsedFlow, id, selectedNamespace)
        }

        flowStore.flow = {
            id,
            namespace: selectedNamespace,
            ...parsedFlow,
            source: flowYaml,
        }

        flowStore.initYamlSource()
    }

    /*
     * The editor is gated on `flowStore.flow`, so a rejected `setupFlow` used to leave the
     * page empty for good. Catching it here turns that silent blank page into an error the
     * user (and the E2E suite) can see, with a way to try again.
     */
    const initialize = async () => {
        setupError.value = undefined

        try {
            await setupFlow()
        } catch (error) {
            setupError.value = error instanceof Error ? error.message : String(error)
            console.error("Cannot open the flow creation editor.", error)
        }
    }

    const retrySetup = () => initialize()

    const routeInfo = computed(() => {
        return {
            title: t("flows"),
        }
    })

    useRouteContext(routeInfo)

    flowStore.isCreating = true
    initialize()

    // The page is reused when the Copilot opens a draft from `flows/create` itself, so setup does not run again
    // and the router guard, which only compares paths, does not ask before the edits are replaced.
    watch(() => route.query.copilotDraft, async (draft) => {
        if (!draft) return

        if (unsavedChangesStore.unsavedChange) {
            if (!await unsavedChangesStore.showDialog()) {
                sessionStorage.removeItem(COPILOT_DRAFT_KEY)
                return
            }
            unsavedChangesStore.unsavedChange = false
        }

        initialize()
    })

    onBeforeUnmount(() => {
        flowStore.flowValidation = undefined
        flowStore.flow = undefined
    })
</script>

<style scoped>
    .flow-create-error {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        gap: var(--ks-spacing-3);
        padding: var(--ks-spacing-5);
    }
</style>
