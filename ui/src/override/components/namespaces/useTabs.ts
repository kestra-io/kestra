import {computed} from "vue"
import {useRoute} from "vue-router"
import {useI18n} from "vue-i18n"

import {
    Tab,
    ORDER,
    useHelpers,
} from "../../../components/namespaces/utils/useHelpers"

import DemoNamespace from "../../../components/demo/Namespace.vue"

import KVTable from "../../../components/kv/KVTable.vue"

const lockedProps = (tab: string) => ({
    locked: true,
    component: DemoNamespace,
    props: {tab},
})

export function useTabs() {
    const route = useRoute()
    const {t} = useI18n({useScope: "global"})

    const namespace = computed(() => route.params?.id as string)
    const {tabs: baseTabs} = useHelpers()

    const tabs = computed<Tab[]>(() => {
        const merged: Tab[] = [
            ...baseTabs.value,
            {
                ...lockedProps("edit"),
                name: "edit",
                title: t("edit"),
            },
            {
                ...lockedProps("secrets"),
                name: "secrets",
                title: t("secret.names"),
            },
            {
                ...lockedProps("credentials"),
                name: "credentials",
                title: t("demos.credentials.label"),
            },
            {
                ...lockedProps("assets"),
                name: "assets",
                title: t("assets.title"),
            },
            {
                ...lockedProps("variables"),
                name: "variables",
                title: t("variables"),
            },
            {
                ...lockedProps("policies"),
                name: "policies",
                title: t("demos.policies.label"),
            },
            {
                name: "kv",
                title: t("kv.name"),
                component: KVTable,
                props: {namespace: namespace.value},
                fullContainer: true,
            },
            {
                ...lockedProps("events"),
                name: "events",
                title: t("demos.namespace.events.label"),
            },
            {
                ...lockedProps("reusable-inputs"),
                name: "reusable-inputs",
                title: t("demos.namespace.reusable-inputs.label"),
            },
            {
                ...lockedProps("history"),
                name: "history",
                title: t("revisions"),
            },
            {
                ...lockedProps("audit-logs"),
                name: "audit-logs",
                title: t("auditlogs"),
            },
        ]

        merged.sort((a, b) => ORDER.indexOf(a.name) - ORDER.indexOf(b.name))
        return merged
    })

    return {tabs}
}
