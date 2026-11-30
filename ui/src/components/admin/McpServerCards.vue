<template>
    <div
        v-if="loading"
        class="loading"
    >
        <KsIcon
            class="is-loading"
            size="sm"
        >
            <Loading />
        </KsIcon>
    </div>

    <KsNoData
        v-else-if="servers.length === 0"
        class="empty"
        :description="$t('mcp.no_servers')"
    />

    <div
        v-else
        class="server-list"
    >
        <h2 class="list-title">{{ $t("mcp.your_servers") }}</h2>

        <section class="list-card">
            <header class="list-header">
                {{ $t("mcp.servers_count", {count: servers.length}) }}
            </header>

            <McpServerCard
                v-for="server in servers"
                :id="server.id"
                :key="server.tenantId ? `${server.tenantId}/${server.id}` : server.id"
                :tenant="tenantLabel?.(server)"
                :serverType="server.serverType"
                :authType="server.authType"
                :disabled="server.disabled"
                :isDefault="server.isDefault"
                :to="serverLink(server)"
                :canDelete="canDelete(server)"
                @delete="emit('delete', server)"
            />
        </section>
    </div>
</template>

<script lang="ts" setup>
    import type {RouteLocationRaw} from "vue-router"
    import type {McpServer} from "../../stores/mcp"
    import McpServerCard from "./McpServerCard.vue"
    import Loading from "vue-material-design-icons/Loading.vue"

    export type DisplayServer = Pick<McpServer, "id" | "serverType" | "authType" | "disabled"> & {
        tenantId?: string | null;
        isDefault?: boolean;
    };

    defineProps<{
        servers: DisplayServer[];
        loading?: boolean;
        serverLink: (server: DisplayServer) => RouteLocationRaw | undefined;
        canDelete: (server: DisplayServer) => boolean;
        tenantLabel?: (server: DisplayServer) => string | undefined;
    }>()

    const emit = defineEmits<{
        delete: [server: DisplayServer];
    }>()
</script>

<style scoped>
    .loading {
        display: flex;
        justify-content: center;
        width: 100%;
        padding: var(--ks-spacing-6);
    }

    .empty {
        width: 100%;
    }

    .server-list {
        width: 100%;
        max-width: 600px;
        margin: var(--ks-spacing-6) auto 0;
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-3);
    }

    .list-title {
        margin: 0;
        font-size: var(--ks-font-size-lg);
        font-weight: var(--ks-font-weight-semibold);
        color: var(--ks-text-primary);
    }

    .list-card {
        background: var(--ks-bg-surface);
        border: var(--ks-border-block-primary);
        border-radius: var(--ks-radius-lg);
        box-shadow: 0px 2px 8px 0px var(--ks-shadow-surface);
        overflow: hidden;
    }

    .list-header {
        padding: var(--ks-spacing-4) 1.25rem;
        border-bottom: var(--ks-border-block-secondary);
        font-size: var(--ks-font-size-sm);
        font-weight: var(--ks-font-weight-regular);
        color: var(--ks-text-secondary);
    }
</style>
