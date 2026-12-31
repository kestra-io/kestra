<template>
    <div class="flow-editor-shell">
        <MultiPanelGenericEditorView
            ref="editorView"
            :key="`${route.params.namespace}/${route.params.id}`"
            :editorElements="editorElements"
            :defaultActiveTabs="tabs"
            :saveKey
            :preSerializePanels="preSerializePanels"
            @set-tab-value="setTabValue"
        >
            <template #actions>
                <FlowEditorStats />
            </template>
            <template #footer>
                <KeyShortcuts />
            </template>
        </MultiPanelGenericEditorView>

    </div>
</template>

<script setup lang="ts">
    import {computed, markRaw, onMounted, onUnmounted, provide, ref, watch} from "vue"
    import {useRoute, useRouter} from "vue-router"
    import * as Utils from "../../utils/utils"
    import {usePlaygroundStore} from "../../stores/playground"

    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import FlowEditorStats from "override/components/flows/FlowEditorStats.vue"
    import KeyShortcuts from "../inputs/KeyShortcuts.vue"
    import NoCode from "../no-code/NoCode.vue"
    import BlockEditor from "../no-code/blocks/BlockEditor.vue"
    import {useTriggerDraftStore} from "../../stores/triggerDraft"
    import {EDITOR_ELEMENTS} from "override/components/flows/panelDefinition"
    import {getDefaultActiveTabs} from "./defaultActiveTabs"
    import {useFilesPanels, useInitialFilesTabs} from "./useFilesPanels"
    import {useTopologyPanels, resolveEditTaskTarget} from "./useTopologyPanels"
    import {useInitialSubflowTabs, useSubflowPanels} from "./useSubflowPanels"
    import {useKeyShortcuts} from "../../utils/useKeyShortcuts"
    import {usePublishShortcut} from "./usePublishShortcut"
    import {storageKeys} from "../../utils/constants"

    import {useNoCodePanelsFull} from "./useNoCodePanels"
    import {useFlowStore} from "../../stores/flow"
    import {usePluginsStore} from "../../stores/plugins"
    import {useTabTracking} from "../../composables/useTabTracking"
    import {Panel, Tab} from "../../utils/multiPanelTypes"
    import MultiPanelGenericEditorView from "../MultiPanelGenericEditorView.vue"
    import {OPEN_EDITOR_TAB_INJECTION_KEY} from "../no-code/injectionKeys"

    function isTabFlowRelated(element: Tab){
        return ["code", "nocode", "topology"].includes(element.uid)
            || element.uid.startsWith("nocode-")
    }

    const RawNoCode = markRaw(localStorage.getItem(storageKeys.NOCODE_ENGINE) === "legacy" ? NoCode : BlockEditor)

    const flowStore = useFlowStore()
    const {showKeyShortcuts} = useKeyShortcuts()
    const {trackTabOpen} = useTabTracking()
    usePublishShortcut()

    const alwaysSaveKey = computed(() => `el-fl-${flowStore.flow?.namespace}-${flowStore.flow?.id}`)
    const saveKey = computed(() => flowStore.isCreating ? undefined : alwaysSaveKey.value)

    watch(() => flowStore.isCreating, (isCreating) => {
        if (!isCreating) {
            editorView.value?.saveState(alwaysSaveKey.value)
        }
    })

    const route = useRoute()
    const router = useRouter()
    const editorView = ref<InstanceType<typeof MultiPanelGenericEditorView> | null>(null)

    provide(OPEN_EDITOR_TAB_INJECTION_KEY, openTab)

    onMounted(async () => {
        if(route.query.ai === "open"){
            if(!editorView.value?.openTabs.includes("code")) editorView.value?.setTabValue("code")
            else editorView.value?.focusTab("code")
        }

        if(route.query.createTrigger === "true"){
            if(!editorView.value?.openTabs.includes("nocode")) {
                editorView.value?.setTabValue("nocode")
            } else {
                editorView.value?.focusTab("nocode")
            }

            const draft = triggerDraftStore.consumeDraft(
                flowStore.flow?.namespace ?? "",
                flowStore.flow?.id ?? "",
            )

            const {createTrigger: _, ...query} = route.query
            await router.replace({...route, query})

            if (draft?.triggerYaml) {
                flowStore.flowYaml = spliceTriggerIntoFlow(
                    flowStore.flowYaml ?? "",
                    draft.triggerYaml,
                )
            } else {
                const panelIndex = Math.max(
                    0,
                    panels.value.findIndex(p => p.tabs.some(t => t.uid.startsWith("nocode"))),
                )
                const blockSchemaPath = [
                    pluginsStore.flowSchema?.$ref,
                    "properties",
                    "triggers",
                    "items",
                ].join("/")
                noCodeHandlers.onCreateTask({panelIndex, tabIndex: 0}, "triggers", blockSchemaPath)
            }
        }

        if(typeof route.query.editTask === "string"){
            const taskId = route.query.editTask

            if(!editorView.value?.openTabs.includes("nocode")) {
                editorView.value?.setTabValue("nocode")
            } else {
                editorView.value?.focusTab("nocode")
            }

            const {editTask: _, ...query} = route.query
            await router.replace({...route, query})

            const target = resolveEditTaskTarget(flowStore.flowYaml ?? "", pluginsStore, "tasks", taskId)
            if (target) {
                const panelIndex = Math.max(
                    0,
                    panels.value.findIndex(p => p.tabs.some(t => t.uid.startsWith("nocode"))),
                )
                noCodeHandlers.onEditTask({panelIndex, tabIndex: 0}, target.parentPath, target.blockSchemaPath, target.refPath)
            }
        }
    })

    const triggerDraftStore = useTriggerDraftStore()

    function spliceTriggerIntoFlow(source: string, triggerBlock: string): string {
        const hasTriggersKey = /^triggers\s*:/m.test(source)

        if (hasTriggersKey) {
            return YAML_UTILS.insertBlockWithPath({
                source,
                newBlock: triggerBlock,
                parentPath: "triggers",
                position: "after",
            })
        }

        const normalizedSource = source.endsWith("\n") ? source : source + "\n"
        const indentedBlock = triggerBlock
            .split("\n")
            .map((line, idx) => (line.length === 0 ? "" : (idx === 0 ? `  - ${line}` : `    ${line}`)))
            .join("\n")
            .replace(/\s+$/, "")

        return `${normalizedSource}\ntriggers:\n${indentedBlock}\n`
    }

    const pluginsStore = usePluginsStore()
    const playgroundStore = usePlaygroundStore()

    function openTab(uid: string) {
        if (editorView.value?.openTabs.includes(uid)) {
            editorView.value?.focusTab(uid)
        } else {
            editorView.value?.setTabValue(uid)
        }
    }

    const editorElements = computed(() => playgroundStore.available
        ? EDITOR_ELEMENTS
        : EDITOR_ELEMENTS.filter(element => element.uid !== "playground"))

    watch(() => playgroundStore.openTabRequest, () => openTab("playground"))

    onMounted(() => playgroundStore.runPendingRun())

    onUnmounted(() => {
        playgroundStore.reset()
    })

    function setTabValue(tabValue: string) {
        if(tabValue === "keyshortcuts"){
            showKeyShortcuts()
            return false
        }
    }

    useInitialFilesTabs(EDITOR_ELEMENTS)
    useInitialSubflowTabs(EDITOR_ELEMENTS)

    function cleanupNoCodeTabKey(key: string): string {
        return /^nocode-\d{4}/.test(key) ? key.slice(0, 6) + key.slice(11) : key
    }

    function preSerializePanels(v:Panel[]){
        return v.map(p => ({
            tabs: p.tabs.map(t => t.uid),
            activeTab: cleanupNoCodeTabKey(p.activeTab?.uid),
            size: p.size,
        }))
    }

    const {panels, actions, noCodeHandlers} = useNoCodePanelsFull({
        RawNoCode,
        editorView,
        editorElements: EDITOR_ELEMENTS,
        source: computed(() => flowStore.flowYaml),
    })

    const tabs = getDefaultActiveTabs()

    flowStore.creationId = flowStore.creationId ?? Utils.uid()

    useFilesPanels(panels, computed(() => flowStore.flowParsed?.namespace))

    useTopologyPanels(panels, actions.openAddTaskTab, actions.openEditTaskTab)

    useSubflowPanels(panels, uid => editorView.value?.focusTab(uid))

    watch(() => flowStore.haveChange, (dirty) => {
        for(const panel of panels.value){
            if(panel.activeTab && isTabFlowRelated(panel.activeTab)){
                panel.activeTab.dirty = dirty
            }
            for(const tab of panel.tabs){
                if(isTabFlowRelated(tab)){
                    tab.dirty = dirty
                }
            }
        }
    })

    let hasTrackedInitialTabs = false
    watch(panels, (newPanels) => {
        if (!hasTrackedInitialTabs && newPanels && newPanels.length > 0) {
            hasTrackedInitialTabs = true
            const allTabs = newPanels.flatMap(panel => panel.tabs)
            allTabs.forEach(tab => trackTabOpen(tab))
        }
    }, {immediate: true})
</script>

<style scoped>
    .flow-editor-shell {
        position: relative;
        height: 100%;
    }
</style>
