<template>
    <KsDataTable
        data-test="kv-table-delete-table"
        ref="dataTable"
        :loadData="loadData"
        :data="hasVisibleColumns ? kvs : []"
        :total="hasVisibleColumns ? total : 0"
        :currentPage="urlPage"
        :pageSize="urlSize"
        :defaultSort="defaultSort"
        @page-changed="onPageChanged"
        @sort-change="({prop, order}: {prop: string | null; order: string | null}) => router.push({query: {...route.query, sort: `${prop}:${order === 'ascending' ? 'asc' : 'desc'}`}})"
        :no-data-text="hasVisibleColumns ? $t('no_results.kv_pairs') : $t('no_results.all_columns_hidden')"
        :no-data-description="hasVisibleColumns ? undefined : $t('no_results.all_columns_hidden_description')"
        :fitHeight="!paneView"
        selectable
        :rowSelectable="isRowSelectable"
        :showSelection="!paneView"
        :rowKey="(row: KvEntry) => `${row.namespace}-${row.key}`"
    >
        <template #top v-if="!paneView">
            <KSFilter
                :configuration="kvFilter"
                :tableOptions="{
                    chart: {shown: false},
                    columns: {shown: true},
                    refresh: {shown: true, callback: () => dataTable?.reload()}
                }"
                prefix="kv"
                :buttons="{savedFilters: {shown: !namespace}}"
                :properties="{
                    shown: true,
                    columns: optionalColumns,
                    displayColumns: visibleColumns,
                    storageKey: storageKey
                }"
                @update-properties="updateVisibleColumns"
            />
        </template>

        <template #bulk-actions>
            <KsButton data-test="kv-table-remove-kvs" :icon="Delete" type="default" @click="removeKvs()">
                {{ $t("delete") }}
            </KsButton>
        </template>

        <template v-for="colProp in orderedVisibleColumns" :key="colProp">
            <KsTableColumn
                v-if="colProp === 'namespace' && namespace === undefined && !paneView"
                prop="namespace"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('namespace')"
            >
                <template #default="scope">
                    <KsEntityLink
                        data-test="kv-table-namespaces-update-entity-link"
                        v-if="scope.row.namespace"
                        entity="namespace"
                        :value="scope.row.namespace"
                        :to="{name: 'namespaces/update', params: {id: scope.row.namespace}}"
                    />
                </template>
            </KsTableColumn>
            <template v-else-if="colProp === 'key'">
                <KsTableColumn
                    prop="key"
                    sortable="custom"
                    :sortOrders="['ascending', 'descending']"
                    :label="$t('key')"
                >
                    <template #default="scope">
                        <KsId v-if="scope.row.key !== undefined" :value="scope.row.key" :shrink="false" @click="viewKvModal(scope.row)" />
                    </template>
                </KsTableColumn>
                <KsTableColumn v-if="!paneView && canListFlows" columnKey="usedBy" :label="$t('key_usages.title')">
                    <template #default="scope">
                        <KeyUsageCount
                            v-if="scope.row.namespace && scope.row.key"
                            :target="{kind: 'kv', namespace: scope.row.namespace, key: scope.row.key}"
                            @open="viewKvModal(scope.row)"
                        />
                    </template>
                </KsTableColumn>
            </template>
            <KsTableColumn
                v-else-if="colProp === 'description' && !paneView"
                prop="description"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('description')"
            />
            <KsTableColumn
                v-else-if="colProp === 'updateDate'"
                prop="updateDate"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('last modified')"
            >
                <template #default="scope">
                    <KsDateAgo :date="convertToUserTimezone(scope.row.updateDate)" inverted />
                </template>
            </KsTableColumn>
            <KsTableColumn
                v-else-if="colProp === 'expirationDate' && !paneView"
                prop="expirationDate"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('expiration date')"
            >
                <template #default="scope">
                    <KsDateAgo v-if="scope.row.expirationDate" :date="convertToUserTimezone(scope.row.expirationDate)" />
                </template>
            </KsTableColumn>
        </template>

        <KsTableColumn v-if="hasVisibleColumns" columnKey="copy" className="row-action">
            <template #default="scope">
                <KsIconButton
                    data-test="kv-table-copy-key"
                    v-if="scope.row.key !== undefined"
                    :tooltip="$t('copy_pebble_expression')"
                    placement="left"
                    @click="copyKey(scope.row.key)"
                >
                    <ContentCopy />
                </KsIconButton>
            </template>
        </KsTableColumn>

        <KsTableColumn v-if="!paneView && hasVisibleColumns" columnKey="view" className="row-action">
            <template #default="scope">
                <KsIconButton
                    data-test="kv-table-view-kv-modal"
                    v-if="!canUpdate(scope.row) && canRead(scope.row)"
                    :tooltip="$t('show')"
                    placement="left"
                    @click="viewKvModal(scope.row)"
                >
                    <TextSearch />
                </KsIconButton>
            </template>
        </KsTableColumn>

        <KsTableColumn v-if="!paneView && hasVisibleColumns" columnKey="update" className="row-action">
            <template #default="scope">
                <KsIconButton
                    v-if="canUpdate(scope.row)"
                    data-test="kv-edit"
                    :tooltip="$t('edit')"
                    placement="left"
                    @click="updateKvModal(scope.row)"
                >
                    <Pencil />
                </KsIconButton>
            </template>
        </KsTableColumn>

        <KsTableColumn v-if="!paneView && hasVisibleColumns" columnKey="delete" className="row-action">
            <template #default="scope">
                <KsIconButton
                    v-if="canDelete(scope.row)"
                    data-test="kv-delete"
                    :tooltip="$t('delete')"
                    placement="left"
                    @click="removeKv(scope.row.namespace, scope.row.key)"
                >
                    <Delete />
                </KsIconButton>
            </template>
        </KsTableColumn>
    </KsDataTable>

    <KsDrawer
        data-test="kv-table-edit-drawer"
        v-if="addKvDrawerVisible"
        v-model="addKvDrawerVisible"
        :title="kvModalTitle"
        :dirty="isKvDirty"
    >
        <KsForm class="ks-horizontal" :model="kv" :rules="rules" ref="formRef">
            <KsFormItem v-if="namespace === undefined" :label="$t('namespace')" prop="namespace" required data-test="kv-namespace">
                <NamespaceSelect
                    v-model="kv.namespace"
                    :readOnly="kv.update"
                />
            </KsFormItem>

            <KsFormItem :label="$t('key')" prop="key" required data-test="kv-key">
                <KsInput data-test="kv-table-key-input" v-model="kv.key" :disabled="kv.update" />
            </KsFormItem>

            <KsFormItem data-test="kv-table-type-field" :label="$t('kv.type')" prop="type" required>
                <KsSelect
                    v-model="kv.type"
                    data-test="kv-type"
                    :disabled="kv.update"
                    @change="kv.value = undefined"
                >
                    <KsOption value="STRING" />
                    <KsOption value="NUMBER" />
                    <KsOption value="BOOLEAN" />
                    <KsOption value="DATETIME" />
                    <KsOption value="DATE" />
                    <KsOption value="DURATION" />
                    <KsOption value="JSON" />
                </KsSelect>
            </KsFormItem>

            <KsFormItem :label="$t('value')" prop="value" :required="kv.type !== 'BOOLEAN'" data-test="kv-value">
                <KsInput data-test="kv-table-string-value-input" v-if="kv.type === 'STRING'" type="textarea" :rows="5" v-model="stringValue" />
                <KsInput data-test="kv-table-number-value-input" v-else-if="kv.type === 'NUMBER'" type="number" v-model="numberValue" />
                <KsSwitch
                    data-test="kv-table-boolean-value-switch"
                    v-else-if="kv.type === 'BOOLEAN'"
                    :activeText="$t('true')"
                    v-model="booleanValue"
                    class="switch-text"
                />
                <KsDatePicker
                    data-test="kv-table-kv-date"
                    v-else-if="kv.type === 'DATETIME'"
                    v-model="kv.value"
                    type="datetime"
                    :timezone="dateUtils.currentTimezone()"
                />
                <KsDatePicker
                    data-test="kv-table-kv-date"
                    v-else-if="kv.type === 'DATE'"
                    v-model="kv.value"
                    type="date"
                />
                <TimeSelect
                    v-else-if="kv.type === 'DURATION'"
                    :fromNow="false"
                    :timeRange="durationValue"
                    clearable
                    allowCustom
                    @update:model-value="durationValue = $event.timeRange"
                />
                <KsEditor
                    data-test="kv-table-string-value-editor"
                    v-bind="editorBindings"
                    :options="{fullHeight: false}"
                    :inline="true"
                    :navbar="false"
                    v-else-if="kv.type === 'JSON'"
                    lang="json"
                    v-model="stringValue"
                />
            </KsFormItem>

            <KsFormItem :label="$t('description')" prop="description" data-test="kv-description">
                <KsInput data-test="kv-table-description-input" v-model="kv.description" />
            </KsFormItem>

            <KsFormItem :label="$t('expiration')" prop="ttl" data-test="kv-ttl" :data-value="kv.ttl">
                <TimeSelect
                    :fromNow="false"
                    allowInfinite
                    allowCustom
                    :placeholder="kv.ttl ? $t('datepicker.custom') : $t('datepicker.never')"
                    :timeRange="kv.ttl"
                    clearable
                    includeNever
                    @update:model-value="onTtlChange"
                />
                <span v-if="currentExpiration" class="expiration-hint" data-test="kv-expiration-hint">
                    {{ $t("kv.expiration_hint", {date: currentExpiration}) }}
                </span>
            </KsFormItem>
        </KsForm>

        <template #footer>
            <KsButton :icon="ContentSave" data-test="kv-save" @click="saveKv(formRef)" type="primary">
                {{ $t('save') }}
            </KsButton>
        </template>
    </KsDrawer>

    <KsDrawer
        data-test="kv-table-view-drawer"
        v-if="viewKvDrawerVisible"
        v-model="viewKvDrawerVisible"
        :title="$t('show')"
    >
        <KsForm class="ks-horizontal">
            <KsFormItem data-test="kv-table-namespace-field" v-if="viewKv.namespace" :label="$t('namespace')">
                <KsInput data-test="kv-table-namespace-input" :modelValue="viewKv.namespace" disabled />
            </KsFormItem>
            <KsFormItem data-test="kv-table-key-field" :label="$t('key')">
                <KsInput data-test="kv-table-view-key-input" :modelValue="viewKv.key" disabled />
            </KsFormItem>
            <KsFormItem data-test="kv-table-kv-type-field" :label="$t('kv.type')">
                <KsInput data-test="kv-table-type-input" :modelValue="viewKv.type" disabled />
            </KsFormItem>
            <KsFormItem data-test="kv-table-field" :label="$t('value')">
                <KsInput data-test="kv-table-input" type="textarea" :rows="5" :modelValue="viewKv.value" readonly />
            </KsFormItem>
            <KsFormItem data-test="kv-table-description-field" v-if="viewKv.description" :label="$t('description')">
                <KsInput data-test="kv-table-view-description-input" :modelValue="viewKv.description" disabled />
            </KsFormItem>
        </KsForm>
        <KeyUsages
            v-if="canListFlows && viewKv.namespace && viewKv.key"
            :target="{kind: 'kv', namespace: viewKv.namespace, key: viewKv.key}"
        />
    </KsDrawer>

    <KsDrawer
        data-test="kv-table-inherited-drawer"
        v-if="namespacesStore.inheritedKVModalVisible"
        v-model="namespacesStore.inheritedKVModalVisible"
        :title="$t('kv.inherited')"
    >
        <InheritedKVs
            v-if="namespacesStore.namespace?.id"
            :namespace="namespacesStore.namespace.id"
        />
    </KsDrawer>
</template>

<script setup lang="ts">
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import {computed, nextTick, ref, useTemplateRef, watch} from "vue"

    import Delete from "vue-material-design-icons/Delete.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import ContentSave from "vue-material-design-icons/ContentSave.vue"
    import Pencil from "vue-material-design-icons/Pencil.vue"
    import TextSearch from "vue-material-design-icons/TextSearch.vue"

    import {KsId, KsIconButton, KsEditor, KsFilter as KSFilter, groupBy, deepMerge} from "@kestra-io/design-system"
    import type {FormInstance, FormItemRule} from "@kestra-io/design-system"
    import {routeQueryToQueryFilters} from "../../utils/queryFilters"
    import {date as formatDate} from "../../utils/filters"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import InheritedKVs from "./InheritedKVs.vue"
    import KeyUsages from "../usages/KeyUsages.vue"
    import KeyUsageCount from "../usages/KeyUsageCount.vue"
    import {formatKvValueForDisplay, hydrateKvValueForForm, kvValueSource, serializeKvValueForSave, type KvFormValue} from "./kvValue"
    import TimeSelect from "../executions/date-select/TimeSelect.vue"
    import NamespaceSelect from "../namespaces/components/NamespaceSelect.vue"
    import useRestoreUrl from "../../composables/useRestoreUrl"

    const {loadInit} = useRestoreUrl()

    import action from "../../models/action"
    import resource from "../../models/resource"

    import * as Utils from "../../utils/utils"
    import {useToast} from "../../utils/toast"
    import {storageKeys} from "../../utils/constants"
    import {usePageSize} from "../../composables/usePageSize"
    import {useKvFilter} from "../filter/configurations/kvFilter"
    import {latestRequest} from "../../utils/latestRequest"
    import {handledIf} from "../../utils/kestraHttp"

    import {dateUtils, dayjs, sortFromQuery, useTableColumns} from "@kestra-io/design-system"

    import {useAuthStore} from "override/stores/auth"
    import {useNamespacesStore} from "override/stores/namespaces"
    import {useApiStore} from "../../stores/api"
    import * as KvAPI from "@kestra-io/kestra-sdk/kv"
    import type {KvControllerKvDetail, KvEntry, KvType, ListAllKeysData, QueryFilter} from "@kestra-io/kestra-sdk"
    const dataTable = useTemplateRef("dataTable")
    const router = useRouter()
    const route = useRoute()
    const toast = useToast()

    const props = withDefaults(defineProps<{
        namespace?: string;
        paneView?: boolean;
        includeInherited?: boolean;
    }>(), {
        namespace: undefined,
        paneView: false,
        includeInherited: false,
    })

    const kvFilter = useKvFilter()

    const authStore = useAuthStore()
    const canListFlows = computed(() => !!authStore.user?.hasAnyActionOnAnyNamespace(resource.FLOW, action.LIST))
    const namespacesStore = useNamespacesStore()
    const apiStore = useApiStore()

    const editorBindings = useEditorBindings()

    const namespaceFilter = (namespace: string): QueryFilter[] =>
        [{field: "namespace", operation: "EQUALS", value: namespace}]

    const isRowSelectable = () => true

    const startLoad = latestRequest()

    const loadData = async ({page, size, sort}: {page: number; size: number; sort?: string}) => {
        if (!loadInit.value) return
        const isLatest = startLoad()
        const activeFilters = routeQueryToQueryFilters(route.query)
        const kvsResponse = await KvAPI.listAllKeys(loadQuery({
            size,
            page,
            sort: [sort ?? String(route.query.sort ?? "name:asc")],
            filters: [
                ...activeFilters,
                ...(props.namespace === undefined ? [] : namespaceFilter(props.namespace)),
            ],
        }))

        let allKvs = kvsResponse.results ?? []

        if (props.includeInherited && props.namespace) {
            const parentNamespaces = Utils.getParentNamespaces(props.namespace).slice(0, -1)

            for (const parentNs of parentNamespaces) {
                const parentKvsResponse = await KvAPI.listAllKeys(loadQuery({
                    filters: [...activeFilters, ...namespaceFilter(parentNs)],
                }))

                const parentKvs = parentKvsResponse?.results ?? []
                if (parentKvs.length > 0) {
                    const currentKeys = new Set(allKvs.map(kv => kv.key).filter((key): key is string => key !== undefined))
                    const newKvs = parentKvs.filter(
                        kv => kv.key !== undefined && !currentKeys.has(kv.key),
                    )
                    allKvs.push(...newKvs)
                }
            }
        }

        if (!isLatest()) return
        kvs.value = allKvs
        total.value = kvsResponse.total ?? 0
    }

    type KvQuery = NonNullable<ListAllKeysData["query"]>

    const loadQuery = (base: KvQuery): KvQuery => {
        const {page: _p, size: _s, sort: _so, ...rest} = route.query
        const nonFilterRest = Object.fromEntries(
            Object.entries(rest).filter(([key]) => !key.startsWith("filters[")),
        )
        return deepMerge(base, nonFilterRest)
    }

    const urlPage = computed(() => Number(route.query.page) || 1)
    const {pageSize: urlSize, rememberPageSize} = usePageSize(computed(() => route.query.size))

    const onPageChanged = ({page, size, replace}: {page: number; size: number; replace?: boolean}) => {
        rememberPageSize(size)
        router[replace ? "replace" : "push"]({query: {...route.query, page: String(page), size: String(size)}})
    }

    const defaultSort = sortFromQuery(route.query.sort, {prop: "key", order: "ascending"})

    const filterQueryKey = computed(() => {
        const {page: _p, size: _s, sort: _so, ...filters} = route.query
        return JSON.stringify(filters)
    })

    watch(filterQueryKey, () => {
        dataTable.value?.resetAndReload()
    })

    interface KvItem {
        namespace?: string;
        key?: string;
        type: KvType;
        value?: KvFormValue;
        ttl?: string;
        update?: boolean;
        description?: string;
        expirationDate?: string;
    }

    // The generated SDK types the detail value as an object map, but non-JSON types return a scalar.
    type KvDetail = Omit<KvControllerKvDetail, "value"> & {
        value?: string | number | boolean | Record<string, unknown> | unknown[] | null;
    }

    const kv = ref<KvItem>({
        namespace: props.namespace,
        key: undefined,
        type: "STRING",
        value: undefined,
        ttl: undefined,
        update: undefined,
        description: undefined,
    })

    const stringValue = computed({
        get: () => typeof kv.value.value === "string" ? kv.value.value : "",
        set: (value: string) => kv.value.value = value,
    })
    const numberValue = computed({
        get: () => typeof kv.value.value === "string" || typeof kv.value.value === "number" ? kv.value.value : undefined,
        set: (value: string | number | undefined) => kv.value.value = value,
    })
    const booleanValue = computed({
        get: () => kv.value.value === true,
        set: (value: boolean) => kv.value.value = value,
    })
    const durationValue = computed({
        get: () => typeof kv.value.value === "string" ? kv.value.value : undefined,
        set: (value: string | undefined) => kv.value.value = value,
    })

    const ttlTouched = ref(false)

    const kvBaseline = ref("")
    const isKvDirty = computed(() => JSON.stringify(kv.value) !== kvBaseline.value)

    const {t} = useI18n()

    const kvs = ref<KvEntry[] | undefined>(undefined)

    const storageKey = storageKeys.DISPLAY_KV_COLUMNS

    const TIMEZONE = dateUtils.currentTimezone()
    const convertToUserTimezone = (date: string | Date) => {
        return dayjs.utc(date).tz(TIMEZONE).toDate()
    }

    const optionalColumns = computed(() => {
        const columns = [
            {
                label: t("namespace"),
                prop: "namespace",
                default: true,
                description: t("filter.table_column.kv.namespace"),
            },
            {
                label: t("key"),
                prop: "key",
                default: true,
                description: t("filter.table_column.kv.key"),
            },
            {
                label: t("description"),
                prop: "description",
                default: true,
                description: t("filter.table_column.kv.description"),
            },
            {
                label: t("last modified"),
                prop: "updateDate",
                default: true,
                description: t("filter.table_column.kv.last modified"),
            },
            {
                label: t("expiration date"),
                prop: "expirationDate",
                default: true,
                description: t("filter.table_column.kv.expiration date"),
            },
        ]

        return columns.filter(col => {
            if (props.paneView && (col.prop === "namespace" || col.prop === "description" || col.prop === "expirationDate")) {
                return false
            }
            return true
        })
    })

    const {visibleColumns, orderedVisibleColumns, updateVisibleColumns} = useTableColumns({
        columns: optionalColumns.value,
        storageKey: storageKey,
    })

    const hasVisibleColumns = computed(() => orderedVisibleColumns.value.length > 0)

    const selection = computed(() => dataTable.value?.selection ?? [])
    // queryBulkAction: reserved for future bulk action support
    // const queryBulkAction = computed(() => dataTable.value?.queryBulkAction ?? false);
    const toggleAllUnselected = () => dataTable.value?.toggleAllUnselected()


    const kvModalTitle = computed(() => {
        return kv.value.update ? t("kv.update", {key: kv.value.key}) : t("kv.add")
    })

    const addKvDrawerVisible = computed({
        get() {
            return namespacesStore.addKvModalVisible
        },
        set(newValue: boolean) {
            namespacesStore.addKvModalVisible = newValue
        },
    })

    const rules = ref({
        key: [
            {required: true, trigger: "change"},
            {validator: kvKeyDuplicate, trigger: "blur"},
        ],
        value: [
            {required: true, trigger: "change"},
            {
                validator: (rule: FormItemRule, value: string, callback: (error?: Error) => void) => {
                    if (kv.value.type === "DURATION") {
                        durationValidator(rule, value, callback)
                    } else if (kv.value.type === "JSON") {
                        jsonValidator(rule, value, callback)
                    } else {
                        callback()
                    }
                },
                trigger: "change",
            },
        ],
        ttl: [
            {validator: durationValidator, trigger: "change"},
        ],
        description: [
            {
                validator: (_rule: FormItemRule, value: string | undefined, callback: (error?: Error) => void) => {
                    if ([...(value ?? "")].some(char => (char.codePointAt(0) ?? 0) > 0xff)) {
                        callback(new Error(t("kv.description_latin1")))
                    } else {
                        callback()
                    }
                },
                trigger: "change",
            },
        ],
    })

    function canUpdate(kvItem: KvEntry) {
        return kvItem.namespace !== undefined && authStore.user?.isAllowed(resource.KVSTORE, action.UPDATE, kvItem.namespace)
    }

    function canDelete(kvItem: KvEntry) {
        return kvItem.namespace !== undefined && authStore.user?.isAllowed(resource.KVSTORE, action.DELETE, kvItem.namespace)
    }

    function canRead(kvItem: KvEntry) {
        return kvItem.namespace !== undefined && authStore.user?.isAllowed(resource.KVSTORE, action.VIEW, kvItem.namespace)
    }

    function jsonValidator(_rule: FormItemRule, value: string, callback: (error?: Error) => void) {
        try {
            const parsed = JSON.parse(value)
            if (typeof parsed !== "object" || parsed === null) {
                callback(new Error("Invalid input: Expected a JSON object or array"))
            } else {
                callback()
            }
        } catch {
            callback(new Error("Invalid input: Expected a JSON formatted string"))
        }
    }

    function durationValidator(_rule: FormItemRule, value: string, callback: (error?: Error) => void) {
        if (value !== undefined && !value.match(/^P(?=[^T]|T.)(?:\d*D)?(?:T(?=.)(?:\d*H)?(?:\d*M)?(?:\d*S)?)?$/)) {
            callback(new Error(t("invalid duration")))
        } else {
            callback()
        }
    }

    const total = ref(0)

    /** The table only holds the current page, so a key missing from it is looked up on the server before a create overwrites it. */
    function kvKeyDuplicate(_rule: FormItemRule, value: string, callback: (error?: Error) => void) {
        const namespace = kv.value.namespace
        if (kv.value.update !== undefined || !value || !namespace) {
            return callback()
        }
        if (kvs.value?.some(r => r.namespace === namespace && r.key === value)) {
            return callback(new Error(t("kv.duplicate")))
        }
        namespacesStore.kv({namespace, key: value})
            .then(() => callback(new Error(t("kv.duplicate"))))
            .catch((e: unknown) => {
                handledIf(e, [403, 404])
                callback()
            })
    }

    async function updateKvModal(entry: KvEntry) {
        if (entry.namespace === undefined || entry.key === undefined) return
        kv.value.namespace = entry.namespace
        kv.value.key = entry.key
        const body = await namespacesStore.kvBody({namespace: entry.namespace, key: entry.key})
        const {type, value}: KvDetail = JSON.parse(body)
        kv.value.type = type ?? "STRING"
        // Force the type reset before setting the value
        await nextTick()
        const source = type === "JSON" || type === "NUMBER" ? kvValueSource(body) : undefined
        kv.value.value = source ?? hydrateKvValueForForm(kv.value.type, value, localStorage.getItem(storageKeys.TIMEZONE_STORAGE_KEY) ?? undefined)
        kv.value.update = true
        kv.value.description = entry.description ?? undefined
        kv.value.expirationDate = entry.expirationDate ?? undefined
        kv.value.ttl = entry.expirationDate ? remainingTtl(entry.expirationDate) : undefined
        ttlTouched.value = false

        addKvDrawerVisible.value = true
    }

    function remainingTtl(expirationDate: string): string | undefined {
        const expiration = dayjs(expirationDate)
        const now = dayjs()

        if (!expiration.isValid() || !expiration.isAfter(now)) {
            return undefined
        }

        const seconds = Math.round(expiration.diff(now) / 1000)
        const time = dayjs.duration((seconds % 86_400) * 1000)

        return dayjs.duration({
            days: Math.floor(seconds / 86_400),
            hours: time.hours(),
            minutes: time.minutes(),
            seconds: time.seconds(),
        }).toISOString()
    }

    const currentExpiration = computed(() => {
        if (!kv.value.update || !kv.value.expirationDate) {
            return undefined
        }

        const expiration = dayjs(kv.value.expirationDate)

        return expiration.isValid() && expiration.isAfter(dayjs()) ? formatDate(kv.value.expirationDate) : undefined
    })

    const viewKvDrawerVisible = ref(false)
    const viewKv = ref<{namespace?: string; key?: string; type?: KvType; value?: string; description?: string}>({})

    async function viewKvModal(entry: KvEntry) {
        if (entry.namespace === undefined || entry.key === undefined) return
        const {type, value}: KvDetail = await namespacesStore.kv({namespace: entry.namespace, key: entry.key})
        const userTimezone = dateUtils.currentTimezone()
        viewKv.value = {
            namespace: entry.namespace,
            key: entry.key,
            type: type ?? "STRING",
            value: formatKvValueForDisplay(type ?? "STRING", value, userTimezone),
            description: entry.description ?? undefined,
        }
        viewKvDrawerVisible.value = true
    }

    async function copyKey(key: string) {
        await Utils.copy(`{{ kv('${key}') }}`)
        toast.success(t("copied"))
    }

    function removeKv(namespace: string, key: string) {
        toast.confirm(t("delete confirm", {name: key}), async () => {
            return namespacesStore
                .deleteKv({namespace, key: key})
                .then(() => {
                    toast.deleted(key)
                    dataTable.value?.reload()
                })
        })
    }

    function removeKvs() {
        const groupedByNamespace = groupBy(selection.value, (item) => item.namespace ?? "")
        const withDeletePermissionGroupedKvs = Object.fromEntries(Object.entries(groupedByNamespace).filter(([namespace]) => authStore.user?.isAllowed(resource.KVSTORE, action.DELETE, namespace)))
        const withDeletePermissionNamespaces = Object.keys(withDeletePermissionGroupedKvs)
        const withoutDeletePermissionNamespaces = Object.keys(groupedByNamespace).filter(n => !withDeletePermissionNamespaces.includes(n))
        toast.confirm(
            t("kv.delete multiple.confirm", {name: Object.values(withDeletePermissionGroupedKvs).reduce((count, group) => count + group.length, 0)}) +
                (withoutDeletePermissionNamespaces.length === 0 ? "" : "\n" + t("kv.delete multiple.warning", {namespaces: withoutDeletePermissionNamespaces.join(", ")})),
            async () => {
                Object.entries(withDeletePermissionGroupedKvs).forEach(([namespace, group]) => {
                    namespacesStore
                        .deleteKvs({namespace, request: {keys: group.flatMap(item => item.key ? [item.key] : [])}})
                        .then(() => {
                            toast.success(t("kv.delete multiple.deleted", {count: group.length, namespace}), t("deleted"))
                            toggleAllUnselected()
                            dataTable.value?.reload()
                        })
                })
            })
    }

    function saveKv(form: FormInstance | undefined) {
        if (!form) return

        form.validate((valid: boolean) => {
            if (!valid) {
                return
            }

            const type = kv.value.type
            const value = serializeKvValueForSave(type, kv.value.value)

            const contentType =  "text/plain"

            const namespace = kv.value.namespace!
            const key = kv.value.key!
            const description = kv.value.description || ""
            // An untouched TTL is recomputed from the stored expiration at save time, so that
            // saving other fields keeps the expiration instead of shifting it by the drawer-open time.
            const preservedTtl = kv.value.update && !ttlTouched.value && kv.value.expirationDate
                ? remainingTtl(kv.value.expirationDate)
                : undefined
            const ttl = preservedTtl ?? kv.value.ttl

            const payload: Parameters<typeof namespacesStore.createKv>[0] = {
                namespace,
                key,
                value,
                contentType,
                description,
                ...(ttl ? {ttl} : {}),
            }

            // update flag is set by updateKvModal(); setKeyValue() is an upsert and can't tell them apart.
            const wasUpdate = kv.value.update === true

            return namespacesStore
                .createKv(payload)
                .then(() => {
                    apiStore.posthogEvents({
                        type: wasUpdate ? "SECRET_UPDATED" : "SECRET_CREATED",
                        secret_type: "kv",
                        namespace,
                        value_type: type,
                        has_ttl: Boolean(ttl),
                    })

                    toast.saved(key)
                    addKvDrawerVisible.value = false
                    dataTable.value?.reload()
                })
        })
    }

    function resetKv() {
        kv.value = {
            namespace: props.namespace,
            type: "STRING",
        }
    }

    function onTtlChange(value: {timeRange: string | undefined}) {
        if (value.timeRange !== kv.value.ttl) {
            ttlTouched.value = true
        }
        kv.value.ttl = value.timeRange
    }

    watch(addKvDrawerVisible, (newValue) => {
        if (newValue) {
            nextTick(() => {
                kvBaseline.value = JSON.stringify(kv.value)
            })
        } else {
            resetKv()
        }
    })

    const formRef = ref<FormInstance>()

    watch(() => kv.value.type, (newType) => {
        formRef.value?.clearValidate("value")
        if (newType === "BOOLEAN") kv.value.value = false
    })

    defineExpose({
        updateVisibleColumns,
    })
</script>

<style scoped>
    .expiration-hint {
        display: block;
        margin-top: var(--ks-spacing-1);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }
</style>
