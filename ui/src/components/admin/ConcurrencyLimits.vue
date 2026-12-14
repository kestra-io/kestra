<template>
    <TopNavBar :title="routeInfo.title" />

    <KsDataTable
        data-test="concurrency-limits-table"
        ref="dataTable"
        :loadData="loadData"
        :data="data?.results ?? []"
        :total="data?.total ?? 0"
        :currentPage="urlPage"
        :pageSize="urlSize"
        fitHeight
        @page-changed="({page, size, replace}: {page: number; size: number; replace?: boolean}) => router[replace ? 'replace' : 'push']({query: {...route.query, page: String(page), size: String(size)}})"
    >
        <template #empty>
            <Empty v-if="data !== undefined" type="concurrency_limits" />
        </template>
        <KsTableColumn
            v-for="column in COLUMNS"
            :key="column.prop"
            :prop="column.prop"
            :label="$t(column.label)"
        >
            <template #default="scope">
                <button v-if="column.prop === 'running' && canReset(scope.row as ConcurrencyLimit)" class="edit-running" data-test="edit-running" @click="openDialog(scope.row as ConcurrencyLimit)">
                    {{ scope.row[column.prop] }}
                    <IconEdit />
                </button>
                <KsEntityLink
                    data-test="concurrency-limits-namespaces-update-entity-link"
                    v-else-if="column.prop === 'namespace' && scope.row.namespace"
                    entity="namespace"
                    :value="scope.row.namespace"
                    :to="{name: 'namespaces/update', params: {id: scope.row.namespace}}"
                />
                <KsEntityLink
                    data-test="concurrency-limits-flows-update-entity-link"
                    v-else-if="column.prop === 'flowId' && scope.row.namespace && scope.row.flowId"
                    entity="flow"
                    :value="scope.row.flowId"
                    :to="{name: 'flows/update', params: {namespace: scope.row.namespace, id: scope.row.flowId}}"
                />
                <span v-else :data-test="`concurrency-limits-${column.prop}`">
                    {{ scope.row[column.prop] }}
                </span>
            </template>
        </KsTableColumn>
    </KsDataTable>
    <KsDialog data-test="concurrency-limits-edit-running-dialog" v-model="editRunning" :title="$t('concurrency_limit.dialog_title')" destroyOnClose :appendToBody="true" :dirty="isEditDirty">
        <KsAlert data-test="concurrency-limits-warning-alert" type="warning" :closable="false">
            {{ $t("concurrency_limit.warning") }}
        </KsAlert>
        <br>
        <KsInputNumber v-model="newRunningCount" data-test="running-count"/>
        <div v-if="!isRunningCountValid" class="running-count-error" role="alert" data-test="running-count-error">
            {{ $t("concurrency_limit.invalid_running_count", {max: MAX_RUNNING_COUNT.toLocaleString()}) }}
        </div>
        <template #footer>
            <KsButton data-test="concurrency-limits-edit-running" @click="editRunning = false">
                {{ $t("cancel") }}
            </KsButton>
            <KsButton type="primary" data-test="save-running" :disabled="!isRunningCountValid" @click="saveEditRunning()">
                {{ $t("save") }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script lang="ts" setup>
    import {computed, ref, useTemplateRef, watch} from "vue"
    import {useRoute, useRouter} from "vue-router"
    import {useI18n} from "vue-i18n"
    import TopNavBar from "../layout/TopNavBar.vue"
    import Empty from "../layout/empty/Empty.vue"
    import useRouteContext from "../../composables/useRouteContext"
    import {useClient, type ConcurrencyLimit} from "@kestra-io/kestra-sdk"
    import IconEdit from "vue-material-design-icons/Pencil.vue"
    import {apiUrlWithTenant} from "override/utils/route"
    import {useAuthStore} from "override/stores/auth"
    import {useToast} from "../../utils/toast"
    import resource from "../../models/resource"
    import action from "../../models/action"

    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()
    const authStore = useAuthStore()
    const toast = useToast()

    const baseUrl = computed(() => apiUrlWithTenant(route))

    const routeInfo = computed(() => {
        return {
            title: t("concurrency limits"),
        }
    })

    type ConcurrencyLimitRow = ConcurrencyLimit & {queued?: number}
    type ConcurrencyLimitPage = {results: ConcurrencyLimitRow[], total: number}

    const COLUMNS: {prop: keyof ConcurrencyLimitRow, label: string}[] = [
        {prop: "tenantId", label: "tenantId"},
        {prop: "namespace", label: "namespace"},
        {prop: "flowId", label: "flow"},
        {prop: "running", label: "running"},
        {prop: "queued", label: "concurrency_limit.queued"},
    ]

    const axios = useClient()
    const data = ref<ConcurrencyLimitPage>()

    const dataTable = useTemplateRef("dataTable")
    const urlPage = computed(() => Number(route.query.page) || 1)
    const urlSize = computed(() => Number(route.query.size) || 25)

    async function loadData({page, size}: {page: number, size: number}){
        try {
            const response = await axios.get<ConcurrencyLimitPage>(`${baseUrl.value}/concurrency-limit/search?page=${page}&size=${size}`)
            if(response?.status !== 200){
                throw new Error(`Failed to load concurrency limits: status ${response?.status}`)
            }
            if(page > 1 && response.data.results.length === 0 && response.data.total > 0){
                await router.push({query: {...route.query, page: "1"}})
                return
            }
            data.value = response.data
        } catch (error) {
            data.value = undefined
            throw error
        }
    }

    const MAX_RUNNING_COUNT = 2_147_483_647
    const editRunning = ref(false)
    const newRunningCount = ref<number>()
    const isRunningCountValid = computed(() => {
        const value = newRunningCount.value
        return typeof value === "number" && Number.isInteger(value) && value >= 0 && value <= MAX_RUNNING_COUNT
    })
    const editingRow = ref<ConcurrencyLimit|null>(null)

    const isEditDirty = computed(() => editingRow.value != null && newRunningCount.value !== editingRow.value.running)

    function canReset(row: ConcurrencyLimit) {
        const user = authStore.user
        if (user?.instanceOwner) {
            return true
        }
        return Boolean(row.namespace === ""
            ? user?.isAllowedGlobal(resource.FLOW, action.UPDATE_CONCURRENCY_LIMIT)
            : user?.isAllowed(resource.FLOW, action.UPDATE_CONCURRENCY_LIMIT, row.namespace))
    }

    function openDialog(row: ConcurrencyLimit){
        editRunning.value = true
        newRunningCount.value = row.running ?? 0
        editingRow.value = row
    }

    async function saveEditRunning(){
        const row = editingRow.value
        if(!row || !isRunningCountValid.value){
            return
        }
        try {
            await axios.put(`${baseUrl.value}/concurrency-limit`, {
                namespace: row.namespace,
                flowId: row.flowId,
                running: newRunningCount.value,
            })
        } catch (error) {
            toast.requestError(error, t("concurrency_limit.save_error"))
            return
        }
        editRunning.value = false
        await dataTable.value?.reload()
    }

    watch(baseUrl, () => dataTable.value?.resetAndReload())

    useRouteContext(routeInfo)
</script>

<style scoped>
    .running-count-error {
        margin-top: var(--ks-spacing-2);
        color: var(--ks-text-error);
        font-size: var(--ks-font-size-sm);
    }

    .edit-running {
        border: solid 1px transparent;
        background: none;
        display: flex;
        gap: .5rem;
        align-items: center;
        border-radius: var(--ks-radius-xs);
        &:hover{
            border-color: var(--ks-border-default);
        }
    }
</style>
