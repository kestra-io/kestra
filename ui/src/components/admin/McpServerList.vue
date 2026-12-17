<template>
    <TopNavBar
        :title="$t('mcp.servers')"
        :description="$t('mcp.page_description')"
    >
        <template
            v-if="showCreate && activeTab === FLOWS_TAB"
            #actions
        >
            <Action
                :label="$t('mcp.create')"
                :to="{name: 'admin/mcp-servers/create', params: {tab: 'edit', tenant: route.params.tenant}}"
            />
        </template>
    </TopNavBar>

    <Tabs
        v-if="leadingTab"
        :tabs="tabs"
    />

    <section
        v-else
        class="container"
    >
        <McpServerCards v-bind="cardsProps" @delete="confirmDelete" />
    </section>
</template>

<script lang="ts" setup>
    import {computed, markRaw, onMounted, ref} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute} from "vue-router"
    import type {RouteLocationRaw} from "vue-router"

    import {useMcpStore, type McpServer} from "../../stores/mcp"
    import {useMiscStore} from "override/stores/misc"
    import {useAuthStore} from "override/stores/auth"

    import useRouteContext from "../../composables/useRouteContext"

    import TopNavBar from "../layout/TopNavBar.vue"
    import Tabs, {type Tab} from "../Tabs.vue"
    import Action from "../namespaces/components/buttons/Action.vue"
    import McpServerCards, {type DisplayServer} from "./McpServerCards.vue"

    import {useToast} from "../../utils/toast"
    import resource from "../../models/resource"
    import action from "../../models/action"

    const props = defineProps<{
        instanceServers?: DisplayServer[];
        /**
         * A tab shown before the flow MCP servers, which then move to their own tab.
         */
        leadingTab?: Tab;
    }>()

    const FLOWS_TAB = "flows"

    const {t} = useI18n({useScope: "global"})
    const route = useRoute()
    const toast = useToast()
    const mcpStore = useMcpStore()
    const miscStore = useMiscStore()
    const authStore = useAuthStore()

    const tenantServers = ref<McpServer[]>([])
    const loading = ref(false)

    const instanceMode = computed(() => props.instanceServers !== undefined)
    const isOSS = computed(() => miscStore.configs?.edition === "OSS")

    const canCreate = computed(() =>
        authStore.user?.isAllowedGlobal?.(resource.MCP_SERVER, action.CREATE),
    )

    const canView = computed(() =>
        isOSS.value
        || authStore.user?.isAllowedGlobal?.(resource.MCP_SERVER, action.VIEW),
    )

    const canDeleteServers = computed(() =>
        authStore.user?.isAllowedGlobal?.(resource.MCP_SERVER, action.DELETE) ?? true,
    )

    const showCreate = computed(() =>
        !instanceMode.value
        && (isOSS.value || Boolean(canCreate.value)),
    )

    const activeTab = computed(() => !props.leadingTab || route.params.tab === FLOWS_TAB ? FLOWS_TAB : props.leadingTab.name)

    const routeTo = (server: DisplayServer): RouteLocationRaw => {
        const params: Record<string, string> = {id: server.id, tab: "edit", tenant: route.params.tenant as string}

        if (instanceMode.value) {
            return {
                name: "admin/instance/mcp-servers/update",
                params: {...params, tenant: server.tenantId ?? "main"},
            }
        }

        return {name: "admin/mcp-servers/update", params}
    }

    const serverLink = (server: DisplayServer): RouteLocationRaw | undefined =>
        canView.value ? routeTo(server) : undefined

    const canDelete = (): boolean => !instanceMode.value && canDeleteServers.value

    const tenantLabel = (server: DisplayServer): string | undefined =>
        instanceMode.value ? server.tenantId ?? t("mcp.main_tenant") : undefined

    const cardsProps = computed(() => ({
        servers: instanceMode.value ? props.instanceServers ?? [] : tenantServers.value,
        loading: loading.value,
        serverLink,
        canDelete,
        tenantLabel,
    }))

    const tabs = computed<Tab[]>(() => [
        ...(props.leadingTab ? [props.leadingTab] : []),
        {name: FLOWS_TAB, title: t("mcp.flow_servers"), component: markRaw(McpServerCards), props: cardsProps.value, "v-on": {delete: confirmDelete}},
    ])

    const routeInfo = computed(() => ({title: t("mcp.servers")}))
    useRouteContext(routeInfo)

    function confirmDelete(server: DisplayServer): void {
        toast.confirm(t("mcp.delete_confirm"), async () => {
            try {
                await mcpStore.remove(server.id)
                toast.deleted(server.id)
                tenantServers.value = tenantServers.value.filter((s) => s.id !== server.id)
            } catch (e) {
                console.error("Failed to delete MCP server", e)
            }
        })
    }

    onMounted(async () => {
        if (instanceMode.value) {
            return
        }

        loading.value = true
        try {
            const result = await mcpStore.list()
            tenantServers.value = result?.results ?? []
        } finally {
            loading.value = false
        }
    })
</script>
