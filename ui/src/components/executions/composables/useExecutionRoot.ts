import {ref, computed, onMounted, onUnmounted, watch} from "vue"
import {useRoute} from "vue-router"
import {useI18n} from "vue-i18n"

import {useFlowStore} from "../../../stores/flow"
import {useExecutionsStore} from "../../../stores/executions"
import {useFlowSiblings, useNamespaceBreadcrumb} from "../../../composables/useNamespaceBreadcrumb"
import {useLoopLineage} from "../../../composables/useLoopLineage"
import {executionLineage} from "../../../utils/loopLineage"
import {EXECUTION_PARENT_ROUTE, EXECUTION_TAB_ROUTES} from "../executionTabs"
import {useExecutionArtifacts} from "./useExecutionArtifacts"
import {isExecutionTabEnabled} from "override/components/executions/executionTabsExtension"

export function useExecutionRoot() {
    const {t} = useI18n()
    const route = useRoute()

    const flowStore = useFlowStore()
    const executionsStore = useExecutionsStore()

    const executionArtifacts = useExecutionArtifacts()
    const dependenciesCount = ref<number>()
    const previousExecutionId = ref<string>()

    const namespaceBreadcrumb = useNamespaceBreadcrumb(() => route.params.namespace?.toString(), {
        tab: "executions",
        root: {label: t("executions"), link: {name: "executions/list"}, scope: t("namespaces")},
    })

    const flowSiblings = useFlowSiblings(() => route.params.namespace?.toString(), () => route.params.flowId?.toString())

    const loopLevels = useLoopLineage(() => executionsStore.execution?.id === route.params.id ? executionsStore.execution : undefined)

    const routeInfo = computed(() => {
        const ns = route.params.namespace as string
        const flowId = route.params.flowId as string

        if (!ns || !flowId) {
            return {title: ""}
        }

        const lineage = loopLevels.value && executionLineage(loopLevels.value, {namespace: ns, flowId, t})

        return {
            title: lineage?.title ?? route.params.id as string,
            bookmarkLabel: `${ns}.${flowId}: ${route.params.id}`,
            breadcrumb: [
                ...namespaceBreadcrumb.value,
                {
                    label: flowId,
                    siblings: flowSiblings.value,
                    link: {
                        name: "flows/update",
                        params: {
                            namespace: ns,
                            id: flowId,
                        },
                    },
                },
                ...(lineage?.crumbs ?? []),
            ],
        }
    })

    const routeName = computed(() => route.params && route.params.id ? EXECUTION_PARENT_ROUTE : "")

    const ready = computed(() => {
        return executionsStore.execution !== undefined
    })

    const loadedExecutionKey = computed(() => route.params.id?.toString())

    // By the time either cleanup below runs, router navigation has already updated `route` to the
    // destination: if the store holds the flow being navigated to (e.g. breadcrumb -> flow edit,
    // #10722), clearing it here would erase data the destination page already loaded and rendered.
    const flowMatchesTarget = () => flowStore.flow?.namespace === route.params.namespace && flowStore.flow?.id === route.params.id

    const follow = () => {
        previousExecutionId.value = route.params.id as string
        executionsStore.followExecution({id: previousExecutionId.value}, t)
    }

    // The bar is derived from the canonical tab/route definitions (executionTabs.ts):
    // the component, props and section flags live on each child route and are resolved
    // by `<router-view>`; here we only build the bar metadata from their `meta`.
    const getBaseTabs = () => {
        const namespace = executionsStore.execution?.namespace
        return EXECUTION_TAB_ROUTES
            .filter((tabRoute) =>
                isExecutionTabEnabled(tabRoute.meta?.tab as string, {namespace})
                && (tabRoute.meta?.tab !== "artifacts" || executionArtifacts.artifacts.value.length > 0 || route.meta?.tab === "artifacts"))
            .map((tabRoute) => {
                const meta = tabRoute.meta ?? {}
                const name = meta.tab as string
                return {
                    name,
                    title: t(meta.title as string),
                    locked: meta.locked as boolean | undefined,
                    fullContainer: meta.fullContainer as boolean | undefined,
                    ...(name === "artifacts" ? {count: executionArtifacts.artifacts.value.length} : {}),
                    // Dependencies surfaces a live count and is disabled when there are none.
                    ...(name === "dependencies"
                        ? {
                            count: (dependenciesCount.value ?? 0) > 0 ? dependenciesCount.value : undefined,
                            disabled: !dependenciesCount.value,
                        }
                        : {}),
                }
            })
    }

    const tabs = computed(() => getBaseTabs())

    const setupLifecycle = () => {
        onMounted(async () => {
            // The default-tab redirect now lives on the parent route record (routes.ts).
            follow()
            window.addEventListener("popstate", follow)

            dependenciesCount.value = (await flowStore.loadDependencies({namespace: route.params.namespace as string, id: route.params.flowId as string, subtype: "FLOW"}, true)).count
            previousExecutionId.value = route.params.id as string
        })

        watch(route, () => {
            if (route.params.id && previousExecutionId.value !== route.params.id) {
                executionsStore.resetLogs()
                if (!flowMatchesTarget()) {
                    flowStore.flow = undefined
                    flowStore.flowGraph = undefined
                    flowStore.invalidGraph = false
                }
                follow()
            }
        })

        onUnmounted(() => {
            executionsStore.closeSSE()
            window.removeEventListener("popstate", follow)
            executionsStore.execution = undefined
            executionsStore.resetLogs()
            if (!flowMatchesTarget()) {
                flowStore.flow = undefined
                flowStore.flowGraph = undefined
                flowStore.invalidGraph = false
            }
        })
    }

    return {
        executionArtifacts,
        tabs,
        ready,
        loadedExecutionKey,
        routeInfo,
        routeName,
        dependenciesCount,
        previousExecutionId,
        follow,
        getBaseTabs,
        setupLifecycle,
    }
}
