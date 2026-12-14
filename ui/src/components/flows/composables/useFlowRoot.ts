import {computed, onUnmounted, ref, watch} from "vue"
import {useRoute, useRouter} from "vue-router"
import {useI18n} from "vue-i18n"
import {watchDebounced} from "@vueuse/core"

import {useFlowStore} from "../../../stores/flow"
import {useAuthStore} from "override/stores/auth"
import {useMiscStore} from "override/stores/misc"
import {useActiveTab} from "../../../composables/useActiveTab"
import {useFlowSiblings, useNamespaceBreadcrumb} from "../../../composables/useNamespaceBreadcrumb"
import {FLOW_PARENT_ROUTE, FLOW_TAB_ROUTES, isFlowTabAllowed} from "../flowTabs"
import {isFlowTabEnabled} from "override/components/flows/flowTabsExtension"
import {defaultTimeRange} from "../../executions/timeRangeWiden"

export function useFlowRoot() {
    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()

    const flowStore = useFlowStore()
    const authStore = useAuthStore()
    const miscStore = useMiscStore()
    const previousFlow = ref<string | undefined>(undefined)
    const deleted = ref(false)

    const user = computed(() => authStore.user)
    const activeTabName = useActiveTab()

    // The store owns this count; deriving it again here subtracted the flow's own node twice.
    const dependenciesCount = computed(() => flowStore.dependenciesCount)

    function flowKey(): string {
        return route.params.namespace + "/" + route.params.id
    }

    function isFlowLoaded(): boolean {
        return flowStore.flow?.namespace === route.params.namespace && flowStore.flow?.id === route.params.id
    }

    async function load() {
        if (previousFlow.value === flowKey() && isFlowLoaded()) return

        // The route guard loads the flow into the store before this page mounts (FLOW_ENTITY_META),
        // so fetching it again here would double every flow page open.
        if (!isFlowLoaded()) {
            await flowStore.loadFlow({
                namespace: String(route.params.namespace),
                id: String(route.params.id),
                revision: route.query.revision ? String(route.query.revision) : undefined,
                allowDeleted: true,
            })
        }

        if (flowStore.flow) {
            deleted.value = Boolean(flowStore.flow.deleted)
            previousFlow.value = flowKey()
            flowStore.loadGraph({flow: flowStore.flow})
        }
    }

    // Bar metadata only: the rendered component, its props and section flags now live
    // on the matching child route (see flowTabs.ts) and are resolved by `<router-view>`.
    const tabs = computed(() => {
        const namespace = flowStore.flow?.namespace
        return FLOW_TAB_ROUTES
            .filter((tabRoute) => {
                const tabName = tabRoute.meta?.tab as string
                return isFlowTabAllowed(tabName, {user: user.value, namespace}) && isFlowTabEnabled(tabName, {namespace})
            })
            .map((tabRoute) => {
                const meta = tabRoute.meta ?? {}
                const name = meta.tab as string
                return {
                    name,
                    title: t(meta.title as string),
                    locked: meta.locked as boolean | undefined,
                    fullContainer: meta.fullContainer as boolean | undefined,
                    // Dependencies surfaces a live count and is disabled when there are none.
                    ...(name === "dependencies"
                        ? {
                            count: (dependenciesCount.value ?? 0) > 0 ? dependenciesCount.value : undefined,
                            disabled: !dependenciesCount.value,
                        }
                        : {}),
                }
            })
    })

    const routeName = computed(() => route.params && route.params.id ? FLOW_PARENT_ROUTE : "")

    const namespaceBreadcrumb = useNamespaceBreadcrumb(() => route.params.namespace?.toString(), {
        tab: "flows",
        root: {label: t("flows"), link: {name: "flows/list"}, scope: t("namespaces")},
    })

    const flowSiblings = useFlowSiblings(() => route.params.namespace?.toString(), () => route.params.id?.toString())

    const routeInfo = computed(() => ({
        title: route.params.id.toString(),
        breadcrumb: namespaceBreadcrumb.value,
        titleSiblings: flowSiblings.value,
        bookmarkLabel: `${route.params.namespace}: ${route.params.id}`,
        beta: route.meta?.beta as boolean | undefined,
    }))

    const ready = computed(() => user.value && flowStore.flow)

    const loadedFlowKey = ref(flowKey())
    watch(() => isFlowLoaded() ? flowKey() : undefined, (key) => {
        if (key) {
            loadedFlowKey.value = key
        }
    })

    // Reload flow data when navigating to a different flow (namespace/id), regardless of
    // which tab that navigation lands on.
    watch(() => [route.params.namespace, route.params.id], () => load())

    watch(() => `${activeTabName.value}|${flowKey()}`, () => {
        if (activeTabName.value === "overview") {
            const dateTimeKeys = ["startDate", "endDate", "timeRange"]
            if (!Object.keys(route.query).some((key) => dateTimeKeys.some((dateTimeKey) => key.includes(dateTimeKey)))) {
                const DEFAULT_DURATION = defaultTimeRange(miscStore.configs?.chartDefaultDuration)
                const newQuery = {...route.query, "filters[timeRange][EQUALS]": DEFAULT_DURATION}
                router.replace({name: route.name as string, params: route.params, query: newQuery})
            }
        }
    }, {immediate: true})

    // The default tab is picked before the user is loaded, so a reader without the dashboard permissions is sent on to the editor.
    watch(() => Boolean(ready.value) && activeTabName.value === "overview" && !tabs.value.some((tab) => tab.name === "overview"), (isDenied) => {
        if (isDenied) {
            router.replace({name: `${FLOW_PARENT_ROUTE}/edit`, params: route.params, query: {}})
        }
    }, {immediate: true})

    // A flow with no published revision has nothing to read on the overview: a link that names no tab opens its editor.
    const defaultLanding = ref<string>()
    watch(() => route.redirectedFrom, (from) => {
        if (from?.name === FLOW_PARENT_ROUTE) defaultLanding.value = flowKey()
    }, {immediate: true})
    watch(activeTabName, (tab) => {
        if (tab !== "overview") defaultLanding.value = undefined
    })
    watch(() => activeTabName.value === "overview" && defaultLanding.value === flowKey() && isFlowLoaded() && flowStore.publishedRevisionFlowKey === flowKey() && flowStore.isDraftOnly, (isDraftLanding) => {
        if (isDraftLanding) {
            router.replace({name: `${FLOW_PARENT_ROUTE}/edit`, params: route.params, query: {}})
        }
    }, {immediate: true})

    // Debounced so a save's burst collapses into one refetch, once the backend has indexed (#10484).
    watchDebounced(
        () => [flowStore.flow?.namespace, flowStore.flow?.id, flowStore.flow?.revision] as const,
        ([namespace, id]) => {
            if (!namespace || !id) return
            flowStore.loadDependencies({subtype: "FLOW", namespace, id}, true)
        },
        // Immediate because the route guard loads the flow before this page mounts, so the source may never change.
        {debounce: 1000, immediate: true},
    )

    watch(
        () => [flowStore.flow?.namespace, flowStore.flow?.id, flowStore.flow?.revision, flowStore.flow?.draft] as const,
        () => {
            if (flowStore.flow) {
                flowStore.loadHasPublishedRevision(flowStore.flow).catch(() => undefined)
            }
        },
        {immediate: true},
    )

    function setupLifecycle() {
        // since this component is only used in edition
        // we need to set the flag as editing in the store.
        // Specifically, it would be a problem when saving a new flow
        // and moving to edit mode.
        // NOTE: Flow creation component is ./FlowCreate.vue
        flowStore.isCreating = false
        load()

        onUnmounted(() => {
            flowStore.flow = undefined
            flowStore.flowGraph = undefined
            flowStore.invalidGraph = false
        })
    }

    return {
        tabs,
        routeName,
        routeInfo,
        ready,
        loadedFlowKey,
        dependenciesCount,
        setupLifecycle,
    }
}
