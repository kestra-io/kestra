<template>
    <div class="triggers-manage">
        <KsDataTable
            data-test="triggers-manage-enable-table"
            ref="dataTable"
            :loadData="loadData"
            :data="triggersMerged"
            :total="total"
            :currentPage="urlPage"
            :pageSize="urlSize"
            :defaultSort="defaultSort"
            fitHeight
            :selectable="canCheck"
            :selectionMapper="selectionMapper"
            :expandableRow="(row: TriggerRow) => hasLogsContent(row) || !!row.backfill"
            :rowKey="(row: TriggerRow) => `${row.namespace}-${row.flowId}-${row.triggerId}`"
            :forceExpandedRowKeys="expandedRowKeys"
            :no-data-text="$t('no_results.triggers')"
            @page-changed="onPageChanged"
            @sort-change="({prop, order}: {prop: string | null; order: string | null}) => router.push({query: {...route.query, sort: `${prop}:${order === 'descending' ? 'desc' : 'asc'}`}})"
        >
            <template #navbar>
                <KsFilter
                    :prefix="'triggers'"
                    :configuration="triggerFilter"
                    @update-properties="updateDisplayColumns"
                    :tableOptions="{
                        chart: {shown: false},
                        refresh: {shown: true, callback: refresh}
                    }"
                    :properties="{
                        displayColumns,
                        shown: true,
                        columns: optionalColumns,
                        storageKey
                    }"
                    :defaultScope="false"
                    :defaultTimeRange="false"
                />
            </template>

            <template #bulk-actions>
                <KsButton data-test="triggers-manage-set-disabled-triggers" @click="setDisabledTriggers(false)">
                    {{ $t("enable") }}
                </KsButton>
                <KsButton data-test="triggers-manage-disable" @click="setDisabledTriggers(true)">
                    {{ $t("disable") }}
                </KsButton>
                <KsButton data-test="triggers-manage-unlock-triggers" @click="unlockTriggers()">
                    {{ $t("unlock") }}
                </KsButton>
                <KsButton data-test="triggers-manage-pause-backfills" @click="pauseBackfills()">
                    {{ $t("pause backfills") }}
                </KsButton>
                <KsButton data-test="triggers-manage-unpause-backfills" @click="unpauseBackfills()">
                    {{ $t("continue backfills") }}
                </KsButton>
                <KsButton data-test="triggers-manage-delete-backfills" @click="deleteBackfills()">
                    {{ $t("delete backfills") }}
                </KsButton>
                <KsButton data-test="triggers-manage-delete-triggers" @click="deleteTriggers()">
                    {{ $t("delete triggers") }}
                </KsButton>
            </template>

            <KsTableColumn type="expand">
                <template #default="props">
                    <BackfillBanner
                        v-if="props.row.backfill"
                        :row="props.row"
                        @pause="pauseBackfill(props.row as TriggerRow)"
                        @resume="unpauseBackfill(props.row as TriggerRow)"
                        @stop="deleteBackfill(props.row as TriggerRow)"
                    />
                    <LogsWrapper
                        v-if="hasLogsContent(props.row as TriggerRow)"
                        class="row-logs"
                        :filters="{
                            'filters[namespace][EQUALS]': props.row.namespace,
                            'filters[flowId][EQUALS]': props.row.flowId,
                            'filters[triggerId][EQUALS]': props.row.triggerId ?? props.row.id
                        }"
                        :logsStoreScope="`trigger-admin-${props.row.namespace}-${props.row.flowId}-${props.row.triggerId ?? props.row.id}`"
                        :withCharts="false"
                        embed
                    />
                </template>
            </KsTableColumn>

            <KsTableColumn
                prop="triggerId"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('id')"
            >
                <template #default="scope">
                    <div class="trigger-id-cell">
                        {{ scope.row.id ?? scope.row.triggerId }}
                        <KsTooltip v-if="scope.row.blockedBy" :content="blockerMessage(scope.row.blockedBy, $t)" effect="light">
                            <KsIcon data-test="trigger-blocked-icon" class="trigger-blocked-icon" color="var(--ks-text-warning)">
                                <AlertCircle />
                            </KsIcon>
                        </KsTooltip>
                    </div>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-for="col in visibleColumns"
                :key="col.prop"
                :prop="col.prop"
                :label="col.label"
                :sortable="SORTABLE_COLUMNS.includes(col.prop) ? 'custom' : false"
                :sortOrders="SORTABLE_COLUMNS.includes(col.prop) ? ['ascending', 'descending'] : undefined"
            >
                <template #header v-if="DATE_TOOLTIP_KEYS[col.prop]">
                    <span class="header-with-tooltip">
                        <span>{{ col.label }}</span>
                        <KsTooltip
                            :content="$t(DATE_TOOLTIP_KEYS[col.prop])"
                            placement="top"
                            effect="light"
                            popperClass="wide-tooltip"
                        >
                            <Information class="header-tooltip-icon" />
                        </KsTooltip>
                    </span>
                </template>
                <template #default="scope">
                    <template v-if="col.prop === 'flowId'">
                        <KsEntityLink
                            data-test="triggers-manage-flows-update-entity-link"
                            v-if="scope.row.namespace && scope.row.flowId"
                            entity="flow"
                            :value="scope.row.flowId"
                            :to="{name: 'flows/update', params: {tenant: route.params?.tenant, namespace: scope.row.namespace, id: scope.row.flowId}}"
                        />
                        <span v-else><BreakableText :value="scope.row.flowId" /></span>
                        <MarkdownTooltip
                            v-if="scope.row.namespace && scope.row.flowId"
                            :id="scope.row.namespace + '-' + scope.row.flowId"
                            :description="scope.row.description"
                            :title="scope.row.namespace + '.' + scope.row.flowId"
                        />
                    </template>
                    <template v-else-if="col.prop === 'namespace'">
                        <KsEntityLink
                            data-test="triggers-manage-namespaces-update-entity-link"
                            v-if="scope.row.namespace"
                            entity="namespace"
                            :value="scope.row.namespace"
                            :to="{name: 'namespaces/update', params: {tenant: route.params?.tenant, id: scope.row.namespace}}"
                        />
                    </template>
                    <template v-else-if="col.prop === 'workerId'">
                        <KsId :value="scope.row.workerId" :shrink="true" />
                    </template>
                    <template v-else-if="col.prop === 'executionId'">
                        <router-link
                            data-test="triggers-manage-executions-update-link"
                            v-if="scope.row.executionId && scope.row.namespace && scope.row.flowId"
                            class="execution-link"
                            :to="{name: 'executions/update', params: {tenant: route.params?.tenant, namespace: scope.row.namespace, flowId: scope.row.flowId, id: scope.row.executionId}}"
                        >
                            <KsId :value="scope.row.executionId" :shrink="true" />
                        </router-link>
                        <span v-else />
                    </template>
                    <template v-else-if="col.prop === 'lastTriggeredDate'">
                        <KsDateAgo :inverted="true" :date="scope.row.lastTriggeredDate" />
                    </template>
                    <template v-else-if="col.prop === 'updatedAt'">
                        <KsDateAgo :inverted="true" :date="scope.row.updatedAt" />
                    </template>
                    <template v-else-if="col.prop === 'nextEvaluationDate'">
                        <KsTooltip
                            v-if="scope.row.blockedBy"
                            :content="blockerMessage(scope.row.blockedBy, $t)"
                            effect="light"
                        >
                            <KsTag data-test="trigger-blocked" type="warning" size="small" effect="light">
                                {{ $t("trigger blocked") }}
                            </KsTag>
                        </KsTooltip>
                        <KsTag
                            v-else-if="!scope.row.nextEvaluationDate && scope.row.kind !== 'UNSCHEDULED'"
                            type="warning"
                            size="small"
                            effect="light"
                        >
                            {{ $t("datepicker.never") }}
                        </KsTag>
                        <KsDateAgo v-else-if="scope.row.nextEvaluationDate" :inverted="true" :date="scope.row.nextEvaluationDate" />
                    </template>
                    <template v-else-if="col.prop === 'evaluatedAt'">
                        <KsDateAgo :inverted="true" :date="scope.row.evaluatedAt" />
                    </template>
                </template>
            </KsTableColumn>

            <KsTableColumn :label="$t('backfill')" columnKey="backfill">
                <template #default="scope">
                    <template v-if="scope.row.backfill">
                        <KsTag
                            size="small"
                            :type="scope.row.backfill.paused ? 'warning' : 'info'"
                            effect="light"
                            class="backfill-tag"
                        >
                            {{ scope.row.backfill.paused ? $t("paused") : $t("running") }}
                        </KsTag>
                    </template>
                    <template v-else-if="isSchedule(scope.row.type) && authStore.user?.hasAnyAction(resource.TRIGGER, action.BACKFILL)">
                        <KsButton
                            data-test="triggers-manage-set-backfill-modal"
                            :icon="CalendarCollapseHorizontalOutline"
                            @click="setBackfillModal(scope.row as TriggerRow, true)"
                            size="small"
                            type="primary"
                            :disabled="scope.row.disabled || scope.row.codeDisabled"
                        >
                            {{ $t("backfill executions") }}
                        </KsButton>
                    </template>
                </template>
            </KsTableColumn>

            <KsTableColumn v-if="authStore.user?.hasAnyAction(resource.TRIGGER, action.DISABLE)" :label="$t('enabled')" columnKey="disable" className="row-action">
                <template #default="scope">
                    <KsTooltip
                        v-if="!scope.row.missingSource"
                        :content="notToggleableReason(scope.row as TriggerRow)"
                        :disabled="!notToggleableReason(scope.row as TriggerRow)"
                        effect="light"
                    >
                        <!-- update:modelValue (not change) keeps the switch prop-controlled: the knob only
                             moves when the row data changes, so cancelling the enable dialog leaves it intact. -->
                        <KsSwitch
                            data-test="triggers-manage-switch"
                            :modelValue="!(scope.row.disabled || scope.row.codeDisabled)"
                            @update:modelValue="(value: string | number | boolean | undefined) => setDisabled(scope.row as TriggerRow, Boolean(value))"
                            :disabled="!!notToggleableReason(scope.row as TriggerRow)"
                        />
                    </KsTooltip>
                    <KsTooltip v-else :content="$t('flow source not found')" effect="light">
                        <AlertCircle />
                    </KsTooltip>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-if="authStore.user?.hasAny(resource.TRIGGER)"
                columnKey="row-actions"
                className="row-action"
            >
                <template #default="scope">
                    <KsDropdown data-test="triggers-manage-details-dropdown" trigger="click" placement="bottom-end">
                        <KsButton
                            data-test="triggers-manage-actions"
                            :icon="DotsVertical"
                            link
                            size="small"
                            :aria-label="$t('actions')"
                        />
                        <template #dropdown>
                            <KsDropdownMenu>
                                <KsDropdownItem data-test="triggers-manage-open-details-item" :icon="TextSearch" @click="openDetails(scope.row as TriggerRow)">
                                    {{ $t("details") }}
                                </KsDropdownItem>
                                <KsDropdownItem
                                    data-test="triggers-manage-restart-item"
                                    v-if="authStore.user?.hasAnyAction(resource.TRIGGER, action.RESTART)"
                                    :disabled="!scope.row.locked"
                                    :icon="Restart"
                                    @click="restart(scope.row as TriggerRow)"
                                >
                                    {{ $t("restart") }}
                                </KsDropdownItem>
                                <KsDropdownItem
                                    data-test="triggers-manage-unlock-item"
                                    v-if="authStore.user?.hasAnyAction(resource.TRIGGER, action.UNLOCK) && scope.row.kind !== 'REALTIME'"
                                    :disabled="!scope.row.locked"
                                    :icon="LockOff"
                                    @click="unlock(scope.row as TriggerRow)"
                                >
                                    {{ $t("unlock") }}
                                </KsDropdownItem>
                                <KsTooltip
                                    v-if="authStore.user?.hasAnyAction(resource.TRIGGER, action.DELETE) && !scope.row.missingSource"
                                    :content="$t('delete trigger still declared')"
                                    effect="light"
                                >
                                    <KsDropdownItem data-test="triggers-manage-delete-item" divided class="danger" disabled :icon="Delete">
                                        {{ $t("delete") }}
                                    </KsDropdownItem>
                                </KsTooltip>
                                <KsDropdownItem
                                    data-test="triggers-manage-confirm-delete-trigger-item"
                                    v-else-if="authStore.user?.hasAnyAction(resource.TRIGGER, action.DELETE)"
                                    divided
                                    class="danger"
                                    :icon="Delete"
                                    @click="confirmDeleteTrigger(scope.row as TriggerDeleteOptions)"
                                >
                                    {{ $t("delete") }}
                                </KsDropdownItem>
                            </KsDropdownMenu>
                        </template>
                    </KsDropdown>
                </template>
            </KsTableColumn>
        </KsDataTable>

        <KsDrawer data-test="triggers-manage-is-details-open-drawer" v-if="isDetailsOpen" v-model="isDetailsOpen">
            <template #header>
                <code>{{ detailsKey?.triggerId }}</code>
            </template>
            <KsMarkdown v-if="detailsTrigger?.description" :content="detailsTrigger.description" />
            <Vars :data="detailsData" />
        </KsDrawer>

        <KsDialog
            data-test="triggers-manage-is-backfill-open-dialog"
            v-model="isBackfillOpen"
            destroyOnClose
            :appendToBody="true"
            :dirty="isBackfillDirty"
            scrollable
            large
        >
            <template #header>
                <span>{{ $t("backfill executions") }}</span>
            </template>
            <KsForm :model="backfill" labelPosition="top">
                <div class="pickers">
                    <div class="small-picker">
                        <KsFormItem data-test="triggers-manage-start-date-field" :label="$t('start date')">
                            <KsDatePicker
                                data-test="triggers-manage-start-date"
                                v-model="backfill.start"
                                type="datetime"
                                :timezone="dateUtils.currentTimezone()"
                                :placeholder="$t('start date')"
                                :disabledDate="disabledStartDate"
                            />
                        </KsFormItem>
                    </div>
                    <div class="small-picker">
                        <KsFormItem data-test="triggers-manage-end-date-field" :label="$t('end date')">
                            <KsDatePicker
                                data-test="triggers-manage-end-date"
                                v-model="backfill.end"
                                type="datetime"
                                :timezone="dateUtils.currentTimezone()"
                                :placeholder="$t('end date')"
                                :disabledDate="disabledEndDate"
                            />
                        </KsFormItem>
                    </div>
                </div>
            </KsForm>
            <FlowRun
                @update-inputs="backfill.inputs = $event"
                @update-inputs-no-default="backfillInputsNoDefault = $event"
                @update-labels="backfill.labels = $event"
                :selectedTrigger="selectedTrigger"
                :redirect="false"
                :embed="true"
            />
            <template #footer>
                <KsButton
                    data-test="triggers-manage-post-backfill"
                    type="primary"
                    @click="postBackfill()"
                    :disabled="checkBackfill"
                >
                    {{ $t("execute backfill") }}
                </KsButton>
            </template>
        </KsDialog>

        <TriggerEnableDialog
            v-model="isEnableDialogOpen"
            :count="enableDialogTrigger ? undefined : (queryBulkAction ? total : toggleableSelectionCount)"
            @confirm="onEnableDialogConfirm"
        >
            <p v-if="!enableDialogTrigger">
                {{ $t("bulk action async warning") }}
            </p>
            <p v-if="!enableDialogTrigger && notToggleableSelectionCount">
                {{ $t("bulk not toggleable warning", {count: notToggleableSelectionCount}) }}
            </p>
        </TriggerEnableDialog>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, watch, useTemplateRef} from "vue"
    import {useI18n} from "vue-i18n"
    import type {
        AbstractTrigger,
        ApiAsyncOperationResponse,
        ApiTriggerAndState,
        ApiTriggerState,
        Label,
        QueryFilter,
        TriggerControllerApiCreateBackfillRequest,
        TriggerControllerApiTriggerId,
    } from "@kestra-io/kestra-sdk"
    import {useBulkAction} from "../../../composables/useBulkAction"
    import {useRoute, useRouter} from "vue-router"
    import {KsMessage, KsDrawer, KsMarkdown, KsTag, KsDropdown, KsDropdownMenu, KsDropdownItem, deepMerge} from "@kestra-io/design-system"
    import {routeQueryToQueryFilters} from "../../../utils/queryFilters"
    import {useToast} from "../../../utils/toast"
    import type {ExecutionLabelInput} from "../../../utils/executionLabels"
    import {isBackfillDateDisabled} from "../../../utils/scheduleDate"
    import {useAuthStore} from "override/stores/auth"
    import BreakableText from "../../BreakableText"
    import {storageKeys} from "../../../utils/constants"
    import {usePageSize} from "../../../composables/usePageSize"
    import {flattenInputs, hasMissingRequiredInputs} from "../../../utils/inputs"
    import {normalizeInputValues} from "../../../utils/submitTask"
    import * as TriggersAPI from "@kestra-io/kestra-sdk/triggers"
    import {blockerMessage, searchTriggers, type TriggerDeleteOptions} from "../../../utils/triggers"
    import {useExecutionsStore} from "../../../stores/executions"
    import {latestRequest} from "../../../utils/latestRequest"
    import {useTriggerFilter} from "../../filter/configurations/triggerFilter"
    import {dateUtils, sortFromQuery, useTableColumns, type ColumnConfig} from "@kestra-io/design-system"
    import useRestoreUrl from "../../../composables/useRestoreUrl"

    import action from "../../../models/action"
    import resource from "../../../models/resource"
    import LockOff from "vue-material-design-icons/LockOff.vue"
    import AlertCircle from "vue-material-design-icons/AlertCircle.vue"
    import CalendarCollapseHorizontalOutline from "vue-material-design-icons/CalendarCollapseHorizontalOutline.vue"
    import Delete from "vue-material-design-icons/Delete.vue"
    import DotsVertical from "vue-material-design-icons/DotsVertical.vue"
    import Information from "vue-material-design-icons/Information.vue"
    import Restart from "vue-material-design-icons/Restart.vue"
    import TextSearch from "vue-material-design-icons/TextSearch.vue"

    import FlowRun from "../../flows/FlowRun.vue"
    import LogsWrapper from "../../logs/LogsWrapper.vue"
    import BackfillBanner from "../../flows/BackfillBanner.vue"
    import Vars from "../../executions/Vars.vue"
    import MarkdownTooltip from "../../layout/MarkdownTooltip.vue"
    import TriggerEnableDialog from "../../triggers/TriggerEnableDialog.vue"

    const triggerFilter = useTriggerFilter()

    const route = useRoute()
    const router = useRouter()
    const toast = useToast()
    const {t} = useI18n({useScope: "global"})

    const authStore = useAuthStore()
    const executionsStore = useExecutionsStore()

    const {loadInit} = useRestoreUrl()

    // A row is the trigger definition merged over its runtime state; `inputs` and `logs` come from
    // trigger plugin subclasses, which AbstractTrigger does not model.
    type TriggerRow = Partial<AbstractTrigger> & ApiTriggerState & {
        codeDisabled?: boolean;
        missingSource: boolean;
        inputs?: Record<string, unknown>;
        logs?: unknown[];
    }

    /** The part of the KsDataTable instance this table drives. */
    interface TriggersDataTable {
        selection: TriggerControllerApiTriggerId[];
        queryBulkAction: boolean;
        reload: () => void;
        resetAndReload: () => void;
        setSelection: (selection: TriggerControllerApiTriggerId[]) => void;
        toggleAllUnselected: () => void;
        waitTableRender: () => Promise<void>;
    }

    const dataTable = useTemplateRef<TriggersDataTable>("dataTable")

    const total = ref(0)
    const triggers = ref<ApiTriggerAndState[]>([])
    const isBackfillOpen = ref(false)
    const isDetailsOpen = ref(false)
    const detailsKey = ref<TriggerControllerApiTriggerId>()
    const selectedTrigger = ref<TriggerRow | undefined>()

    // evaluatedAt/updatedAt are TriggerState JSON fields with no backing column on the triggers table, so they're excluded here.
    const SORTABLE_COLUMNS: readonly string[] = ["flowId", "namespace", "lastTriggeredDate", "nextEvaluationDate"]
    const DATE_TOOLTIP_KEYS: Record<string, string> = {
        lastTriggeredDate: "last trigger date tooltip",
        updatedAt: "context updated date tooltip",
        nextEvaluationDate: "next evaluation date tooltip",
        evaluatedAt: "last evaluation date tooltip",
    }
    const backfill = ref<{
        start: Date | null;
        end: Date | null;
        inputs: Record<string, unknown> | null;
        labels: ExecutionLabelInput[];
    }>({
        start: null,
        end: null,
        inputs: null,
        labels: [],
    })

    // kept out of `backfill` so it never leaks into the submitted payload (cleanBackfill spreads backfill)
    const backfillInputsNoDefault = ref<Record<string, unknown>>({})

    const isBackfillDirty = computed(() => !!(
        backfill.value.start ||
        backfill.value.end ||
        Object.keys(backfillInputsNoDefault.value).length > 0 ||
        backfill.value.labels.some(label => label.key || label.value)
    ))

    const optionalColumns = computed<ColumnConfig[]>(() => [
        {
            label: t("flow"),
            prop: "flowId",
            default: true,
            description: t("filter.table_column.triggers.flow"),
        },
        {
            label: t("namespace"),
            prop: "namespace",
            default: true,
            description: t("filter.table_column.triggers.namespace"),
        },
        {
            label: t("workerId"),
            prop: "workerId",
            default: false,
            description: t("filter.table_column.triggers.workerId"),
        },
        {
            label: t("execution id"),
            prop: "executionId",
            default: true,
            description: t("filter.table_column.triggers.execution id"),
        },
        {
            label: t("last trigger date"),
            prop: "lastTriggeredDate",
            default: true,
            description: t("filter.table_column.triggers.last trigger date"),
        },
        {
            label: t("state updated date"),
            prop: "updatedAt",
            default: false,
            description: t("filter.table_column.triggers.context updated date"),
        },
        {
            label: t("next evaluation date"),
            prop: "nextEvaluationDate",
            default: false,
            description: t("filter.table_column.triggers.next evaluation date"),
        },
        {
            label: t("last evaluation date"),
            prop: "evaluatedAt",
            default: false,
            description: t("filter.table_column.triggers.last evaluation date"),
        },
    ])

    const storageKey = storageKeys.DISPLAY_TRIGGERS_COLUMNS

    const {visibleColumns: displayColumns, updateVisibleColumns} = useTableColumns({
        columns: optionalColumns.value,
        storageKey,
        initialVisibleColumns: optionalColumns.value.filter(col => col.default).map(col => col.prop),
    })

    const visibleColumns = computed(() =>
        displayColumns.value
            .map(prop => optionalColumns.value.find(c => c.prop === prop))
            .filter(Boolean) as ColumnConfig[],
    )

    const updateDisplayColumns = (newColumns: string[]) => {
        updateVisibleColumns(newColumns)
    }

    const canCheck = computed(() => authStore.user?.hasAny(resource.TRIGGER) ?? false)

    const selectionMapper = (row: TriggerRow): TriggerControllerApiTriggerId => ({
        namespace: row.namespace,
        flowId: row.flowId,
        triggerId: row.triggerId ?? row.id,
    })

    const isSchedule = (type?: string) => type === "io.kestra.plugin.core.trigger.Schedule"

    // A trigger the scheduler does not evaluate never reads the stored disabled flag, so the API refuses to
    // toggle it: it can only be disabled in the flow source.
    const notToggleableReason = (row: TriggerRow): string | undefined => {
        if (row.codeDisabled) return t("trigger disabled")
        if (row.kind === "UNSCHEDULED") return t("trigger not toggleable")
        return undefined
    }

    const triggersMerged = computed<TriggerRow[]>(() =>
        triggers.value.map(tr => ({
            ...tr.trigger,
            ...tr.state,
            codeDisabled: tr.trigger?.disabled,
            missingSource: !tr.trigger,
        })),
    )

    const expandedRowKeys = computed<string[]>(() =>
        triggersMerged.value
            .filter(row => !!row.backfill)
            .map(row => `${row.namespace}-${row.flowId}-${row.triggerId}`),
    )

    const detailsTrigger = computed(() => detailsKey.value && findRowBySelection(detailsKey.value))

    const detailsData = computed<Record<string, unknown>>(() => {
        const trigger = detailsTrigger.value
        if (!trigger) return {}
        return Object
            .entries(trigger)
            .filter(([key]) => !["tenantId", "namespace", "flowId", "flowRevision", "triggerId", "description"].includes(key))
            .reduce<Record<string, unknown>>((map, [key, value]) => {
                map[key] = value
                return map
            }, {})
    })

    const selection = computed<TriggerControllerApiTriggerId[]>(() => dataTable.value?.selection ?? [])
    const queryBulkAction = computed<boolean>(() => dataTable.value?.queryBulkAction ?? false)

    const loadQuery = <T extends object>(base: T): T => {
        const {page: _p, size: _s, sort: _so, ...restQuery} = route.query
        const nonFilterRest = Object.fromEntries(
            Object.entries(restQuery).filter(([key]) => !key.startsWith("filters[")),
        )
        return deepMerge(base, nonFilterRest)
    }

    const startLoad = latestRequest()

    const loadData = async ({page, size, sort}: {page: number; size: number; sort?: string}) => {
        if (!loadInit.value) return

        const isLatest = startLoad()
        const previousSelection = selection.value
        const query = loadQuery({
            size,
            page,
            sort: sort ?? String(route.query?.sort ?? "triggerId:asc"),
            filters: routeQueryToQueryFilters(route.query),
        })

        const triggersData = await searchTriggers(query)
        if (!isLatest()) return
        triggers.value = triggersData?.results ?? []
        total.value = triggersData?.total ?? 0

        if (previousSelection?.length) {
            await dataTable.value?.waitTableRender()
            dataTable.value?.setSelection(previousSelection)
        }
    }

    const urlPage = computed(() => Number(route.query.page) || 1)
    const {pageSize: urlSize, rememberPageSize} = usePageSize(computed(() => route.query.size))

    const onPageChanged = ({page, size, replace}: {page: number; size: number; replace?: boolean}) => {
        rememberPageSize(size)
        router[replace ? "replace" : "push"]({query: {...route.query, page: String(page), size: String(size)}})
    }

    const defaultSort = sortFromQuery(route.query.sort, {prop: "triggerId", order: "ascending"})

    const filterQueryKey = computed(() => {
        const {page: _p, size: _s, sort: _so, logsPage: _lp, logsSize: _ls, ...filters} = route.query
        return JSON.stringify(filters)
    })

    watch(filterQueryKey, () => {
        dataTable.value?.resetAndReload()
    })

    const refresh = () => dataTable.value?.reload()

    const setBackfillModal = (trigger: TriggerRow | null, bool: boolean) => {
        if (!trigger) {
            isBackfillOpen.value = false
            selectedTrigger.value = undefined
            return
        }

        executionsStore.loadFlowForExecution({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            store: true,
        }).then(() => {
            backfill.value = {start: null, end: null, inputs: null, labels: []}
            backfillInputsNoDefault.value = {}
            isBackfillOpen.value = bool
            selectedTrigger.value = trigger
        })
    }

    type BackfillRequest = TriggerControllerApiCreateBackfillRequest["backfill"]

    const cleanBackfill = computed<BackfillRequest | undefined>(() => {
        const {start} = backfill.value
        if (!start) return undefined
        const labels = backfill.value.labels.filter((label): label is Label => Boolean(label.key && label.value))
        return {
            start: start.toISOString(),
            end: backfill.value.end?.toISOString(),
            // the spec models the endpoint's Map<String, Object> inputs as a map of maps
            inputs: normalizeInputValues(flattenInputs(executionsStore.flow?.inputs), backfill.value.inputs ?? {}) as BackfillRequest["inputs"],
            labels: labels.length ? labels : undefined,
        }
    })

    const postBackfill = () => {
        const trigger = selectedTrigger.value
        const request = cleanBackfill.value
        if (!trigger || !request) return

        TriggersAPI.createBackfill({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            triggerId: trigger.triggerId,
            backfill: request,
        })
            .then(() => {
                toast.saved(trigger.triggerId)
                setBackfillModal(null, false)
                backfill.value = {start: null, end: null, inputs: null, labels: []}
                triggerLoadDataAfterBulkEditAction()
            })
    }

    const hasLogsContent = (row: TriggerRow) => !!row.logs?.length

    const disabledStartDate = (time: Date): boolean => isBackfillDateDisabled(time, {end: backfill.value.end})

    const disabledEndDate = (time: Date): boolean => isBackfillDateDisabled(time, {start: backfill.value.start})

    const triggerLoadDataAfterBulkEditAction = () => {
        dataTable.value?.reload()
        setTimeout(() => dataTable.value?.reload(), 200)
        setTimeout(() => dataTable.value?.reload(), 1000)
        setTimeout(() => dataTable.value?.reload(), 5000)
    }

    const unlock = (row: TriggerRow) => {
        TriggersAPI.unlockTrigger({
            namespace: row.namespace,
            flowId: row.flowId,
            triggerId: row.triggerId,
        }).then(() => {
            KsMessage({
                message: t("unlock trigger.success"),
                type: "success",
            })
            dataTable.value?.reload()
        })
    }

    const restart = (row: TriggerRow) => {
        TriggersAPI.restartTrigger({
            namespace: row.namespace,
            flowId: row.flowId,
            triggerId: row.triggerId,
        }).then(() => {
            toast.saved(row.triggerId)
            dataTable.value?.reload()
        })
    }

    const openDetails = (row: TriggerRow) => {
        detailsKey.value = selectionMapper(row)
        isDetailsOpen.value = true
    }

    const pauseBackfill = (row: TriggerRow) => {
        TriggersAPI.pauseBackfill({
            namespace: row.namespace,
            flowId: row.flowId,
            triggerId: row.triggerId,
        }).then(() => {
            toast.saved(row.triggerId)
            triggerLoadDataAfterBulkEditAction()
        })
    }

    const unpauseBackfill = (row: TriggerRow) => {
        TriggersAPI.unpauseBackfill({
            namespace: row.namespace,
            flowId: row.flowId,
            triggerId: row.triggerId,
        }).then(() => {
            toast.saved(row.triggerId)
            triggerLoadDataAfterBulkEditAction()
        })
    }

    const deleteBackfill = (row: TriggerRow) => {
        TriggersAPI.deleteBackfill({
            namespace: row.namespace,
            flowId: row.flowId,
            triggerId: row.triggerId,
        }).then(() => {
            toast.success(t("delete backfill success", {id: row.triggerId}))
            triggerLoadDataAfterBulkEditAction()
        })
    }

    const isEnableDialogOpen = ref(false)
    // The schedule trigger being enabled; null when enabling in bulk.
    const enableDialogTrigger = ref<TriggerRow | null>(null)

    const isScheduleTrigger = (row?: TriggerRow) => row?.kind === "SCHEDULE" || isSchedule(row?.type)

    const setDisabled = (trigger: TriggerRow, value: boolean) => {
        if (trigger.codeDisabled) {
            KsMessage({
                message: t("triggerflow disabled"),
                type: "error",
                showClose: true,
                duration: 1500,
            })
            return
        }
        if (value && isScheduleTrigger(trigger)) {
            enableDialogTrigger.value = trigger
            isEnableDialogOpen.value = true
            return
        }
        doSetDisabled(trigger, !value)
    }

    const doSetDisabled = (trigger: TriggerRow, disabled: boolean, recoverMissedSchedules?: boolean) => {
        const isTargetRow = (tr: ApiTriggerAndState) => tr.state?.namespace === trigger.namespace
            && tr.state?.flowId === trigger.flowId
            && tr.state?.triggerId === trigger.triggerId

        // Flip the row before the API call so the knob animates on click instead of after the roundtrip.
        const previousRow = triggers.value.find(isTargetRow)
        triggers.value = triggers.value.map(tr => isTargetRow(tr) ? {...tr, state: {...tr.state, disabled}} : tr)
        TriggersAPI.disableTriggerById({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            triggerId: trigger.triggerId,
            disabled,
            recoverMissedSchedules,
        })
            .then(updatedTrigger => {
                toast.saved(updatedTrigger.triggerId)
                triggers.value = triggers.value.map(tr => isTargetRow(tr) ? {...tr, state: updatedTrigger} : tr)
            })
            .catch(() => {
                triggers.value = triggers.value.map(tr => isTargetRow(tr) ? previousRow ?? tr : tr)
            })
    }

    const onEnableDialogConfirm = (recoverMissedSchedules?: boolean) => {
        if (enableDialogTrigger.value) {
            doSetDisabled(enableDialogTrigger.value, false, recoverMissedSchedules)
        } else {
            genericConfirmCallback(
                "setDisabled",
                "bulk success disabled status.false",
                {disabled: false, recoverMissedSchedules},
                queryBulkAction.value ? undefined : toggleableSelectionCount.value,
            )
        }
    }

    const confirmDeleteTrigger = (trigger: TriggerDeleteOptions) => {
        const triggerLabel = trigger.id ?? trigger.triggerId
        toast.confirm(
            t("delete trigger confirmation", {id: triggerLabel}),
            () => TriggersAPI.deleteTrigger({
                namespace: trigger.namespace,
                flowId: trigger.flowId,
                triggerId: trigger.triggerId,
            }).then(() => {
                toast.success(t("delete trigger success", {id: triggerLabel}))
                dataTable.value?.reload()
            }).catch(error => {
                toast.error(t("delete trigger error", {id: triggerLabel}))
                console.error(error)
            }),
            "warning",
        )
    }

    const deleteTriggers = () => {
        genericConfirmAction(
            "bulk delete triggers",
            "delete",
            "bulk success delete triggers",
            undefined,
            t("delete triggers orphans only"),
        )
    }

    const genericConfirmAction = (toastKey: string, actionName: BulkActionName, success: string, data?: BulkDisableData, extraWarning?: string, count?: number) => {
        let message = t(toastKey, {"count": count ?? (queryBulkAction.value ? total.value : selection.value?.length)}) + ". " + t("bulk action async warning")

        if (extraWarning) {
            message += "<br><br><strong>" + extraWarning + "</strong>"
        }

        toast.confirm(
            message,
            () => genericConfirmCallback(actionName, success, data, count),
        )
    }

    type BulkQueryOptions = {
        filters?: QueryFilter[];
        disabled?: boolean;
        recoverMissedSchedules?: boolean;
    }

    type BulkDisableData = {disabled: boolean; recoverMissedSchedules?: boolean}

    /** Query mode targets every trigger matching the filters, selection mode only the checked rows. */
    interface BulkAction {
        byQuery: (options: BulkQueryOptions) => Promise<ApiAsyncOperationResponse>;
        byIds: (triggers: TriggerControllerApiTriggerId[], data?: BulkDisableData) => Promise<ApiAsyncOperationResponse>;
    }

    const BULK_ACTIONS = {
        unpauseBackfill: {
            byQuery: options => TriggersAPI.unpauseBackfillByQuery(options),
            byIds: ids => TriggersAPI.unpauseBackfillByIds({body: ids}),
        },
        pauseBackfill: {
            byQuery: options => TriggersAPI.pauseBackfillByQuery(options),
            byIds: ids => TriggersAPI.pauseBackfillByIds({body: ids}),
        },
        deleteBackfill: {
            byQuery: options => TriggersAPI.deleteBackfillByQuery(options),
            byIds: ids => TriggersAPI.deleteBackfillByIds({body: ids}),
        },
        unlock: {
            byQuery: options => TriggersAPI.unlockTriggersByQuery(options),
            byIds: ids => TriggersAPI.unlockTriggersByIds({body: ids}),
        },
        setDisabled: {
            byQuery: options => TriggersAPI.disabledTriggersByQuery(options),
            byIds: (ids, data) => TriggersAPI.disabledTriggersByIds({
                triggers: ids,
                disabled: data?.disabled ?? false,
                recoverMissedSchedules: data?.recoverMissedSchedules,
            }),
        },
        delete: {
            byQuery: options => TriggersAPI.deleteTriggersByQuery(options),
            byIds: ids => TriggersAPI.deleteTriggersByIds({body: ids}),
        },
    } satisfies Record<string, BulkAction>

    type BulkActionName = keyof typeof BULK_ACTIONS

    const {runBulkAction} = useBulkAction(dataTable, {refresh: triggerLoadDataAfterBulkEditAction})

    const genericConfirmCallback = (actionName: BulkActionName, success: string, data?: BulkDisableData, expected?: number) => {
        const bulkAction = BULK_ACTIONS[actionName]
        const target = expected ?? (queryBulkAction.value ? total.value : selection.value.length)
        return runBulkAction({
            byQuery: () => bulkAction.byQuery({...loadQuery({filters: routeQueryToQueryFilters(route.query)}), ...data}),
            byIds: () => bulkAction.byIds(selection.value, data),
            // totalItems is what the API actually submitted, which is short of the target whenever it skipped rows it cannot act on.
            report: (response) => {
                const submitted = response.totalItems ?? 0
                if (submitted === 0) {
                    toast.warning(t("bulk none applied"))
                } else if (submitted < target) {
                    toast.warning(t("bulk partially applied", {count: submitted, requested: target}))
                } else {
                    toast.success(t(success, {count: submitted}))
                }
            },
        })
    }

    const unpauseBackfills = () => {
        genericConfirmAction("bulk unpause backfills", "unpauseBackfill", "bulk success unpause backfills")
    }

    const pauseBackfills = () => {
        genericConfirmAction("bulk pause backfills", "pauseBackfill", "bulk success pause backfills")
    }

    const deleteBackfills = () => {
        genericConfirmAction("bulk delete backfills", "deleteBackfill", "bulk success delete backfills")
    }

    const unlockTriggers = () => {
        genericConfirmAction("bulk unlock", "unlock", "bulk success unlock")
    }

    const setDisabledTriggers = (bool: boolean) => {
        // Enabling may recover missed schedules: the dialog carries both the confirmation and the
        // recovery choice. In query mode trigger types are unknowable so it is always shown; in
        // selection mode only when the selection contains a schedule trigger.
        if (!bool && (queryBulkAction.value || selection.value.some(sel => isScheduleTrigger(findRowBySelection(sel))))) {
            enableDialogTrigger.value = null
            isEnableDialogOpen.value = true
            return
        }
        genericConfirmAction(
            `bulk disabled status.${bool}`,
            "setDisabled",
            `bulk success disabled status.${bool}`,
            {disabled: bool},
            notToggleableSelectionCount.value
                ? t("bulk not toggleable warning", {count: notToggleableSelectionCount.value})
                : undefined,
            queryBulkAction.value ? undefined : toggleableSelectionCount.value,
        )
    }

    /**
     * The API skips the triggers the scheduler does not evaluate on a bulk enable/disable, so counting the
     * whole selection would announce a change to rows that will not be touched. Only knowable in selection
     * mode: a query-mode action targets rows this page has not loaded.
     */
    const notToggleableSelectionCount = computed<number>(() =>
        queryBulkAction.value
            ? 0
            : selection.value.filter(sel => findRowBySelection(sel)?.kind === "UNSCHEDULED").length,
    )

    const toggleableSelectionCount = computed<number>(() => selection.value.length - notToggleableSelectionCount.value)

    const findRowBySelection = (sel: TriggerControllerApiTriggerId) => triggersMerged.value.find(row =>
        (row.triggerId ?? row.id) === sel.triggerId && row.flowId === sel.flowId && row.namespace === sel.namespace)

    const checkBackfill = computed(() => {
        const {start, end, inputs, labels} = backfill.value

        if (!start) {
            return true
        }
        if (end && start > end) {
            return true
        }
        if (hasMissingRequiredInputs(executionsStore.flow?.inputs, inputs)) {
            return true
        }

        return labels.some(label => Boolean(label.key) !== Boolean(label.value))
    })

</script>

<style scoped>
    .triggers-manage {
        display: flex;
        flex-direction: column;
        min-height: 0;

        & .execution-link {
            color: var(--ks-text-link);
        }
    }

    .row-logs {
        margin: var(--ks-spacing-4);
    }

    .trigger-id-cell {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-1);
        white-space: nowrap;
    }

    .backfill-tag {
        text-transform: uppercase;
    }

    .header-with-tooltip {
        display: inline-flex;
        align-items: center;
        gap: 0.25rem;
    }

    .header-tooltip-icon {
        color: var(--ks-text-secondary);
        cursor: help;
        display: inline-flex;
        align-items: center;
    }

    .pickers {
        display: flex;
        gap: 1rem;
    }

    .small-picker {
        flex: 1;
    }

    .wide-tooltip {
        max-width: 25rem;
        white-space: normal;
        word-break: break-word;
        color: var(--ks-text-primary) !important;
    }
</style>
