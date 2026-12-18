<template>
    <div class="secrets-table">
        <KsDataTable
            data-test="secrets-table-secret-is-read-only-table"
            ref="dataTable"
            :loadData="loadData"
            :data="secrets"
            :total="total"
            :currentPage="urlPage"
            :pageSize="urlSize"
            :defaultSort="defaultSort"
            :selectable="false"
            @page-changed="onPageChanged"
            @sort-change="({prop, order}: {prop: string | null; order: string | null}) => router.push({query: {...route.query, sort: `${prop}:${order === 'ascending' ? 'asc' : 'desc'}`}})"
            :no-data-text="$t('no_results.secrets')"
            :fitHeight="!paneView && !keyOnly"
            :rowKey="(row: NamespaceSecret) => `${row.namespace}-${row.key}`"
        >
            <template v-if="$slots.empty && showEmptyState" #empty>
                <slot name="empty" />
            </template>

            <template #top v-if="!paneView">
                <KSFilter
                    :configuration="secretsFilter"
                    :tableOptions="{
                        chart: {shown: false},
                        refresh: {shown: true, callback: () => dataTable?.reload()}
                    }"
                    :prefix="'secrets'"
                    :buttons="{savedFilters: {shown: !namespace}}"
                    :properties="{
                        shown: true,
                        columns: optionalColumns,
                        displayColumns,
                        storageKey: storageKey
                    }"
                    @update-properties="updateDisplayColumns"
                />
            </template>

            <KsTableColumn
                prop="key"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="keyOnly ? $t('secret.names') : $t('key')"
            >
                <template #default="scope">
                    <KsId v-if="scope.row?.key !== undefined" :value="scope.row.key" :shrink="false" @click="viewSecret = scope.row as NamespaceSecret" />
                </template>
            </KsTableColumn>

            <KsTableColumn v-if="!paneView" columnKey="usedBy" :label="$t('key_usages.title')">
                <template #default="scope">
                    <KeyUsageCount
                        v-if="scope.row?.key !== undefined"
                        :target="{kind: 'secret', namespace: keyOnly ? undefined : scope.row.namespace, key: scope.row.key}"
                        @open="viewSecret = scope.row as NamespaceSecret"
                    />
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-for="col in visibleColumns"
                :key="col.prop"
                :prop="col.prop"
                :label="col.label"
                :sortable="col.prop === 'namespace' ? 'custom' : false"
                :sortOrders="col.prop === 'namespace' ? ['ascending', 'descending'] : []"
            >
                <template #default="scope">
                    <template v-if="col.prop === 'namespace'">
                        <KsEntityLink
                            data-test="secrets-table-namespaces-update-entity-link"
                            v-if="scope.row?.namespace"
                            entity="namespace"
                            :value="scope.row.namespace"
                            :to="{name: 'namespaces/update', params: {id: scope.row.namespace}}"
                        />
                    </template>
                    <template v-else-if="col.prop === 'description'">
                        {{ scope.row?.description }}
                    </template>
                    <template v-else-if="col.prop === 'tags'">
                        <Labels v-if="scope.row?.tags !== undefined" :labels="scope.row.tags" readOnly class="no-pointer-events" />
                    </template>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="locked" className="row-action">
                <template #default="scope">
                    <KsTooltip
                        v-if="scope.row?.namespace !== undefined && areNamespaceSecretsReadOnly"
                    >
                        <template #content>
                            <span>{{ $t("secret.isReadOnly") }}</span>
                        </template>
                        <KsIcon class="lock-icon">
                            <Lock />
                        </KsIcon>
                    </KsTooltip>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="copy" className="row-action">
                <template #default="scope">
                    <KsIconButton
                        data-test="secrets-table-copy-key"
                        :tooltip="$t('copy_pebble_expression')"
                        placement="left"
                        @click="copyKey(scope.row?.key)"
                    >
                        <ContentCopy />
                    </KsIconButton>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-if="!keyOnly && !paneView"
                columnKey="update"
                className="row-action"
            >
                <template #default="scope">
                    <KsIconButton
                        data-test="secrets-table-update-secret-modal"
                        v-if="canUpdate(scope.row as NamespaceSecret & {namespace?: string})"
                        :tooltip="$t('update')"
                        placement="left"
                        @click="updateSecretModal(scope.row as NamespaceSecret)"
                    >
                        <Pencil />
                    </KsIconButton>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-if="!keyOnly && !paneView"
                columnKey="delete"
                className="row-action"
            >
                <template #default="scope">
                    <KsIconButton
                        data-test="secrets-table-remove-listed-secret"
                        v-if="canDelete(scope.row as NamespaceSecret & {namespace?: string})"
                        :tooltip="$t('delete')"
                        placement="left"
                        @click="removeListedSecret(scope.row as NamespaceSecret)"
                    >
                        <Delete />
                    </KsIconButton>
                </template>
            </KsTableColumn>
        </KsDataTable>

        <KsDrawer
            v-if="viewSecret"
            :modelValue="true"
            @update:modelValue="viewSecret = undefined"
        >
            <template #header>
                <span class="secret-drawer__title" data-test="secret-drawer-title">
                    <KsId :value="viewSecret.key" :shrink="false" />
                    <KsTag v-if="viewSecret.namespace" size="small">{{ viewSecret.namespace }}</KsTag>
                </span>
            </template>
            <div class="secret-drawer">
                <div class="secret-drawer__field">
                    <KsText tag="p" size="small" class="secret-drawer__label">{{ $t("value") }}</KsText>
                    <div class="secret-drawer__box">
                        <KsText type="secondary" size="small" class="secret-drawer__hidden">
                            <Lock />
                            {{ $t("secret.value_hidden") }}
                        </KsText>
                    </div>
                </div>
                <div class="secret-drawer__field">
                    <KsText tag="p" size="small" class="secret-drawer__label">{{ $t("secret.pebble_expression") }}</KsText>
                    <div class="secret-drawer__box">
                        <code class="secret-drawer__expression">{{ secretExpression(viewSecret.key) }}</code>
                        <KsIconButton :tooltip="$t('copy_pebble_expression')" placement="left" @click="copyKey(viewSecret.key)">
                            <ContentCopy />
                        </KsIconButton>
                    </div>
                </div>
                <KeyUsages compact :target="{kind: 'secret', namespace: keyOnly ? undefined : viewSecret.namespace, key: viewSecret.key}" />
            </div>
        </KsDrawer>

        <KsDialog
            data-test="secrets-table-edit-dialog"
            v-if="addSecretDrawerVisible"
            v-model="addSecretDrawerVisible"
            :title="secretModalTitle"
            :dirty="isSecretDirty"
            formLayout
            scrollable
        >
            <KsForm labelPosition="left" :model="secret" :rules="rules" ref="form">
                <KsFormItem
                    data-test="secrets-table-namespace-field"
                    v-if="namespace === undefined"
                    :label="$t('namespace')"
                    prop="namespace"
                    required
                    inline
                    class="field-item"
                >
                    <NamespaceSelect
                        v-model="secret.namespace"
                        :readOnly="secret.update"
                    />
                </KsFormItem>
                <KsFormItem data-test="secrets-table-key-field" :label="$t('secret.key')" prop="key" required inline class="field-item">
                    <KsInput data-test="secrets-table-key-input" v-model="secret.key" :disabled="secret.update" :placeholder="$t('secret.keyPlaceholder')" required />
                </KsFormItem>
                <KsFormItem data-test="secrets-table-secret-name-field" v-if="!secret.update" :label="$t('secret.name')" prop="value" required inline class="field-item">
                    <KsPassword data-test="secrets-table-secret-value-placeholder-password" v-model="secret.value" :placeholder="$t('secret.valuePlaceholder')" />
                </KsFormItem>
                <KsFormItem data-test="secrets-table-field-item-field" v-if="secret.update" :label="$t('secret.name')" prop="value" inline class="field-item">
                    <div class="secret-value-control">
                        <KsPassword
                            data-test="secrets-table-secret-password"
                            v-model="secret.value"
                            :placeholder="$t('secret.valuePlaceholder')"
                            :disabled="!secret.updateValue"
                        />
                        <KsSwitch
                            data-test="secrets-table-update-value-switch"
                            inlinePrompt
                            v-model="secret.updateValue"
                        />
                    </div>
                </KsFormItem>
                <KsFormItem data-test="secrets-table-description-field" :label="$t('secret.description')" prop="description" labelPosition="top">
                    <KsInput
                        data-test="secrets-table-description-input"
                        v-model="secret.description"
                        :placeholder="$t('secret.descriptionPlaceholder')"
                        type="textarea"
                        :rows="2"
                        resize="vertical"
                    />
                </KsFormItem>
                <KsFormItem data-test="secrets-table-tags-field" prop="tags" labelPosition="top" class="secret-tags-item" wideLabel>
                    <template #label>
                        <div class="secret-tags-label">
                            <span>{{ $t('secret.tags') }}</span>
                            <KsButton data-test="secrets-table-add-secret-tag" :icon="Plus" @click="addSecretTag" type="default" size="small">
                                {{ $t('secret.addTag') }}
                            </KsButton>
                        </div>
                    </template>
                    <div class="secret-tag-row" v-for="(tag, index) in secret.tags" :key="rowKey(tag)">
                        <KsInput data-test="secrets-table-tag-key-input" class="tag-key" required v-model="tag.key" :placeholder="$t('key')" />
                        <KsInput data-test="secrets-table-tag-input" class="tag-value" required v-model="tag.value" :placeholder="$t('value')" />
                        <KsButton data-test="secrets-table-remove-secret-tag" :aria-label="$t('delete')" :icon="Delete" @click="removeSecretTag(index)" />
                    </div>
                </KsFormItem>
            </KsForm>

            <template #footer>
                <KsButton data-test="secrets-table-cancel" @click="addSecretDrawerVisible = false">
                    {{ $t('cancel') }}
                </KsButton>
                <KsButton data-test="secrets-table-save-secret" :icon="ContentSave" @click="saveSecret(form)" type="primary">
                    {{ $t('save') }}
                </KsButton>
            </template>
        </KsDialog>
    </div>
</template>

<script setup lang="ts">
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import type {FormInstance} from "@kestra-io/design-system"
    import {ref, computed, watch, nextTick, useTemplateRef} from "vue"

    import Lock from "vue-material-design-icons/Lock.vue"
    import Plus from "vue-material-design-icons/Plus.vue"
    import Delete from "vue-material-design-icons/Delete.vue"
    import ContentCopy from "vue-material-design-icons/ContentCopy.vue"
    import ContentSave from "vue-material-design-icons/ContentSave.vue"
    import Pencil from "vue-material-design-icons/Pencil.vue"

    import {KsId, KsIconButton, KsPassword, rowKey, deepMerge} from "@kestra-io/design-system"
    import Labels from "../layout/Labels.vue"
    import KeyUsages from "../usages/KeyUsages.vue"
    import KeyUsageCount from "../usages/KeyUsageCount.vue"
    import {KsFilter as KSFilter} from "@kestra-io/design-system"
    import {routeQueryToQueryFilters} from "../../utils/queryFilters"
    import NamespaceSelect from "../namespaces/components/NamespaceSelect.vue"

    import action from "../../models/action"
    import resource from "../../models/resource"
    import * as Utils from "../../utils/utils"
    import {useToast} from "../../utils/toast"
    import {storageKeys} from "../../utils/constants"
    import {usePageSize} from "../../composables/usePageSize"
    import * as SecretsAPI from "@kestra-io/kestra-sdk/secrets"
    import type {ListSecretsData} from "@kestra-io/kestra-sdk"
    import {useAuthStore} from "override/stores/auth"
    import {useNamespacesStore} from "override/stores/namespaces"
    import {useApiStore} from "../../stores/api"
    import {useSecretsFilter} from "../filter/configurations/secretsFilter"
    import {latestRequest} from "../../utils/latestRequest"
    import {handledIf} from "../../utils/kestraHttp"
    import {sortFromQuery, useTableColumns} from "@kestra-io/design-system"

    const secretsFilter = useSecretsFilter()

    interface SecretForm {
        value: string;
        namespace?: string;
        key?: string;
        description?: string;
        update?: boolean;
        updateValue?: boolean;
        tags: {key?: string; value?: string}[];
    }

    interface NamespaceSecret {
        key: string;
        namespace?: string;
        description?: string;
        tags?: {key?: string; value?: string}[];
    }

    const props = withDefaults(defineProps<{
        addSecretModalVisible?: boolean;
        namespace?: string;
        filterable?: boolean;
        keyOnly?: boolean;
        paneView?: boolean;
        namespaceColumn?: boolean;
        includeInherited?: boolean;
    }>(), {
        addSecretModalVisible: false,
        namespace: undefined,
        filterable: true,
        keyOnly: false,
        paneView: false,
        namespaceColumn: undefined,
        includeInherited: false,
    })

    const emit = defineEmits<{
        "update:addSecretModalVisible": [value: boolean];
        "update:isSecretReadOnly": [value: boolean];
        hasData: [value: boolean];
    }>()

    defineSlots<{empty?: () => unknown}>()

    const {t} = useI18n()
    const toast = useToast()
    const route = useRoute()
    const router = useRouter()
    const authStore = useAuthStore()
    const namespacesStore = useNamespacesStore()
    const apiStore = useApiStore()

    const form = ref<FormInstance>()

    const total = ref(0)
    const hasData = ref<boolean>()
    const areNamespaceSecretsReadOnly = ref(false)
    const secrets = ref<(NamespaceSecret & {namespace?: string})[]>()

    const viewSecret = ref<NamespaceSecret>()

    const secret = ref<SecretForm>({
        namespace: props.namespace,
        key: undefined,
        value: "",
        description: undefined,
        tags: [{key: undefined, value: undefined}],
        update: undefined,
        updateValue: undefined,
    })

    const secretBaseline = ref("")
    const isSecretDirty = computed(() => JSON.stringify(secret.value) !== secretBaseline.value)

    const hasNamespaceColumn = props.namespace === undefined || props.namespaceColumn

    const storageKey = hasNamespaceColumn
        ? storageKeys.DISPLAY_SECRETS_COLUMNS
        : storageKeys.DISPLAY_NAMESPACE_SECRETS_COLUMNS

    const optionalColumns = computed(() => {
        const columns = [
            {
                label: t("namespace"),
                prop: "namespace",
                default: true,
                description: t("filter.table_column.secrets.namespace"),
            },
            {
                label: t("description"),
                prop: "description",
                default: true,
                description: t("filter.table_column.secrets.description"),
            },
            {
                label: t("tags"),
                prop: "tags",
                default: true,
                description: t("filter.table_column.secrets.tags"),
            },
        ]

        return columns.filter(col => {
            if (col.prop === "namespace" && !hasNamespaceColumn) return false
            if (col.prop === "description" && props.keyOnly) return false
            if (col.prop === "tags" && (props.keyOnly || props.paneView)) return false
            return true
        })
    })

    const {visibleColumns: displayColumns, updateVisibleColumns: updateDisplayColumns} = useTableColumns({
        columns: optionalColumns.value,
        storageKey: storageKey,
    })

    const visibleColumns = computed(() =>
        displayColumns.value
            ?.map(prop => optionalColumns.value?.find(c => c.prop === prop))
            ?.filter(column => column !== undefined),
    )

    const secretModalTitle = computed(() => {
        return secret.value?.update
            ? t("secret.update", {name: secret.value?.key})
            : t("secret.add")
    })

    const addSecretDrawerVisible = computed({
        get() {
            return props.addSecretModalVisible
        },
        set(newValue: boolean) {
            emit("update:addSecretModalVisible", newValue)
        },
    })

    const checkSecretValue = (_rule: unknown, _value: unknown, callback: (error?: Error) => void) => {
        if (secret.value?.updateValue && (secret.value.value === undefined || secret.value.value.length === 0)) {
            callback(new Error("Value must not be empty."))
        } else {
            callback()
        }
    }

    const checkSecretTags = (_rule: unknown, _value: unknown, callback: (error?: Error) => void) => {
        const keys = secret.value?.tags?.map((it) => it.key)

        if (secret.value?.tags?.length === 1) {
            if (secret.value?.tags?.[0]?.key === undefined && secret.value?.tags?.[0]?.value === undefined) {
                callback()
                return
            }
        }

        const nullKeys = keys?.filter(item => item === undefined)
        const duplicateKeys = keys?.filter((item, index) => keys.indexOf(item) !== index)

        if (nullKeys?.length > 0) {
            callback(new Error("Tag key must not be empty."))
        } else if (duplicateKeys?.length > 0) {
            callback(new Error("Duplicate tags for keys: " + Array.from(new Set(duplicateKeys))))
        } else {
            callback()
        }
    }

    /** The table only holds the current page, so the key is looked up on the server before a create overwrites it. */
    const checkSecretKeyDuplicate = async (_rule: unknown, value: string | undefined, callback: (error?: Error) => void) => {
        const namespace = secret.value.namespace
        if (secret.value.update || !value || !namespace) {
            return callback()
        }
        const size = 1000
        try {
            for (let page = 1; ; page++) {
                const {results = [], total = 0} = await SecretsAPI.listSecrets({
                    filters: [...namespaceFilter(namespace), {field: "q", operation: "EQUALS", value}],
                    page,
                    size,
                })
                if (results.some(s => s.key === value)) {
                    return callback(new Error(t("secret.duplicate")))
                }
                if (results.length === 0 || page * size >= total) {
                    return callback()
                }
            }
        } catch (e: unknown) {
            handledIf(e, [403, 404])
            callback()
        }
    }

    const rules = {
        key: [
            {required: true, trigger: "change"},
            {validator: checkSecretKeyDuplicate, trigger: "blur"},
        ],
        value: [
            {
                validator: checkSecretValue,
                trigger: ["blur"],
                required: false,
            },
        ],
        secret: [
            {required: true, trigger: "change"},
        ],
        tags: [
            {
                validator: checkSecretTags,
                trigger: ["blur"],
                required: false,
            },
        ],
    }

    const canUpdate = (item: NamespaceSecret & {namespace?: string}) => {
        return item?.namespace !== undefined &&
            authStore.user?.isAllowed(resource.SECRET, action.UPDATE, item.namespace) &&
            !areNamespaceSecretsReadOnly.value
    }

    const canDelete = (item: NamespaceSecret & {namespace?: string}) => {
        return item?.namespace !== undefined &&
            authStore.user?.isAllowed(resource.SECRET, action.DELETE, item.namespace) &&
            !areNamespaceSecretsReadOnly.value
    }

    const dataTable = useTemplateRef("dataTable")

    type SecretsQuery = NonNullable<ListSecretsData["query"]>

    const loadQuery = (base: SecretsQuery): SecretsQuery => {
        const {page: _p, size: _s, sort: _so, ...rest} = route.query
        const nonFilterRest = Object.fromEntries(
            Object.entries(rest).filter(([key]) => !key.startsWith("filters[")),
        )
        return deepMerge(base, nonFilterRest)
    }

    const namespaceFilter = (namespace: string) =>
        [{field: "namespace" as const, operation: "EQUALS" as const, value: namespace}]

    const startLoad = latestRequest()

    const loadData = async ({page, size, sort}: {page: number; size: number; sort?: string}) => {
        const isLatest = startLoad()
        const activeFilters = routeQueryToQueryFilters(route.query)
        const secretsResponse = await SecretsAPI.listSecrets(loadQuery({
            size,
            page,
            sort: [sort ?? String(route.query.sort ?? "key:asc")],
            filters: [
                ...activeFilters,
                ...(props.namespace === undefined ? [] : namespaceFilter(props.namespace)),
            ],
        }))

        if (!isLatest()) return
        emit("update:isSecretReadOnly", secretsResponse.readOnly ?? false)

        let allSecrets = secretsResponse.results ?? []

        if (props.includeInherited && props.namespace) {
            const parentNamespaces = Utils.getParentNamespaces(props.namespace).slice(0, -1)

            for (const parentNs of parentNamespaces) {
                const parentSecretsResponse = await SecretsAPI.listSecrets(loadQuery({
                    filters: [...activeFilters, ...namespaceFilter(parentNs)],
                }))

                const parentSecrets = parentSecretsResponse?.results ?? []
                if (parentSecrets.length > 0) {
                    const currentKeys = new Set(allSecrets.map(s => s?.key).filter(Boolean))
                    const newSecrets = parentSecrets.filter(
                        s => s?.key && !currentKeys.has(s.key),
                    )
                    allSecrets.push(...newSecrets)
                }
            }
        }

        if (!isLatest()) return
        hasData.value = (allSecrets.length ?? 0) !== 0
        areNamespaceSecretsReadOnly.value = secretsResponse.readOnly ?? false
        secrets.value = allSecrets
        total.value = secretsResponse.total ?? 0
        loadedFilterKey.value = filterQueryKey.value
    }

    const urlPage = computed(() => Number(route.query.page) || 1)
    const defaultSort = sortFromQuery(route.query.sort, {prop: "key", order: "ascending"})
    const {pageSize: urlSize, rememberPageSize} = usePageSize(computed(() => route.query.size))

    const onPageChanged = ({page, size, replace}: {page: number; size: number; replace?: boolean}) => {
        rememberPageSize(size)
        router[replace ? "replace" : "push"]({query: {...route.query, page: String(page), size: String(size)}})
    }

    const filterQueryKey = computed(() => {
        const {page: _p, size: _s, sort: _so, ...filters} = route.query
        return JSON.stringify(filters)
    })

    const hasActiveFilters = computed(() => routeQueryToQueryFilters(route.query).length > 0)

    // The filter query the rows on screen were loaded for; until it catches up, `total` still answers
    // for the previous one.
    const loadedFilterKey = ref<string>()

    // Judged on the total rather than the loaded page: a page past the end of a shrunken list is
    // empty without the list being empty.
    const showEmptyState = computed(() =>
        loadedFilterKey.value === filterQueryKey.value &&
        total.value === 0 &&
        !hasActiveFilters.value,
    )

    watch(filterQueryKey, () => {
        dataTable.value?.resetAndReload()
    })

    const updateSecretModal = (secretData: NamespaceSecret) => {
        secret.value.namespace = secretData?.namespace
        secret.value.key = secretData?.key
        secret.value.description = secretData?.description
        secret.value.tags = secretData?.tags?.map(x => ({...x})) ?? [{key: undefined, value: undefined}]
        secret.value.update = true
        secret.value.updateValue = false
        addSecretDrawerVisible.value = true
    }

    const addSecretTag = () => {
        secret.value?.tags?.push({key: "", value: ""})
    }

    const removeSecretTag = (index: number) => {
        secret.value?.tags?.splice(index, 1)
    }

    const secretExpression = (key: string) => `{{ secret('${key}') }}`

    const copyKey = async (key: string) => {
        await Utils.copy(secretExpression(key))
        toast.success(t("copied"))
    }

    const removeSecret = ({key, namespace}: {key: string; namespace: string}) => {
        toast.confirm(t("delete confirm", {name: key}), () => {
            return namespacesStore
                .deleteSecrets({namespace, key})
                .then(() => {
                    toast.deleted(key)
                })
                .then(() => dataTable.value?.reload())
        })
    }

    const removeListedSecret = (row: NamespaceSecret) => {
        if (!row.namespace) return
        removeSecret({key: row.key, namespace: row.namespace})
    }

    const isSecretValueUpdated = () => {
        return !secret.value?.update || secret.value?.updateValue
    }

    const saveSecret = (formRef: FormInstance | undefined) => {
        if (!formRef) return

        formRef.validate((valid: boolean) => {
            if (!valid) {
                return
            }

            const key = secret.value.key
            if (!key) return

            const description = secret.value.description
            const tags = secret.value.tags
                .filter((tag): tag is {key: string; value?: string} => tag.key !== undefined)
                .map(tag => ({key: tag.key, value: tag.value ?? ""}))

            // Snapshot before the request: resetForm() swaps secret.value out when the drawer closes,
            // and the .then() would then read the flag off a different object.
            const wasUpdate = secret.value.update === true
            const namespace = secret.value.namespace as string

            const request = isSecretValueUpdated()
                ? namespacesStore.createSecrets({namespace, secret: {key, value: secret.value.value, description, tags}})
                : namespacesStore.patchSecret({namespace, secret: {key, description, tags}})

            request
                .then(() => {
                    apiStore.posthogEvents({
                        type: wasUpdate ? "SECRET_UPDATED" : "SECRET_CREATED",
                        secret_type: "secret",
                        namespace,
                        has_tags: tags.length > 0,
                    })

                    secret.value!.update = true
                    toast.saved(secret.value?.key || "")
                    addSecretDrawerVisible.value = false
                    resetForm()
                    dataTable.value?.reload()
                })
        })
    }

    const resetForm = () => {
        secret.value = {
            namespace: props.namespace,
            key: undefined,
            value: "",
            description: undefined,
            tags: [{key: undefined, value: undefined}],
            update: undefined,
            updateValue: undefined,
        }
    }

    watch(() => props.addSecretModalVisible, (newValue) => {
        if (newValue) {
            nextTick(() => {
                secretBaseline.value = JSON.stringify(secret.value)
            })
        } else {
            resetForm()
        }
    })

    watch(hasData, (newValue, oldValue) => {
        if (oldValue !== newValue) {
            emit("hasData", newValue!)
        }
    })
</script>
<style scoped>
    .secrets-table {
        display: flex;
        flex-direction: column;
        min-height: 0;
    }

    .secret-tag-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        margin-bottom: var(--ks-spacing-2);

        .tag-key {
            flex: 2;
        }

        .tag-value {
            flex: 3;
        }
    }

    .no-pointer-events {
        pointer-events: none;
    }

    .field-item {
        --ks-form-item-content-width: 260px;
    }

    .secret-value-control {
        width: 100%;
        display: flex;
        flex-direction: column;
        align-items: flex-start;
        gap: var(--ks-spacing-2);
    }

    .secret-value-control > :first-child {
        width: 100%;
    }

    .secret-tags-label {
        display: flex;
        align-items: center;
        justify-content: space-between;
        width: 100%;
    }

    .secret-drawer__title {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        min-width: 0;
    }

    .secret-drawer {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-5);
    }

    .secret-drawer__field {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-2);
    }

    .secret-drawer > .key-usages {
        margin-top: 0;
    }

    .secret-drawer__label {
        align-self: flex-start;
        margin: 0;
        font-weight: var(--ks-font-weight-semibold);
    }

    .secret-drawer__box {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-2);
        min-height: 2.5rem;
        padding: var(--ks-spacing-1) var(--ks-spacing-1) var(--ks-spacing-1) var(--ks-spacing-3);
        background-color: var(--ks-bg-input);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
    }

    .secret-drawer__hidden {
        display: inline-flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .secret-drawer__expression {
        min-width: 0;
        overflow-wrap: anywhere;
        font-family: var(--ks-font-family-mono);
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-primary);
    }

    .lock-icon {
        display: flex;
        justify-content: center;
    }
</style>
