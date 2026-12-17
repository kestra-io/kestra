<template>
    <Navbar :title="routeInfo.title">
        <template #actions>
            <Action
                data-test="namespaces-create"
                v-if="!isOSS && canCreate"
                :label="$t('create')"
                :to="{name: 'namespaces/create', params: {tab: 'edit'}}"
            />
        </template>
    </Navbar>

    <KsRow class="row-padding">
        <KSFilter
            :configuration="namespacesFilter"
            :prefix="'namespaces-list'"
            :tableOptions="{
                chart: {shown: false},
                columns: {shown: false},
                refresh: {shown: false}
            }"
            :buttons="{
                savedFilters: {shown: false},
                tableOptions: {shown: false}
            }"
        />

        <KsCol v-if="loaded && namespaces.length === 0" class="namespaces empty-state">
            <span>{{ $t(hasUserFilters ? "no_namespaces" : "no_namespaces_yet") }}</span>
        </KsCol>

        <KsCol
            v-for="namespace in namespacesHierarchy"
            :key="namespace.id"
            class="namespaces"
            :class="{system: namespace.id === systemNamespace}"
        >
            <KsTree
                :data="[namespace]"
                defaultExpandAll
                class="rounded-full namespace-tree"
            >
                <template #default="{data}">
                    <router-link
                        data-test="namespaces-system-namespace-link"
                        :to="{
                            name: `namespaces/update/${data.system ? 'blueprints' : 'overview'}`,
                            params: {
                                id: data.id,
                            },
                        }"
                        class="node"
                    >
                        <div class="namespace-row">
                            <FolderOpenOutline class="icon" />
                            <span class="namespace-label">
                                {{ namespaceLabel(data.label) }}
                            </span>
                            <slot name="description" :namespace="data" />
                            <span v-if="data.system" class="system">
                                {{ $t("system_namespace") }}
                            </span>
                        </div>
                        <KsButton data-test="namespaces-text-search" size="small" tabindex="-1" aria-hidden="true">
                            <TextSearch />
                        </KsButton>
                    </router-link>
                </template>
            </KsTree>
        </KsCol>
    </KsRow>
</template>

<script setup lang="ts">
    import {computed, Ref, ref, watch} from "vue"

    import {useRoute} from "vue-router"
    import useRouteContext from "../../../composables/useRouteContext"
    import useNamespaces from "../../../composables/useNamespaces"
    import {useI18n} from "vue-i18n"
    import {useMiscStore} from "override/stores/misc"
    import {useSystemNamespace} from "../../../composables/useSystemNamespace"

    import Navbar from "../../../components/layout/TopNavBar.vue"
    import Action from "../../../components/namespaces/components/buttons/Action.vue"
    import {KsFilter as KSFilter} from "@kestra-io/design-system"
    import {routeQueryToQueryFilters} from "../../../utils/queryFilters"
    import {useNamespacesFilter} from "../../../components/filter/configurations/namespacesFilter"
    import resource from "../../../models/resource"
    import action from "../../../models/action"

    import FolderOpenOutline from "vue-material-design-icons/FolderOpenOutline.vue"
    import TextSearch from "vue-material-design-icons/TextSearch.vue"
    import {useAuthStore} from "override/stores/auth"
    import {Namespace} from "@kestra-io/kestra-sdk"

    const namespacesFilter = useNamespacesFilter()

    interface Node {
        id: string;
        label: string;
        description?: string;
        disabled?: boolean;
        children?: Node[];
        system?: boolean;
    }

    // Accumulator shape while building the hierarchy: children are keyed by label for O(1)
    // lookup during the single pass over namespaces.value, then flattened to Node[] by build().
    interface BuildNode {
        id: string;
        label: string;
        description?: string;
        children: Record<string, BuildNode>;
    }

    const route = useRoute()

    const {t} = useI18n({useScope: "global"})

    const routeInfo = computed(() => ({title: t("namespaces")}))
    useRouteContext(routeInfo)

    const authStore = useAuthStore()
    const canCreate = computed(() => {
        return authStore.user?.hasAnyAction(resource.NAMESPACE, action.CREATE)
    })

    const namespaces = ref([]) as Ref<Namespace[]>
    const loaded = ref(false)
    const hasUserFilters = computed(() => Object.keys(route.query).some((key) => key.startsWith("filters[")))
    const loadData = async () => {
        namespaces.value = await useNamespaces(1000, {filters: routeQueryToQueryFilters(route.query)}).all()
        loaded.value = true
    }

    watch(
        () => route.query,
        () => loadData(),
        {immediate: true, deep: true},
    )

    const systemNamespace = useSystemNamespace()

    const isOSS = computed(() => useMiscStore().configs?.edition === "OSS")

    const namespacesHierarchy = computed(() => {
        if (namespaces.value === undefined || namespaces.value.length === 0) {
            return []
        }

        const map: Record<string, BuildNode> = {}

        namespaces.value.forEach((item) => {
            const parts = item.id.split(".")
            let currentLevel: Record<string, BuildNode> = map

            parts.forEach((_part, index) => {
                const label = parts.slice(0, index + 1).join(".")
                const isLeaf = index === parts.length - 1

                if (!currentLevel[label])
                    currentLevel[label] = {
                        id: label,
                        label,
                        description: isLeaf ? item.description : undefined,
                        children: {},
                    }
                currentLevel = currentLevel[label].children
            })
        })

        const build = (nodes: Record<string, BuildNode>): Node[] => {
            return Object.values(nodes).map((node) => {
                const result: Node = {
                    id: node.id,
                    label: node.label,
                    description: node.description,
                    children: build(node.children),
                }
                return result
            })
        }

        const result = build(map)

        const system = result.findIndex(
            (namespace) => namespace.id === systemNamespace.value,
        )

        if (system !== -1) {
            const [systemItem] = result.splice(system, 1)
            result.unshift({...systemItem, system: true})
        }

        return result
    })

    const namespaceLabel = (path: string) => {
        const segments = path.split(".")
        return segments.length > 1 ? segments[segments.length - 1] : path
    }
</script>

<style scoped>

.row-padding {
    padding: var(--ks-spacing-6);
}

.namespaces {
    margin: 0.25rem 0;
    border-radius: var(--kel-border-radius-round);
    border: 1px solid var(--ks-border-default);
    box-shadow: 0px 2px 4px 0px var(--ks-shadow-element);

    &.empty-state {
        padding: var(--ks-spacing-4);
    }

    .namespace-tree {
        height: auto;
        padding: var(--ks-spacing-2);
    }

    .namespace-row {
        display: flex;
    }

    .namespace-label {
        padding-inline-end: var(--ks-spacing-4);
    }

    &.system {
        border-color: var(--ks-border-focus);

        & span.system {
            line-height: 1.5rem;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-primary);
        }
    }

    .rounded-full {
        border-radius: var(--kel-border-radius-round);
        background-color: var(--ks-bg-surface);
    }

    & .namespace-tree {
        --ks-tree-node-height: 2.25rem;
        --ks-tree-node-radius: var(--kel-border-radius-round);
        --ks-tree-node-hover-bg: var(--ks-bg-base);
        --ks-tree-node-focus-bg: transparent;
        --ks-tree-node-overflow: hidden;
    }

    .icon {
        margin-inline-end: var(--ks-spacing-2);
        color: var(--ks-text-link);
    }

    .node {
        flex: 1;
        display: flex;
        align-items: center;
        justify-content: space-between;
        padding: 0 0.5rem;
        color: var(--ks-text-primary);

        &:hover {
            background: transparent;
            color: var(--ks-text-link);
        }
    }
}
</style>
