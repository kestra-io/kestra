<template>
    <TopNavBar :title="details.title" :breadcrumb="details.breadcrumb" :titleSiblings="details.titleSiblings" :bookmarkLabel="details.bookmarkLabel">
        <template #actions>
            <Actions />
        </template>
    </TopNavBar>
    <Tabs :key="namespace ? 'update' : 'create'" :tabs :routeName="namespace ? 'namespaces/update' : ''" :namespace vertical />
</template>

<script setup lang="ts">
    import {computed, Ref, watch, onMounted} from "vue"
    import {useRoute, useRouter} from "vue-router"
    import {useTabs} from "override/components/namespaces/useTabs"
    import {useHelpers} from "./utils/useHelpers"
    import useRouteContext from "../../composables/useRouteContext"
    import {useActiveTab} from "../../composables/useActiveTab"
    import {useNamespacesStore} from "override/stores/namespaces"
    import TopNavBar from "../layout/TopNavBar.vue"
    import Actions from "override/components/namespaces/Actions.vue"
    import {useMiscStore} from "override/stores/misc"
    import {provideNamespacePageState} from "override/composables/namespacePageState"
    import Tabs from "../Tabs.vue"
    import {defaultTimeRange} from "../executions/timeRangeWiden"

    provideNamespacePageState()
    const {tabs} = useTabs()
    const {details} = useHelpers()

    const route = useRoute()
    const router = useRouter()

    const context = computed(() => ({title:details.value.title}))
    useRouteContext(context)

    const namespace = computed(() => route.params?.id) as Ref<string>

    const miscStore = useMiscStore()
    const namespacesStore = useNamespacesStore()
    const activeTabName = useActiveTab()

    // The route guard loads the namespace into the store before this page mounts (see its route
    // record), so this only fetches what the store does not already hold.
    const loadNamespace = () => {
        if (!namespace.value || namespacesStore.namespace?.id === namespace.value) return
        namespacesStore.load(namespace.value)
    }

    watch(namespace, loadNamespace)

    watch([activeTabName, namespace], ([newTab]) => {
        if (newTab === "overview") {
            const dateTimeKeys = ["startDate", "endDate", "timeRange"]

            if (!Object.keys(route.query).some((key) => dateTimeKeys.some((dateTimeKey) => key.includes(dateTimeKey)))) {
                const DEFAULT_DURATION = defaultTimeRange(miscStore.configs?.chartDefaultDuration)
                const newQuery = {...route.query, "filters[timeRange][EQUALS]": DEFAULT_DURATION}
                router.replace({name: route.name, params: route.params, query: newQuery})
            }
        }
    }, {immediate: true})

    onMounted(() => {
        const main = document.querySelector("main")
        if(main) main.scrollTop = 0

        loadNamespace()
    })
</script>
