<template>
    <TopNavBar :title="$t('triggers')">
        <template v-if="isManageTab" #actions>
            <ul>
                <li>
                    <KsButton data-test="triggers-export-triggers" :icon="Download" @click="exportTriggers">
                        {{ $t("export_csv") }}
                    </KsButton>
                </li>
            </ul>
        </template>
    </TopNavBar>
    <Tabs :tabs="tabs" routeName="admin/triggers" />
</template>

<script setup lang="ts">
    import {computed, markRaw, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import Download from "vue-material-design-icons/Download.vue"

    import TopNavBar from "../../layout/TopNavBar.vue"
    import Tabs from "../../Tabs.vue"
    import TriggersGrid from "./TriggersGrid.vue"
    import TriggersManage from "./TriggersManage.vue"

    import useRouteContext from "../../../composables/useRouteContext"
    import {exportTriggersAsCSV} from "../../../utils/triggers"

    import {storageKeys} from "../../../utils/constants"
    const VALID_TABS = ["add", "manage"] as const

    type ValidTab = typeof VALID_TABS[number];

    const storedDefaultTab = localStorage.getItem(storageKeys.TRIGGERS_DEFAULT_TAB) ?? ""
    const DEFAULT_TAB: ValidTab = VALID_TABS.includes(storedDefaultTab as ValidTab) ? storedDefaultTab as ValidTab : "add"

    const {t} = useI18n({useScope: "global"})
    const route = useRoute()
    const router = useRouter()

    useRouteContext(computed(() => ({title: t("triggers")})))

    const tabs = computed(() => [
        {name: "add", title: t("triggers_tabs_add"), component: markRaw(TriggersGrid)},
        {name: "manage", title: t("triggers_tabs_manage"), component: markRaw(TriggersManage), fullContainer: true},
    ])

    const isManageTab = computed(() => route.params.tab === "manage")

    watch(() => route.params.tab, (tab) => {
        const resolved = VALID_TABS.includes(tab as ValidTab) ? tab as ValidTab : DEFAULT_TAB
        if (tab !== resolved) {
            router.replace({name: "admin/triggers", params: {...route.params, tab: resolved}})
        }
    }, {immediate: true})

    const exportTriggers = () => exportTriggersAsCSV(route.query)
</script>
