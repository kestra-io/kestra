import type {RouteMeta, RouteRecordRaw} from "vue-router"
import {mergeTabRoutes, resolveDefaultTab} from "../../utils/routeTabs"
import {extraExecutionTabRoutes} from "override/components/executions/executionTabsExtension"
import {storageKeys} from "../../utils/constants"
import {handled} from "../../utils/kestraHttp"

/** Parent route name for the Executions detail page. */
export const EXECUTION_PARENT_ROUTE = "executions/update"

/** Where an execution opens with no preference set. Shared by the redirect, `submitTask` and Settings. */
export const DEFAULT_EXECUTION_TAB = "gantt"

/**
 * The OSS Executions detail tabs; {@link EXECUTION_TAB_ROUTES} is this list with the edition's own
 * tabs merged in.
 *
 * Each entry is the vue-router child route that `<router-view>` renders; the
 * horizontal tab bar is derived from these records (see {@link useExecutionRoot}),
 * so tabs are defined once and colocated with the routes they map to.
 *
 * - `path` equals the tab token, keeping URLs byte-identical to the legacy
 *   `:tab` param.
 * - `meta.tab` is the tab token (resolved by `useActiveTab`).
 * - `meta.title` is the i18n key resolved to the bar label.
 * - `meta.maximized` / `meta.noOverflow` / `meta.fullHeight` drive the content section layout.
 * - `meta.locked` flags an Enterprise-locked tab (lock badge in the bar).
 * - `meta.reviewInBanner` flags a tab whose execution banner offers Review, so the top bar leaves it out.
 */
const OSS_EXECUTION_TAB_ROUTES: RouteRecordRaw[] = [
    {
        name: `${EXECUTION_PARENT_ROUTE}/overview`,
        path: "overview",
        component: () => import("./overview/Overview.vue"),
        meta: {tab: "overview", title: "overview", reviewInBanner: true, fullHeight: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/gantt`,
        path: "gantt",
        component: () => import("./Gantt.vue"),
        props: {showBanner: true},
        meta: {tab: "gantt", title: "gantt", reviewInBanner: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/logs`,
        path: "logs",
        component: () => import("./Logs.vue"),
        props: {showBanner: true},
        meta: {tab: "logs", title: "logs", reviewInBanner: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/outputs`,
        path: "outputs",
        component: () => import("./outputs/ExecutionVariableExplorer.vue"),
        meta: {tab: "outputs", title: "variable_explorer.title", maximized: true, noOverflow: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/metrics`,
        path: "metrics",
        component: () => import("./ExecutionMetric.vue"),
        meta: {tab: "metrics", title: "metrics", fullContainer: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/artifacts`,
        path: "artifacts",
        component: () => import("./Artifacts.vue"),
        meta: {tab: "artifacts", title: "execution_artifacts.title", maximized: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/dependencies`,
        path: "dependencies",
        component: () => import("../dependencies/Dependencies.vue"),
        props: {isReadOnly: true},
        meta: {tab: "dependencies", title: "dependencies", maximized: true},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/audit-logs`,
        path: "audit-logs",
        component: () => import("../demo/AuditLogs.vue"),
        meta: {tab: "audit-logs", title: "auditlogs", maximized: true, locked: true, docId: "auditlogs"},
    },
    {
        name: `${EXECUTION_PARENT_ROUTE}/assets`,
        path: "assets",
        component: () => import("../demo/Assets.vue"),
        props: {topbar: false},
        meta: {tab: "assets", title: "assets.title", maximized: true, locked: true, docId: "asset"},
    },
]

export const EXECUTION_TAB_ROUTES: RouteRecordRaw[] = mergeTabRoutes(OSS_EXECUTION_TAB_ROUTES, extraExecutionTabRoutes(EXECUTION_PARENT_ROUTE))

/**
 * Loads the execution the detail page is about into the store (EE reuses this for its own route
 * record). The page itself only learns of a missing execution when its SSE stream fails, which
 * cannot tell "not found" from "connection lost"; and what the guard loads is what the overview
 * tab would have fetched, so the page renders from the store instead of fetching it again.
 */
export const EXECUTION_ENTITY_META: RouteMeta = {
    entity: async (to) => {
        const {useExecutionsStore} = await import("../../stores/executions")
        return useExecutionsStore().loadExecution({id: String(to.params.id)})
    },
}

/**
 * The Executions detail page's own route: parent + children, colocated with the tab
 * definitions above so this page owns its full routing structure end to end.
 */
export const EXECUTION_ROUTE: RouteRecordRaw = {
    name: EXECUTION_PARENT_ROUTE,
    path: "/:tenant?/executions/:namespace/:flowId/:id",
    component: () => import("./ExecutionRoot.vue"),
    meta: EXECUTION_ENTITY_META,
    // Resolve legacy deep-links `{name: "executions/update", params: {tab}}` and bare
    // `/:id` URLs to the matching child route, preserving params and query.
    redirect: (to) => {
        const requested = (to.params.tab as string) || localStorage.getItem(storageKeys.EXECUTION_DEFAULT_TAB)
        const tab = resolveDefaultTab(EXECUTION_TAB_ROUTES, requested, DEFAULT_EXECUTION_TAB)
        return {name: `${EXECUTION_PARENT_ROUTE}/${tab}`, params: to.params, query: to.query}
    },
    children: EXECUTION_TAB_ROUTES,
}

/** Opens an execution known only by its id, for a link that has no namespace or flow id to build {@link EXECUTION_ROUTE} from. */
export const EXECUTION_BY_ID_ROUTE: RouteRecordRaw = {
    name: "executions/redirect",
    path: "/:tenant?/executions/:id",
    component: {render: () => null},
    meta: EXECUTION_ENTITY_META,
    beforeEnter: async (to) => {
        const {useExecutionsStore} = await import("../../stores/executions")
        try {
            const {namespace, flowId} = await useExecutionsStore().loadExecution({id: String(to.params.id), store: false})
            return {name: EXECUTION_PARENT_ROUTE, params: {...to.params, namespace, flowId}, query: to.query, hash: to.hash}
        } catch (error) {
            handled(error)
            return true
        }
    },
}
