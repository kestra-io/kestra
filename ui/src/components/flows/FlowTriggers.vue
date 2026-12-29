<template>
    <div class="triggers-tab">
        <KSFilter
            v-if="triggersWithType.length"
            :configuration="triggerFilter"
            :prefix="'flow-triggers'"
            :tableOptions="{
                chart: {shown: false},
                refresh: {shown: true, callback: loadData}
            }"
            :properties="{
                shown: true,
                columns: optionalColumns,
                displayColumns,
                storageKey: storageKeys.DISPLAY_TRIGGERS_COLUMNS
            }"
            @update-properties="updateDisplayColumns"
            readOnly
            :defaultScope="false"
            :defaultTimeRange="false"
        />

        <KsDataTable
            v-if="triggersWithType.length"
            ref="dataTable"
            v-bind="$attrs"
            :data="triggersWithType"
            :total="triggersWithType.length"
            :pageSizeOptions="[triggersWithType.length || 1]"
            :defaultSort="{prop: 'triggerId', order: 'ascending'}"
            :rowKey="(row: TriggerRow) => row.id"
            :forceExpandedRowKeys="expandedRowKeys"
            :selectable="canCheck"
            :selectionMapper="selectionMapper"
        >
            <template #bulk-actions>
                <KsButton data-test="flow-triggers-bulk-set-disabled" @click="bulkSetDisabled(false)">{{ $t("enable") }}</KsButton>
                <KsButton data-test="flow-triggers-disable" @click="bulkSetDisabled(true)">{{ $t("disable") }}</KsButton>
                <KsButton data-test="flow-triggers-bulk-unlock" @click="bulkUnlock()">{{ $t("unlock") }}</KsButton>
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
                    <div class="trigger-logs">
                        <LogsWrapper
                            :filters="{
                                'filters[namespace][EQUALS]': props.row.namespace ?? flowStore.flow?.namespace,
                                'filters[flowId][EQUALS]': props.row.flowId ?? flowStore.flow?.id,
                                'filters[triggerId][EQUALS]': props.row.id
                            }"
                            :logsStoreScope="`trigger-${props.row.namespace ?? flowStore.flow?.namespace}-${props.row.flowId ?? flowStore.flow?.id}-${props.row.id}`"
                            :withCharts="false"
                            :reloadLogs
                            embed
                        />
                    </div>
                </template>
            </KsTableColumn>
            <KsTableColumn
                prop="id"
                :label="$t('id')"
                :minWidth="140"
            >
                <template #default="scope">
                    <code class="identifier"><BreakableText :value="scope.row.id" /></code>
                    <KsTooltip v-if="scope.row.blockedBy" :content="blockerMessage(scope.row.blockedBy, $t)" effect="light">
                        <KsIcon data-test="trigger-blocked-icon" class="trigger-blocked-icon" color="var(--ks-text-warning)">
                            <AlertCircle />
                        </KsIcon>
                    </KsTooltip>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-for="col in visibleColumns"
                :key="col.prop"
                :prop="col.prop"
                :label="col.label"
                :minWidth="col.minWidth"
                :sortable="DATE_COLUMNS.includes(col.prop)"
                :sortOrders="DATE_COLUMNS.includes(col.prop) ? ['ascending', 'descending'] : undefined"
            >
                <template #header v-if="col.prop === 'lastTriggeredDate'">
                    <KsTooltip :content="$t('last trigger date tooltip')" placement="top" effect="light">
                        <span>{{ col.label }}</span>
                    </KsTooltip>
                </template>
                <template #header v-else-if="col.prop === 'nextEvaluationDate'">
                    <KsTooltip :content="$t('next evaluation date tooltip')" placement="top" effect="light">
                        <span>{{ col.label }}</span>
                    </KsTooltip>
                </template>
                <template #header v-else-if="col.prop === 'updatedAt'">
                    <KsTooltip :content="$t('context updated date tooltip')" placement="top" effect="light">
                        <span>{{ col.label }}</span>
                    </KsTooltip>
                </template>

                <template #default="scope">
                    <template v-if="col.prop === 'lastTriggeredDate'">
                        <KsDateAgo :inverted="true" :date="scope.row.lastTriggeredDate" />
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
                            data-test="trigger-never-evaluated"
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
                    <template v-else-if="col.prop === 'updatedAt'">
                        <KsDateAgo :inverted="true" :date="scope.row.updatedAt" />
                    </template>
                    <template v-else-if="col.prop === 'executionId'">
                        <div class="execution-cell">
                            <router-link
                                data-test="flow-triggers-executions-update-link"
                                v-if="scope.row.executionId && scope.row.namespace && scope.row.flowId"
                                :to="{name: 'executions/update', params: {tenant: route.params?.tenant, namespace: scope.row.namespace, flowId: scope.row.flowId, id: scope.row.executionId}}"
                            >
                                <KsId :value="scope.row.executionId" :shrink="true" />
                            </router-link>
                            <KsIconButton
                                v-if="canViewExecutions"
                                data-test="trigger-executions-link"
                                :tooltip="$t('executions')"
                                :to="triggerExecutionsRoute(scope.row as TriggerRow)"
                            >
                                <FormatListBulleted />
                            </KsIconButton>
                        </div>
                    </template>
                    <span v-else-if="col.prop === 'type'" class="identifier"><BreakableText :value="scope.row.type" /></span>
                    <template v-else>
                        {{ scope.row[col.prop] }}
                    </template>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="backfill" :label="$t('backfill')" v-if="userCan(action.BACKFILL)">
                <template #default="scope">
                    <template v-if="isSchedule(scope.row.type) && !scope.row.backfill">
                        <KsButton
                            data-test="flow-triggers-set-backfill-modal"
                            :icon="CalendarCollapseHorizontalOutline"
                            @click="setBackfillModal(scope.row as TriggerRow, true)"
                            :disabled="scope.row.disabled || scope.row.sourceDisabled"
                            size="small"
                            type="primary"
                        >
                            {{ $t("backfill executions") }}
                        </KsButton>
                    </template>
                    <template v-else-if="scope.row.backfill">
                        <KsTag
                            size="small"
                            :type="scope.row.backfill.paused ? 'warning' : 'info'"
                            effect="light"
                            class="backfill-tag"
                        >
                            {{ scope.row.backfill.paused ? $t("paused") : $t("running") }}
                        </KsTag>
                    </template>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="disable" :label="$t('enabled')" className="row-action" v-if="userCan(action.DISABLE)">
                <template #default="scope">
                    <KsTooltip
                        v-if="hasTrigger(scope.row as TriggerRow)"
                        :content="notToggleableReason(scope.row as TriggerRow)"
                        :disabled="!notToggleableReason(scope.row as TriggerRow)"
                    >
                        <!-- update:modelValue (not change) keeps the switch prop-controlled: the knob only
                             moves when the row data changes, so cancelling the enable dialog leaves it intact. -->
                        <KsSwitch
                            data-test="flow-triggers-switch-text-switch"
                            :modelValue="!(scope.row.disabled || scope.row.sourceDisabled)"
                            @update:modelValue="(value: string | number | boolean | undefined) => setDisabled(scope.row as TriggerRow, Boolean(value))"
                            inlinePrompt
                            class="switch-text"
                            :disabled="!!notToggleableReason(scope.row as TriggerRow)"
                        />
                    </KsTooltip>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="row-actions" className="row-action" fixed="right">
                <template #default="scope">
                    <div class="row-actions-cell">
                        <KsTooltip v-if="canSendTestEvent(scope.row as TriggerRow)" :content="$t('test_event.button')">
                            <KsButton
                                data-test="flow-triggers-send-test-event"
                                data-onboarding-target="trigger-test-event-button"
                                link
                                size="small"
                                :icon="FlashOutline"
                                :aria-label="$t('test_event.button')"
                                @click="sendTestEvent(scope.row as TriggerRow)"
                            />
                        </KsTooltip>
                        <KsDropdown data-test="flow-triggers-details-dropdown" trigger="click" placement="bottom-end">
                            <KsButton
                                data-test="flow-triggers-actions"
                                :icon="DotsVertical"
                                link
                                size="small"
                                :aria-label="$t('actions')"
                            />
                            <template #dropdown>
                                <KsDropdownMenu>
                                    <KsDropdownItem data-test="flow-triggers-open-details-item" @click="openDetails(scope.row as TriggerRow)">
                                        <TextSearch />
                                        {{ $t("details") }}
                                    </KsDropdownItem>
                                    <KsDropdownItem
                                        data-test="flow-triggers-restart-item"
                                        v-if="userCan(action.RESTART)"
                                        :disabled="!scope.row.locked"
                                        @click="restart(scope.row as TriggerRow)"
                                    >
                                        <Restart />
                                        {{ $t("restart") }}
                                    </KsDropdownItem>
                                    <KsDropdownItem
                                        data-test="flow-triggers-unlock-item"
                                        v-if="userCan(action.UNLOCK) && scope.row.kind !== 'REALTIME'"
                                        :disabled="!scope.row.locked"
                                        @click="unlock(scope.row as TriggerRow)"
                                    >
                                        <LockOff />
                                        {{ $t("unlock") }}
                                    </KsDropdownItem>
                                </KsDropdownMenu>
                            </template>
                        </KsDropdown>
                    </div>
                </template>
            </KsTableColumn>
        </KsDataTable>

        <div v-if="triggersWithType.length" class="add-trigger">
            <KsButton
                data-test="flow-triggers-add-new-trigger"
                @click="addNewTrigger"
                :icon="Plus"
                class="add-trigger-button"
            >
                {{ $t('no_code.creation.triggers') }}
            </KsButton>
        </div>

        <Empty
            v-else
            type="triggers"
        >
            <template #button>
                <KsButton
                    data-test="flow-triggers-no-code-creation-triggers"
                    type="primary"
                    @click="addNewTrigger"
                    :icon="Plus"
                >
                    {{ $t('no_code.creation.triggers') }}
                </KsButton>
            </template>
        </Empty>
    </div>

    <TestEventDialog v-model="isTestEventOpen" :target="testEventTarget" @sent="onTestEventSent" />

    <KsDialog
        data-test="flow-triggers-is-backfill-open-dialog"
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
                    <KsFormItem data-test="flow-triggers-start-date-field" :label="$t('start date')">
                        <KsDatePicker
                            data-test="flow-triggers-start-date"
                            v-model="backfill.start"
                            type="datetime"
                            :timezone="dateUtils.currentTimezone()"
                            :placeholder="$t('start date')"
                            :disabledDate="(time: Date): boolean => isBackfillDateDisabled(time, {end: backfill.end})"
                        />
                    </KsFormItem>
                </div>
                <div class="small-picker">
                    <KsFormItem data-test="flow-triggers-end-date-field" :label="$t('end date')">
                        <KsDatePicker
                            data-test="flow-triggers-end-date"
                            v-model="backfill.end"
                            type="datetime"
                            :timezone="dateUtils.currentTimezone()"
                            :placeholder="$t('end date')"
                            :disabledDate="(time: Date): boolean => isBackfillDateDisabled(time, {start: backfill.start})"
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
                data-test="flow-triggers-post-backfill"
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
        :count="enableDialogTrigger ? undefined : toggleableSelectionCount"
        @confirm="onEnableDialogConfirm"
    >
        <p v-if="!enableDialogTrigger && notToggleableSelectionCount">
            {{ $t("bulk not toggleable warning", {count: notToggleableSelectionCount}) }}
        </p>
    </TriggerEnableDialog>

    <KsDrawer
        data-test="flow-triggers-details-drawer"
        v-if="isOpen"
        v-model="isOpen"
    >
        <template #header>
            <code>{{ triggerId }}</code>
        </template>

        <KsMarkdown v-if="triggerDefinition?.description" :content="triggerDefinition.description" />
        <Vars :data="modalData" />
    </KsDrawer>
</template>

<script setup lang="ts">
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import {ref, computed, watch, onMounted, useTemplateRef} from "vue"

    import Plus from "vue-material-design-icons/Plus.vue"
    import DotsVertical from "vue-material-design-icons/DotsVertical.vue"
    import LockOff from "vue-material-design-icons/LockOff.vue"
    import Restart from "vue-material-design-icons/Restart.vue"
    import TextSearch from "vue-material-design-icons/TextSearch.vue"
    import FlashOutline from "vue-material-design-icons/FlashOutline.vue"
    import AlertCircle from "vue-material-design-icons/AlertCircle.vue"
    import FormatListBulleted from "vue-material-design-icons/FormatListBulleted.vue"
    import CalendarCollapseHorizontalOutline from "vue-material-design-icons/CalendarCollapseHorizontalOutline.vue"

    import {KsDataTable, KsDropdown, KsDropdownMenu, KsDropdownItem, KsFilter as KSFilter, KsIcon, KsIconButton, KsMarkdown, KsTag, KsTooltip, isDeepEqual} from "@kestra-io/design-system"
    import FlowRun from "./FlowRun.vue"
    import Vars from "../executions/Vars.vue"
    import BackfillBanner from "./BackfillBanner.vue"
    import Empty from "../layout/empty/Empty.vue"
    import LogsWrapper from "../logs/LogsWrapper.vue"
    import TriggerEnableDialog from "../triggers/TriggerEnableDialog.vue"

    import action from "../../models/action"
    import resource from "../../models/resource"

    import {useToast} from "../../utils/toast"
    import {storageKeys} from "../../utils/constants"
    import {flattenInputs, hasMissingRequiredInputs} from "../../utils/inputs"
    import {normalizeInputValues} from "../../utils/submitTask"
    import {isBackfillDateDisabled} from "../../utils/scheduleDate"
    import type {ExecutionLabelInput} from "../../utils/executionLabels"

    import {useFlowStore, type FlowRevision} from "../../stores/flow"
    import {useAuthStore} from "override/stores/auth"
    import * as TriggersAPI from "@kestra-io/kestra-sdk/triggers"
    import type {
        AbstractTrigger,
        ApiAsyncOperationResponse,
        ApiTriggerState,
        Label,
        TriggerControllerApiCreateBackfillRequest,
        TriggerControllerApiTriggerId,
    } from "@kestra-io/kestra-sdk"
    import {blockerMessage, searchTriggersForFlow} from "../../utils/triggers"
    import {useProductTourStore} from "../../stores/productTour"
    import TestEventDialog, {type TestEventTarget} from "./TestEventDialog.vue"
    import BreakableText from "../BreakableText"
    import {WEBHOOK_TRIGGER_TYPE} from "../../utils/webhook"

    import {dateUtils, useTableColumns, type ColumnConfig} from "@kestra-io/design-system"
    import {useTriggerFilter} from "../filter/configurations/triggerFilter"
    import {FLOW_PARENT_ROUTE} from "./flowTabs"

    const triggerFilter = useTriggerFilter()

    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()

    defineProps<{
        embed: boolean;
    }>()

    // A row is the flow's trigger definition merged with its scheduler state, which is absent until
    // the trigger has been evaluated; `inputs` (Schedule) and `key` (Webhook) come from trigger
    // plugin subclasses, which AbstractTrigger does not model.
    type TriggerRow = AbstractTrigger & Partial<ApiTriggerState> & {
        sourceDisabled: boolean;
        inputs?: Record<string, unknown>;
        key?: string;
    }

    /** The part of the KsDataTable instance this table drives. */
    interface TriggersDataTable {
        selection: TriggerControllerApiTriggerId[];
        toggleAllUnselected: () => void;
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
    const isOpen = ref(false)
    const triggers = ref<ApiTriggerState[]>([])
    const isBackfillOpen = ref(false)
    const selectedTrigger = ref<TriggerRow | undefined>()

    // kept out of `backfill` so it never leaks into the submitted payload (cleanBackfill spreads backfill)
    const backfillInputsNoDefault = ref<Record<string, unknown>>({})

    const isBackfillDirty = computed(() => !!(
        backfill.value.start ||
        backfill.value.end ||
        Object.keys(backfillInputsNoDefault.value).length > 0 ||
        backfill.value.labels.some(label => label.key || label.value)
    ))
    const triggerId = ref<string | undefined>()

    const reloadLogs = ref<number | undefined>()

    const DATE_COLUMNS: readonly string[] = ["lastTriggeredDate", "nextEvaluationDate", "evaluatedAt"]

    const optionalColumns = computed<ColumnConfig[]>(() => [
        {
            label: t("type"),
            prop: "type",
            default: true,
            minWidth: 150,
        },
        {
            label: t("execution id"),
            prop: "executionId",
            default: true,
            minWidth: 100,
        },
        {
            label: t("last trigger date"),
            prop: "lastTriggeredDate",
            default: true,
            minWidth: 150,
        },
        {
            label: t("next evaluation date"),
            prop: "nextEvaluationDate",
            default: true,
            minWidth: 150,
        },
        {
            label: t("last evaluation date"),
            prop: "evaluatedAt",
            default: true,
            minWidth: 150,
        },
        {
            label: t("state updated date"),
            prop: "updatedAt",
            default: false,
            minWidth: 150,
        },
    ])

    const {
        visibleColumns: displayColumns,
        updateVisibleColumns,
    } = useTableColumns({
        columns: optionalColumns.value,
        storageKey: storageKeys.DISPLAY_TRIGGERS_COLUMNS,
        initialVisibleColumns: optionalColumns.value.filter(col => col.default).map(col => col.prop),
    })

    const visibleColumns = computed(() =>
        displayColumns.value
            .map((prop: string) => optionalColumns.value.find(c => c.prop === prop))
            .filter(Boolean) as ColumnConfig[],
    )

    const updateDisplayColumns = (newColumns: string[]) => updateVisibleColumns(newColumns)

    const expandedRowKeys = computed<string[]>(() =>
        triggersWithType.value
            .filter(row => !!row.backfill)
            .map(row => row.id),
    )

    const toast = useToast()
    const authStore = useAuthStore()
    const flowStore = useFlowStore()

    const query = computed(() => {
        return Array.isArray(route.query?.["filters[q][EQUALS]"]) ? route.query["filters[q][EQUALS]"][0] : route.query?.["filters[q][EQUALS]"]
    })

    const modalData = computed<Record<string, unknown>>(() => {
        const trigger = triggersWithType.value.find(row => row.triggerId === triggerId.value)
        if (!trigger) return {}
        return Object
            .entries(trigger)
            .filter(([key]) => !["tenantId", "namespace", "flowId", "flowRevision", "triggerId", "description"].includes(key))
            .reduce<Record<string, unknown>>((map, [key, value]) => {
                map[key] = value
                return map
            }, {})
    })

    const publishedRevision = ref<FlowRevision>()
    const liveFlow = computed(() => flowStore.flow?.draft ? publishedRevision.value : flowStore.flow)
    const draftKey = computed(() => {
        const flow = flowStore.flow
        return flow?.draft ? `${flow.namespace}/${flow.id}/${flow.revision}` : undefined
    })

    watch(draftKey, async key => {
        publishedRevision.value = undefined
        const flow = flowStore.flow
        if (!key || !flow) return
        const revisions = await flowStore.loadRevisions({namespace: flow.namespace, id: flow.id, store: false})
        if (draftKey.value !== key) return
        publishedRevision.value = revisions.findLast(revision => !revision.draft)
        loadData()
    }, {immediate: true})

    const triggerDefinition = computed(() =>
        liveFlow.value?.triggers?.find(trigger => trigger.id === triggerId.value),
    )

    const triggersWithType = computed<TriggerRow[]>(() => {
        const flowTriggers = liveFlow.value?.triggers
        if (!flowTriggers) return []

        const rows = flowTriggers.map(trigger => ({
            ...trigger,
            ...triggers.value.find(state => state.triggerId === trigger.id),
            // After the state spread: the live flow is authoritative for the definition flag, while the
            // state carries a mirror of it that is only refreshed when a trigger event is processed.
            sourceDisabled: trigger.disabled ?? false,
        }))

        const search = query.value
        return search ? rows.filter(row => row.id.includes(search)) : rows
    })

    type BackfillRequest = TriggerControllerApiCreateBackfillRequest["backfill"]

    const cleanBackfill = computed<BackfillRequest | undefined>(() => {
        const {start} = backfill.value
        if (!start) return undefined
        const labels = backfill.value.labels.filter((label): label is Label => Boolean(label.key && label.value))
        return {
            start: start.toISOString(),
            end: backfill.value.end?.toISOString(),
            // the spec models the endpoint's Map<String, Object> inputs as a map of maps
            inputs: normalizeInputValues(flattenInputs(flowStore.flow?.inputs), backfill.value.inputs ?? {}) as BackfillRequest["inputs"],
            labels: labels.length ? labels : undefined,
        }
    })

    const checkBackfill = computed(() => {
        const {start, end, inputs, labels} = backfill.value

        if (!start) {
            return true
        }
        if (end && start > end) {
            return true
        }
        if (hasMissingRequiredInputs(flowStore.flow?.inputs, inputs)) {
            return true
        }

        return labels.some(label => Boolean(label.key) !== Boolean(label.value))
    })

    const userCan = (act?: string) => {
        if (!flowStore.flow) return false
        return authStore.user?.isAllowed(resource.TRIGGER, act ? act : action.VIEW, flowStore.flow?.namespace)
    }

    // The Executions tab itself is gated on EXECUTION:VIEW (isFlowTabAllowed), so the link to it is too.
    const canViewExecutions = computed(() =>
        Boolean(authStore.user?.isAllowed(resource.EXECUTION, action.VIEW, flowStore.flow?.namespace)),
    )

    const loadData = () => {
        const flow = flowStore.flow
        if(!triggersWithType.value.length || !flow) return

        searchTriggersForFlow({namespace: flow.namespace, flowId: flow.id, size: triggersWithType.value.length, q: query.value})
            .then(trigs => triggers.value = trigs.results)
            .then(() => reloadLogs.value = Math.random())
    }

    // The identity the trigger endpoints address a row by: a trigger with no state row yet carries
    // only its definition id, and its namespace and flow are the ones being viewed.
    const triggerIdentity = (row: TriggerRow) => ({
        namespace: row.namespace ?? flowStore.flow?.namespace ?? "",
        flowId: row.flowId ?? flowStore.flow?.id ?? "",
        triggerId: row.triggerId ?? row.id,
    })

    const setBackfillModal = (trigger: TriggerRow | null, bool: boolean) => {
        if (bool) {
            backfill.value = {start: null, end: null, inputs: null, labels: []}
            backfillInputsNoDefault.value = {}
        }
        isBackfillOpen.value = bool
        selectedTrigger.value = trigger ?? undefined
    }

    const loadDataAfterAction = () => loadData()

    const postBackfill = () => {
        const trigger = selectedTrigger.value
        const request = cleanBackfill.value
        if (!trigger || !request) return

        const identity = triggerIdentity(trigger)
        TriggersAPI.createBackfill({...identity, backfill: request})
            .then(() => {
                toast.saved(identity.triggerId)
                setBackfillModal(null, false)
                backfill.value = {start: null, end: null, inputs: null, labels: []}
                loadDataAfterAction()
            })
    }

    const pauseBackfill = (trigger: TriggerRow) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.pauseBackfill(identity)
            .then(() => {
                toast.saved(identity.triggerId)
                loadDataAfterAction()
            })
    }

    const unpauseBackfill = (trigger: TriggerRow) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.unpauseBackfill(identity)
            .then(() => {
                toast.saved(identity.triggerId)
                loadDataAfterAction()
            })
    }

    const deleteBackfill = (trigger: TriggerRow) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.deleteBackfill(identity)
            .then(() => {
                toast.success(t("delete backfill success", {id: identity.triggerId}))
                loadDataAfterAction()
            })
    }

    const isEnableDialogOpen = ref(false)
    // The schedule trigger being enabled; null when enabling the bulk selection.
    const enableDialogTrigger = ref<TriggerRow | null>(null)

    const isScheduleTrigger = (row?: TriggerRow) => row?.kind === "SCHEDULE" || isSchedule(row?.type)

    // A trigger the scheduler does not evaluate never reads the stored disabled flag, so the API refuses to
    // toggle it: it can only be disabled in the flow source.
    const notToggleableReason = (row: TriggerRow): string | undefined => {
        if (row.sourceDisabled) return t("trigger disabled")
        if (row.kind === "UNSCHEDULED") return t("trigger not toggleable")
        return undefined
    }

    const setDisabled = (trigger: TriggerRow, value: boolean) => {
        if (value && isScheduleTrigger(trigger)) {
            enableDialogTrigger.value = trigger
            isEnableDialogOpen.value = true
            return
        }
        doSetDisabled(trigger, !value)
    }

    const doSetDisabled = (trigger: TriggerRow, disabled: boolean, recoverMissedSchedules?: boolean) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.disableTriggerById({...identity, disabled, recoverMissedSchedules})
            .then(() => {
                toast.saved(identity.triggerId)
                loadDataAfterAction()
            })
    }

    const onEnableDialogConfirm = (recoverMissedSchedules?: boolean) => {
        if (enableDialogTrigger.value) {
            doSetDisabled(enableDialogTrigger.value, false, recoverMissedSchedules)
        } else {
            runBulk(
                () => TriggersAPI.disabledTriggersByIds({triggers: selection.value, disabled: false, recoverMissedSchedules}),
                "bulk success disabled status.false",
                t("enable"),
                toggleableSelectionCount.value,
            )
        }
    }

    const unlock = (trigger: TriggerRow) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.unlockTrigger(identity).then(() => {
            toast.saved(identity.triggerId)
            loadDataAfterAction()
        })
    }

    const restart = (trigger: TriggerRow) => {
        const identity = triggerIdentity(trigger)
        TriggersAPI.restartTrigger(identity).then(() => {
            toast.saved(identity.triggerId)
            loadDataAfterAction()
        })
    }

    const openDetails = (row: TriggerRow) => {
        triggerId.value = row.id
        isOpen.value = true
    }

    // Every execution created by this trigger: the flow executions tab, pre-filtered on the trigger id.
    const triggerExecutionsRoute = (row: TriggerRow) => {
        const identity = triggerIdentity(row)
        return {
            name: `${FLOW_PARENT_ROUTE}/executions`,
            params: {tenant: route.params?.tenant, namespace: identity.namespace, id: identity.flowId},
            query: {"filters[triggerId][EQUALS]": identity.triggerId},
        }
    }

    const tourStore = useProductTourStore()
    const testEventTarget = ref<TestEventTarget | null>(null)
    const isTestEventOpen = ref(false)

    // Gated on execution-create: a test event creates a real execution.
    const canSendTestEvent =(row: TriggerRow) =>
        row?.type === WEBHOOK_TRIGGER_TYPE
        && Boolean(row?.key)
        && Boolean(authStore.user?.isAllowed(resource.EXECUTION, action.CREATE, flowStore.flow?.namespace))

    const sendTestEvent = (row: TriggerRow) => {
        testEventTarget.value = {...triggerIdentity(row), key: row.key ?? ""}
        isTestEventOpen.value = true
    }

    const onTestEventSent =(result: {executionId?: string}) => {
        if (!tourStore.isGuidedActive || !result?.executionId) return
        tourStore.setTourState({
            eventExecutionId: result.executionId,
            lastExecutionId: result.executionId,
        })
    }

    const dataTable = useTemplateRef<TriggersDataTable>("dataTable")
    const canCheck = computed<boolean>(() => userCan(action.UPDATE) ?? false)
    const selection = computed<TriggerControllerApiTriggerId[]>(() => dataTable.value?.selection ?? [])
    const selectionMapper = (row: TriggerRow): TriggerControllerApiTriggerId => ({
        namespace: row.namespace,
        flowId: row.flowId,
        triggerId: row.triggerId ?? row.id,
    })

    const runBulk = (promiseFactory: () => Promise<ApiAsyncOperationResponse>, successKey: string, actionLabel: string, expected?: number) => {
        const target = expected ?? selection.value.length
        return promiseFactory()
            .then(response => {
                // totalItems is what the API actually submitted, which is short of the target whenever it
                // skipped rows it cannot act on -- a bulk action that did nothing at all must not report success.
                const submitted = response.totalItems ?? 0
                if (submitted === 0) {
                    toast.warning(t("bulk none applied"))
                } else if (submitted < target) {
                    toast.warning(t("bulk partially applied", {count: submitted, requested: target}))
                } else {
                    toast.success(t(successKey, {count: submitted}))
                }
                dataTable.value?.toggleAllUnselected()
                loadDataAfterAction()
            })
            .catch((error: unknown) => {
                toast.error(`${actionLabel}: ${error instanceof Error ? error.message : t("error")}`)
                console.error(error)
            })
    }

    const bulkSetDisabled = (disabled: boolean) => {
        if (!disabled && selection.value.some(sel => isScheduleTrigger(findRowBySelection(sel)))) {
            enableDialogTrigger.value = null
            isEnableDialogOpen.value = true
            return
        }
        const confirmKey = disabled ? "bulk disabled status.true" : "bulk disabled status.false"
        const successKey = disabled ? "bulk success disabled status.true" : "bulk success disabled status.false"
        const actionLabel = disabled ? t("disable") : t("enable")
        const message = notToggleableSelectionCount.value
            ? t(confirmKey, {count: toggleableSelectionCount.value})
                + "<br><br><strong>" + t("bulk not toggleable warning", {count: notToggleableSelectionCount.value}) + "</strong>"
            : t(confirmKey, {count: toggleableSelectionCount.value})
        toast.confirm(
            message,
            () => runBulk(
                () => TriggersAPI.disabledTriggersByIds({triggers: selection.value, disabled}),
                successKey,
                actionLabel,
                toggleableSelectionCount.value,
            ),
        )
    }

    const findRowBySelection = (sel: TriggerControllerApiTriggerId) =>
        triggersWithType.value.find(row => (row.triggerId ?? row.id) === sel.triggerId)

    // The API skips the triggers the scheduler does not evaluate on a bulk enable/disable, so counting the
    // whole selection would announce a change to rows that will not be touched.
    const notToggleableSelectionCount = computed<number>(() =>
        selection.value.filter(sel => findRowBySelection(sel)?.kind === "UNSCHEDULED").length,
    )

    const toggleableSelectionCount = computed<number>(() => selection.value.length - notToggleableSelectionCount.value)

    const bulkUnlock = () => {
        toast.confirm(
            t("bulk unlock", {count: selection.value.length}),
            () => runBulk(
                () => TriggersAPI.unlockTriggersByIds({body: selection.value}),
                "bulk success unlock",
                t("unlock"),
            ),
        )
    }

    const isSchedule = (type?: string) => {
        return type === "io.kestra.plugin.core.trigger.Schedule"
    }

    const hasTrigger = (row: TriggerRow) => {
        return triggers.value.some(state => state.triggerId === row.id)
    }

    const addNewTrigger = () => {
        if (!flowStore.flow) return
        router.push({
            name: "flows/update/edit",
            params: {
                tenant: route.params?.tenant,
                namespace: flowStore.flow?.namespace,
                id: flowStore.flow?.id,
            },
            query: {
                createTrigger: "true",
            },
        })
    }

    onMounted(() => {
        loadData()
    })

    watch(route, (newValue, oldValue) => {
        if (oldValue.name === newValue.name && !isDeepEqual(newValue.query, oldValue.query)) {
            loadData()
        }
    })
</script>

<style scoped>
    .trigger-blocked-icon {
        margin-left: var(--ks-spacing-1);
        vertical-align: middle;
    }

/* The parent flow tab strips horizontal padding when a data table is present */
/* (full-width-table behaviour); restore the standard gutter for this tab. */
.triggers-tab {
    padding-inline: var(--ks-spacing-5);
}

.row-actions-cell {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: var(--ks-spacing-1);
}

.identifier {
    overflow-wrap: normal;
    word-break: normal;
}

.execution-cell {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
}

.pickers {
    display: flex;
    justify-content: space-between;

    .small-picker {
        width: 49%;
    }
}

.backfill-tag {
    text-transform: uppercase;
}

.trigger-logs {
    margin: var(--ks-spacing-4);
}

.add-trigger {
    margin-top: var(--ks-spacing-5);
}

.add-trigger-button {
    border: 0;
    padding: var(--ks-spacing-4);
}
</style>
