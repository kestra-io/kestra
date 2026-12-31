import {computed, Ref} from "vue"
import {useRoute} from "vue-router"
import {useI18n} from "vue-i18n"
import type {BookmarkLabelPart} from "../../../utils/bookmarkLabel"

interface Breadcrumb {
    label: string;
    link?: {name: string; params?: Record<string, string>};
    disabled?: boolean;
}

interface Details {
    title: string;
    breadcrumb: Breadcrumb[];
    bookmarkLabel: BookmarkLabelPart[];
}

export function useHelpers() {
    const route = useRoute()
    const {t} = useI18n({useScope: "global"})

    const serverId = computed(() => route.params?.id as string | undefined)
    const isCreate = computed(() => !serverId.value)

    const listRoute = computed(() => ({
        name: String(route.name ?? "").startsWith("admin/instance/")
            ? "admin/instance/mcp-servers"
            : "admin/mcp-servers",
        params: {tenant: route.params.tenant as string},
    }))

    const details: Ref<Details> = computed(() => ({
        title: isCreate.value ? t("mcp.create") : (serverId.value ?? t("mcp.servers")),
        breadcrumb: [
            {
                label: t("mcp.servers"),
                link: listRoute.value,
            },
        ],
        bookmarkLabel: [{key: "mcp.servers"}, serverId.value || {key: "mcp.create"}],
    }))

    return {details, serverId, isCreate, listRoute}
}
