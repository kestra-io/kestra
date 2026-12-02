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
            :defaultSort="{prop: 'triggerId', order: 'ascending'}"
            :rowKey="(row: any) => row.id"
            :expandRowKeys="expandedRowKeys"
            :rowClassName="(arg: any) => arg.row?.backfill ? 'force-expanded' : ''"
            :selectable="canCheck"
            :selectionMapper="selectionMapper"
        >
            <template #bulk-actions>
                <KsButton @click="bulkSetDisabled(false)">{{ $t("enable") }}</KsButton>
                <KsButton @click="bulkSetDisabled(true)">{{ $t("disable") }}</KsButton>
                <KsButton @click="bulkUnlock()">{{ $t("unlock") }}</KsButton>
                <KsButton v-if="userCan(action.DELETE)" @click="bulkDelete()">{{ $t("delete triggers") }}</KsButton>
            </template>

            <KsTableColumn type="expand">
                <template #default="props">
                    <BackfillBanner
                        v-if="props.row.backfill"
                        :row="props.row"
                        @pause="pauseBackfill(props.row)"
                        @resume="unpauseBackfill(props.row)"
                        @stop="deleteBackfill(props.row)"
                    />
                    <LogsWrapper class="m-3" :filters="{...props.row, triggerId: props.row.id}" purgeFilters :withCharts="false" :reloadLogs embed />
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
                            v-else-if="!scope.row.nextEvaluationDate"
                            type="warning"
                            size="small"
                            effect="light"
                        >
                            {{ $t("datepicker.never") }}
                        </KsTag>
                        <KsDateAgo v-else :inverted="true" :date="scope.row.nextEvaluationDate" />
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
                                v-if="scope.row.executionId && scope.row.namespace && scope.row.flowId"
                                :to="{name: 'executions/update', params: {tenant: route.params?.tenant, namespace: scope.row.namespace, flowId: scope.row.flowId, id: scope.row.executionId}}"
                            >
                                <KsId :value="scope.row.executionId" :shrink="true" />
                            </router-link>
                            <KsIconButton
                                v-if="canViewExecutions"
                                data-test="trigger-executions-link"
                                :tooltip="$t('executions')"
                                :to="triggerExecutionsRoute(scope.row)"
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
                            :icon="CalendarCollapseHorizontalOutline"
                            @click="setBackfillModal(scope.row, true)"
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
                        v-if="hasTrigger(scope.row)"
                        :content="$t('trigger disabled')"
                        :disabled="!scope.row.sourceDisabled"
                    >
                        <!-- update:modelValue (not change) keeps the switch prop-controlled: the knob only
                             moves when the row data changes, so cancelling the enable dialog leaves it intact. -->
                        <KsSwitch
                            :modelValue="!(scope.row.disabled || scope.row.sourceDisabled)"
                            @update:modelValue="(value: string | number | boolean | undefined) => setDisabled(scope.row, Boolean(value))"
                            inlinePrompt
                            class="switch-text"
                            :disabled="scope.row.sourceDisabled"
                        />
                    </KsTooltip>
                </template>
            </KsTableColumn>

            <KsTableColumn columnKey="row-actions" className="row-action" fixed="right">
                <template #default="scope">
                    <div class="row-actions-cell">
                        <KsTooltip v-if="canSendTestEvent(scope.row)" :content="$t('test_event.button')">
                            <KsButton
                                data-onboarding-target="trigger-test-event-button"
                                link
                                size="small"
                                :icon="FlashOutline"
                                :aria-label="$t('test_event.button')"
                                @click="sendTestEvent(scope.row)"
                            />
                        </KsTooltip>
                        <KsDropdown trigger="click" placement="bottom-end">
                            <KsButton
                                :icon="DotsVertical"
                                link
                                size="small"
                                :aria-label="$t('actions')"
                            />
                            <template #dropdown>
                                <KsDropdownMenu>
                                    <KsDropdownItem @click="openDetails(scope.row)">
                                        <TextSearch class="mr-1" />
                                        {{ $t("details") }}
                                    </KsDropdownItem>
                                    <KsDropdownItem
                                        v-if="userCan(action.RESTART)"
                                        :disabled="!scope.row.locked"
                                        @click="restart(scope.row)"
                                    >
                                        <Restart class="mr-1" />
                                        {{ $t("restart") }}
                                    </KsDropdownItem>
                                    <KsDropdownItem
                                        v-if="userCan(action.UNLOCK) && scope.row.kind !== 'REALTIME'"
                                        :disabled="!scope.row.locked"
                                        @click="unlock(scope.row)"
                                    >
                                        <LockOff class="mr-1" />
                                        {{ $t("unlock") }}
                                    </KsDropdownItem>
                                    <KsDropdownItem
                                        v-if="userCan(action.DELETE)"
                                        divided
                                        class="danger"
                                        @click="confirmDeleteTrigger(scope.row)"
                                    >
                                        <Delete class="mr-1" />
                                        {{ $t("delete") }}
                                    </KsDropdownItem>
                                </KsDropdownMenu>
                            </template>
                        </KsDropdown>
                    </div>
                </template>
            </KsTableColumn>
        </KsDataTable>

        <div v-if="triggersWithType.length" class="mt-4">
            <KsButton
                @click="addNewTrigger"
                :icon="Plus"
                class="border-0 p-3"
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
        v-model="isBackfillOpen"
        destroyOnClose
        :appendToBody="true"
        :beforeClose="beforeBackfillClose"
        scrollable
        large
    >
        <template #header>
            <span v-html="$t('backfill executions')" />
        </template>
        <KsForm :model="backfill" labelPosition="top">
            <div class="pickers">
                <div class="small-picker">
                    <KsFormItem :label="$t('start date')">
                        <KsDatePicker
                            v-model="backfill.start"
                            type="datetime"
                            :placeholder="$t('start date')"
                            :disabledDate="(time: Date): boolean => new Date() < time || !!(backfill.end && time > backfill.end)"
                        />
                    </KsFormItem>
                </div>
                <div class="small-picker">
                    <KsFormItem :label="$t('end date')">
                        <KsDatePicker
                            v-model="backfill.end"
                            type="datetime"
                            :placeholder="$t('end date')"
                            :disabledDate="(time: Date): boolean => new Date() < time || !!(backfill.start && backfill.start > time)"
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
        :count="enableDialogTrigger ? undefined : selection.length"
        @confirm="onEnableDialogConfirm"
    />

    <KsDrawer
        v-if="isOpen"
        v-model="isOpen"
    >
        <template #header>
            <code>{{ triggerId }}</code>
        </template>

        <KsMarkdown v-if="triggerDefinition && (triggerDefinition as any).description" :content="(triggerDefinition as any).description" />
        <Vars :data="modalData" />
    </KsDrawer>
</template>

<script setup lang="ts">
    import {useI18n} from "vue-i18n"
    import _isEqual from "lodash/isEqual"
    import {useRoute, useRouter} from "vue-router"
    import {ref, computed, watch, onMounted, useTemplateRef} from "vue"

    import Plus from "vue-material-design-icons/Plus.vue"
    import Delete from "vue-material-design-icons/Delete.vue"
    import DotsVertical from "vue-material-design-icons/DotsVertical.vue"
    import LockOff from "vue-material-design-icons/LockOff.vue"
    import Restart from "vue-material-design-icons/Restart.vue"
    import TextSearch from "vue-material-design-icons/TextSearch.vue"
    import FlashOutline from "vue-material-design-icons/FlashOutline.vue"
    import AlertCircle from "vue-material-design-icons/AlertCircle.vue"
    import FormatListBulleted from "vue-material-design-icons/FormatListBulleted.vue"
    import CalendarCollapseHorizontalOutline from "vue-material-design-icons/CalendarCollapseHorizontalOutline.vue"

    import {KsDataTable, KsDropdown, KsDropdownMenu, KsDropdownItem, KsFilter as KSFilter, KsIcon, KsIconButton, KsMarkdown, KsTag, KsTooltip} from "@kestra-io/design-system"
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

    import {useFlowStore, type Flow} from "../../stores/flow"
    import {useAuthStore} from "override/stores/auth"
    import * as TriggersAPI from "@kestra-io/kestra-sdk/triggers"
    import {blockerMessage, searchTriggersForFlow} from "../../utils/triggers"
    import {useProductTourStore} from "../../stores/productTour"
    import TestEventDialog, {type TestEventTarget} from "./TestEventDialog.vue"
    import BreakableText from "../BreakableText"
    import {WEBHOOK_TRIGGER_TYPE} from "../../utils/webhook"

    import {type ColumnConfig, useTableColumns} from "../../composables/useTableColumns"
    import {useDiscardGuard} from "../../composables/useDiscardGuard"
    import {useTriggerFilter} from "../filter/configurations"
    import {FLOW_PARENT_ROUTE} from "./flowTabs"

    const triggerFilter = useTriggerFilter()

    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()

    defineProps<{
        embed: boolean;
    }>()

    const backfill = ref({
        start: null as Date | null,
        end: null as Date | null,
        inputs: null as any,
        labels: [] as any[],
    })
    const isOpen = ref(false)
    const triggers = ref<any[]>([])
    const isBackfillOpen = ref(false)
    const selectedTrigger = ref<any>(null)

    // kept out of `backfill` so it never leaks into the submitted payload (cleanBackfill spreads backfill)
    const backfillInputsNoDefault = ref<Record<string, unknown>>({})

    const {guardedClose: guardBackfillClose} = useDiscardGuard(() => !!(
        backfill.value.start ||
        backfill.value.end ||
        Object.keys(backfillInputsNoDefault.value).length > 0 ||
        backfill.value.labels?.some((label: any) => label.key || label.value)
    ))
    const beforeBackfillClose = (done: () => void) => guardBackfillClose(() => done())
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

    const expandedRowKeys = computed(() =>
        triggersWithType.value
            .filter((row: any) => !!row.backfill)
            .map((row: any) => row.id),
    )

    const toast = useToast()
    const authStore = useAuthStore()
    const flowStore = useFlowStore()

    const query = computed(() => {
        return Array.isArray(route.query?.["filters[q][EQUALS]"]) ? route.query["filters[q][EQUALS]"][0] : route.query?.["filters[q][EQUALS]"]
    })

    const modalData = computed(() => {
        const filtered = triggersWithType.value.filter((trigger: any) => trigger?.triggerId === triggerId.value)
        if (!filtered.length) return {}
        return Object
            .entries(filtered[0])
            .filter(([key]) => !["tenantId", "namespace", "flowId", "flowRevision", "triggerId", "description"].includes(key))
            .reduce(
                (map, currentValue) => {
                    map[currentValue[0]] = currentValue[1]
                    return map
                },
                {} as any,
            )
    })

    const publishedRevision = ref<Flow>()
    const liveFlow = computed(() => flowStore.flow?.draft ? publishedRevision.value : flowStore.flow)
    const draftKey = computed(() => {
        const flow = flowStore.flow
        return flow?.draft ? `${flow.namespace}/${flow.id}/${flow.revision}` : undefined
    })

    watch(draftKey, async key => {
        publishedRevision.value = undefined
        const flow = flowStore.flow
        if (!key || !flow) return
        const revisions: Flow[] = await flowStore.loadRevisions({namespace: flow.namespace, id: flow.id, store: false})
        if (draftKey.value !== key) return
        publishedRevision.value = revisions.findLast(revision => !revision.draft)
        loadData()
    }, {immediate: true})

    const triggerDefinition = computed(() => {
        if (!liveFlow.value?.triggers) return undefined
        return liveFlow.value.triggers.find((trigger: any) => trigger.id === triggerId.value)
    })

    const triggersWithType = computed(() => {
        if(!liveFlow.value?.triggers) return []

        let flowTriggers = liveFlow.value?.triggers
        if (flowTriggers) {
            const trigs = flowTriggers.map((flowTrigger: any) => {
                let pollingTrigger = triggers.value.find((trigger: any) => trigger.triggerId === flowTrigger.id)
                // After the state spread: the live flow is authoritative for the definition flag, while the
                // state carries a mirror of it that is only refreshed when a trigger event is processed.
                return {...flowTrigger, ...pollingTrigger, sourceDisabled: flowTrigger.disabled ?? false}
            })

            return !query.value ? trigs : trigs.filter((trigger: any) => trigger?.id?.includes(query.value))
        }
        return triggers.value
    })

    const cleanBackfill = computed(() => {
        const labels = backfill.value.labels?.filter((label: any) => label.key && label.value)
        return {...backfill.value, labels: labels?.length ? labels : null}
    })

    const checkBackfill = computed(() => {
        if (!backfill.value.start) {
            return true
        }
        if (backfill.value.end && backfill.value.start > backfill.value.end) {
            return true
        }
        if (flowStore.flow?.inputs) {
            const requiredInputs = flowStore.flow?.inputs.map((input: any) => input.required !== false ? input.id : null).filter((i: any) => i !== null)

            if (requiredInputs.length > 0) {
                if (!backfill.value.inputs) {
                    return true
                }
                const fillInputs = Object.keys(backfill.value.inputs).filter((i: string) => {
                    const value = backfill.value.inputs[i]
                    // a cleared field sends "" or [], which is no value either
                    return value !== null && value !== undefined && value !== "" && !(Array.isArray(value) && value.length === 0)
                })
                if (requiredInputs.sort().join(",") !== fillInputs.sort().join(",")) {
                    return true
                }
            }
        }
        if (backfill.value.labels?.length > 0) {
            for (let label of backfill.value.labels) {
                if ((label.key && !label.value) || (!label.key && label.value)) {
                    return true
                }
            }
        }
        return false
    })

    const userCan = (act: any) => {
        if (!flowStore.flow) return false
        return authStore.user?.isAllowed(resource.TRIGGER, act ? act : action.VIEW, flowStore.flow?.namespace)
    }

    // The Executions tab itself is gated on EXECUTION:VIEW (isFlowTabAllowed), so the link to it is too.
    const canViewExecutions = computed(() =>
        Boolean(authStore.user?.isAllowed(resource.EXECUTION, action.VIEW, flowStore.flow?.namespace)),
    )

    const loadData = () => {
        if(!triggersWithType.value.length || !flowStore.flow) return

        searchTriggersForFlow({namespace: flowStore.flow?.namespace, flowId: flowStore.flow?.id, size: triggersWithType.value.length, q: query.value})
            .then((trigs: any) => triggers.value = trigs.results)
            .then(() => reloadLogs.value = Math.random())
    }

    const setBackfillModal = (trigger: any, bool: boolean) => {
        if (bool) {
            backfill.value = {start: null, end: null, inputs: null, labels: []}
            backfillInputsNoDefault.value = {}
        }
        isBackfillOpen.value = bool
        selectedTrigger.value = trigger
    }

    const loadDataAfterAction = () => loadData()

    const postBackfill = () => {
        const trigger = selectedTrigger.value as any
        TriggersAPI.createBackfill({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            triggerId: trigger.triggerId,
            backfill: cleanBackfill.value as any,
        })
            .then(() => {
                toast.saved(selectedTrigger.value?.triggerId)
                setBackfillModal(null, false)
                backfill.value = {
                    start: null,
                    end: null,
                    inputs: null,
                    labels: [],
                }
                loadDataAfterAction()
            })
    }

    const pauseBackfill = (trigger: any) => {
        TriggersAPI.pauseBackfill(trigger)
            .then(() => {
                toast.saved(trigger.triggerId)
                loadDataAfterAction()
            })
    }

    const unpauseBackfill = (trigger: any) => {
        TriggersAPI.unpauseBackfill(trigger)
            .then(() => {
                toast.saved(trigger.triggerId)
                loadDataAfterAction()
            })
    }

    const deleteBackfill = (trigger: any) => {
        TriggersAPI.deleteBackfill(trigger)
            .then(() => {
                toast.saved(trigger.triggerId)
                loadDataAfterAction()
            })
    }

    const isEnableDialogOpen = ref(false)
    // The schedule trigger being enabled; null when enabling the bulk selection.
    const enableDialogTrigger = ref<any>(null)

    const isScheduleTrigger = (row: any) => row?.kind === "SCHEDULE" || isSchedule(row?.type)

    const setDisabled = (trigger: any, value: boolean) => {
        if (value && isScheduleTrigger(trigger)) {
            enableDialogTrigger.value = trigger
            isEnableDialogOpen.value = true
            return
        }
        doSetDisabled(trigger, !value)
    }

    const doSetDisabled = (trigger: any, disabled: boolean, recoverMissedSchedules?: boolean) => {
        TriggersAPI.disableTriggerById({...trigger, disabled, recoverMissedSchedules})
            .then(() => {
                toast.saved(trigger.triggerId)
                loadDataAfterAction()
            })
    }

    const onEnableDialogConfirm = (recoverMissedSchedules?: boolean) => {
        if (enableDialogTrigger.value) {
            doSetDisabled(enableDialogTrigger.value, false, recoverMissedSchedules)
        } else {
            runBulk(
                () => TriggersAPI.disabledTriggersByIds({triggers: selection.value, disabled: false, recoverMissedSchedules} as Parameters<typeof TriggersAPI.disabledTriggersByIds>[0]),
                "bulk success disabled status.false",
                t("enable"),
            )
        }
    }

    const unlock = (trigger: any) => {
        TriggersAPI.unlockTrigger({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            triggerId: trigger.triggerId,
        }).then(() => {
            toast.saved(trigger.triggerId)
            loadDataAfterAction()
        })
    }

    const restart = (trigger: any) => {
        TriggersAPI.restartTrigger({
            namespace: trigger.namespace,
            flowId: trigger.flowId,
            triggerId: trigger.triggerId,
        }).then(() => {
            toast.saved(trigger.triggerId)
            loadDataAfterAction()
        })
    }

    const openDetails = (row: any) => {
        triggerId.value = row.id
        isOpen.value = true
    }

    // Every execution created by this trigger: the flow executions tab, pre-filtered on the trigger id.
    const triggerExecutionsRoute = (row: {namespace?: string; flowId?: string; triggerId?: string; id: string}) => ({
        name: `${FLOW_PARENT_ROUTE}/executions`,
        params: {
            tenant: route.params?.tenant,
            namespace: row.namespace ?? flowStore.flow?.namespace ?? "",
            id: row.flowId ?? flowStore.flow?.id ?? "",
        },
        query: {"filters[triggerId][EQUALS]": row.triggerId ?? row.id},
    })

    const tourStore = useProductTourStore()
    const testEventTarget = ref<TestEventTarget | null>(null)
    const isTestEventOpen = ref(false)

    // Gated on execution-create: a test event creates a real execution.
    const canSendTestEvent =(row: any) =>
        row?.type === WEBHOOK_TRIGGER_TYPE
        && Boolean(row?.key)
        && Boolean(authStore.user?.isAllowed(resource.EXECUTION, action.CREATE, flowStore.flow?.namespace))

    const sendTestEvent = (row: any) => {
        testEventTarget.value = {
            namespace: row.namespace ?? flowStore.flow?.namespace ?? "",
            flowId: row.flowId ?? flowStore.flow?.id ?? "",
            triggerId: row.triggerId ?? row.id,
            key: row.key,
        }
        isTestEventOpen.value = true
    }

    const onTestEventSent =(result: {executionId?: string}) => {
        if (!tourStore.isGuidedActive || !result?.executionId) return
        tourStore.setTourState({
            eventExecutionId: result.executionId,
            lastExecutionId: result.executionId,
        })
    }

    const dataTable = useTemplateRef<any>("dataTable")
    const canCheck = computed<boolean>(() => userCan(action.UPDATE) ?? false)
    const selection = computed<any[]>(() => dataTable.value?.selection ?? [])
    const selectionMapper = (row: any) => ({
        namespace: row.namespace,
        flowId: row.flowId,
        triggerId: row.triggerId ?? row.id,
    })

    const runBulk = (promiseFactory: () => Promise<any>, successKey: string, actionLabel: string) => {
        return promiseFactory()
            .then((d: any) => {
                toast.success(t(successKey, {count: d?.count}))
                dataTable.value?.toggleAllUnselected()
                loadDataAfterAction()
            })
            .catch((error: unknown) => {
                toast.error(`${actionLabel}: ${(error as any)?.message ?? t("error")}`)
                console.error(error)
            })
    }

    const bulkSetDisabled = (disabled: boolean) => {
        if (!disabled && selection.value.some((sel: any) => isScheduleTrigger(findRowBySelection(sel)))) {
            enableDialogTrigger.value = null
            isEnableDialogOpen.value = true
            return
        }
        const confirmKey = disabled ? "bulk disabled status.true" : "bulk disabled status.false"
        const successKey = disabled ? "bulk success disabled status.true" : "bulk success disabled status.false"
        const actionLabel = disabled ? t("disable") : t("enable")
        toast.confirm(
            t(confirmKey, {count: selection.value.length}),
            () => runBulk(
                () => TriggersAPI.disabledTriggersByIds({triggers: selection.value, disabled}),
                successKey,
                actionLabel,
            ),
        )
    }

    const findRowBySelection = (sel: any) =>
        triggersWithType.value.find((row: any) => (row.triggerId ?? row.id) === sel.triggerId)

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

    const bulkDelete = () => {
        toast.confirm(
            t("bulk delete triggers", {count: selection.value.length}),
            () => runBulk(
                () => TriggersAPI.deleteTriggersByIds({body: selection.value}),
                "bulk success delete triggers",
                t("delete triggers"),
            ),
            "warning",
        )
    }

    const confirmDeleteTrigger = (row: any) => {
        toast.confirm(
            t("delete trigger confirmation", {id: row.id}),
            () => TriggersAPI.deleteTrigger({
                namespace: row.namespace,
                flowId: row.flowId,
                triggerId: row.triggerId ?? row.id,
            }).then(() => {
                toast.success(t("delete trigger success", {id: row.id}))
                loadDataAfterAction()
            }).catch((error: unknown) => {
                toast.error(t("delete trigger error", {id: row.id}))
                console.error(error)
            }),
            "warning",
        )
    }

    const isSchedule = (type: string) => {
        return type === "io.kestra.plugin.core.trigger.Schedule"
    }

    const hasTrigger = (trigger: any) => {
        return triggers.value.map((trigg: any) => trigg?.triggerId).includes(trigger?.id)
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
        if (oldValue.name === newValue.name && !_isEqual(newValue.query, oldValue.query)) {
            loadData()
        }
    })
</script>

<style lang="scss" scoped>
.trigger-blocked-icon {
    margin-left: var(--ks-spacing-1);
    vertical-align: middle;
}

// The parent flow tab strips horizontal padding when a data table is present
// (full-width-table behaviour); restore the standard gutter for this tab.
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

:deep(tr.force-expanded .kel-table__expand-icon) {
    visibility: hidden;
    pointer-events: none;
}

:deep(.markdown) {
    p {
        margin-bottom: auto;
    }
}
</style>