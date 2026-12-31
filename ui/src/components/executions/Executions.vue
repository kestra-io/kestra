<template>
    <TopNavBar v-if="topbar" :title="routeInfo.title" :breadcrumb="routeInfo.breadcrumb">
        <template #actions v-if="displayButtons || $slots.actions">
            <ul>
                <li v-if="$slots.actions">
                    <slot name="actions" />
                </li>
                <template v-if="$route.name === 'executions/list'">
                    <li>
                        <NavBarActionsDropdown>
                            <NavBarAction data-test="executions-export-executions-as-stream" :icon="Download" :label="$t('export_csv')" @click="exportExecutionsAsStream()" />
                        </NavBarActionsDropdown>
                    </li>
                    <li>
                        <template v-if="hasAnyExecute && !isMobile">
                            <TriggerFlow />
                        </template>
                    </li>
                </template>
                <template v-if="routeFamily($route.name) === 'flows/update'">
                    <li>
                        <template v-if="isAllowedEdit">
                            <KsButton data-test="executions-edit-flow" :icon="Pencil" size="large" @click="editFlow" :disabled="isReadOnly">
                                {{ $t("edit flow") }}
                            </KsButton>
                        </template>
                    </li>
                    <li>
                        <TriggerFlow
                            v-if="flowStore.flow"
                            :disabled="flowStore.flow.disabled ?? isReadOnly"
                            :flowId="flowStore.flow.id"
                            :namespace="flowStore.flow.namespace"
                        />
                    </li>
                </template>
            </ul>
        </template>
    </TopNavBar>
    <BottomActionBar v-if="displayButtons && $route.name === 'executions/list' && hasAnyExecute">
        <TriggerFlow>
            <template #button="{execute, disabled}">
                <KsButton data-test="executions-execute" type="primary" size="large" block :icon="Play" :disabled="disabled" @click="execute">
                    {{ $t("execute") }}
                </KsButton>
            </template>
        </TriggerFlow>
    </BottomActionBar>
    <section :class="{'full-container': fitHeightResolved}">
        <KsDataTable
            data-test="executions-change-state-table"
            ref="dataTable"
            :loadData="loadData"
            :data="executionsStore.executions"
            :total="executionsStore.total"
            :currentPage="currentPage"
            :pageSize="currentSize"
            @page-changed="onPageChanged"
            @sort-change="({prop, order}: {prop: string | null; order: string | null}) => { if (!props.embed) router.push({query: {...route.query, sort: `${prop}:${order === 'ascending' ? 'asc' : 'desc'}`}}) }"
            @row-dblclick="(row: Execution) => { if (!openRow) router.push({name: dblClickRouteName, params: executionParams(row)}) }"
            @row-click="onRowClick"
            :mobileColumns="mobileColumns"
            :selectionMapper="selectionMapper"
            @ready="ready = true"
            :defaultSort="defaultSort"
            :selectable="!hidden?.includes('selection') && canCheck"
            :no-data-text="noDataText ?? $t('no_results.executions')"
            :rowKey="(row: Execution) => row.id"
            :fitHeight="fitHeightResolved"
        >
            <template #navbar v-if="isDisplayedTop">
                <KSFilter
                    :configuration="namespace === undefined || flowId === undefined ? executionFilter : flowExecutionFilter"
                    :properties="{
                        shown: true,
                        columns: allColumns,
                        displayColumns,
                        storageKey: storageKey
                    }"
                    :prefix="'executions'"
                    :tableOptions="{
                        chart: {shown: !chartHidden && canViewCharts, value: showChart, callback: onShowChartChange},
                        refresh: {shown: true, callback: refresh}
                    }"
                    @update-properties="updateDisplayColumns"
                    :defaultScope="defaultScopeFilter"
                    :defaultDuration="chartDefaultDuration"
                >
                    <template #extra v-if="!chartHidden && canViewCharts && showChart">
                        <KsSegmented
                            data-test="executions-chart-mode-segmented"
                            :modelValue="chartMode"
                            :options="chartModeOptions"
                            size="default"
                            @change="(value) => onChartModeChange(value as ChartMode)"
                        />
                    </template>
                </KSFilter>
                <slot name="afterFilter" />
            </template>

            <template v-if="showStatChart('counts')" #top>
                <Sections ref="dashboardComponent" :dashboard="DEFAULT_DASHBOARD" :charts :baseFilters="lockedFilters" showDefault class="stat-charts" />
            </template>

            <template v-else-if="showStatChart('timeline')" #top>
                <ExecutionsTimeline
                    ref="timelineRef"
                    :namespace="namespace"
                    :flowId="flowId"
                    :statuses="statuses"
                    :labels="labels"
                    :childFilter="childFilter"
                    v-model:drillNamespace="timelineDrillNamespace"
                    v-model:drillFlowId="timelineDrillFlowId"
                    v-model:expanded="timelineExpanded"
                    @reset-filters="resetFiltersToDefaults"
                />
            </template>

            <template #bulk-actions>
                <KsTooltip v-if="canUpdate" :content="bulkActionTooltip(action.UPDATE)" :disabled="!bulkActionTooltip(action.UPDATE)">
                    <KsButton data-test="executions-change-state" :icon="StateMachine" :disabled="bulkActionDisabled(action.UPDATE)" @click="changeStatusDialogVisible = !changeStatusDialogVisible">
                        {{ $t("change state") }}
                    </KsButton>
                </KsTooltip>
                <KsTooltip v-if="canRestart" :content="bulkActionTooltip(action.RESTART)" :disabled="!bulkActionTooltip(action.RESTART)">
                    <KsButton data-test="executions-restart" :icon="Restart" :disabled="bulkActionDisabled(action.RESTART)" @click="isOpenRestartModal = !isOpenRestartModal">
                        {{ $t("restart") }}
                    </KsButton>
                </KsTooltip>
                <KsTooltip v-if="canReplay" :content="bulkActionTooltip(action.REPLAY)" :disabled="!bulkActionTooltip(action.REPLAY)">
                    <KsButton data-test="executions-replay" :icon="PlayBoxMultiple" :disabled="bulkActionDisabled(action.REPLAY)" @click="isOpenReplayModal = !isOpenReplayModal">
                        {{ $t("replay") }}
                    </KsButton>
                </KsTooltip>
                <KsTooltip v-if="canKill" :content="bulkActionTooltip(action.KILL)" :disabled="!bulkActionTooltip(action.KILL)">
                    <KsButton data-test="executions-kill-executions" :icon="StopCircleOutline" :disabled="bulkActionDisabled(action.KILL)" @click="killExecutions()">
                        {{ $t("kill") }}
                    </KsButton>
                </KsTooltip>
                <KsButton data-test="executions-delete-executions" v-if="canDelete" :icon="Delete" @click="deleteExecutions()">
                    {{ $t("delete") }}
                </KsButton>

                <component
                    :is="action"
                    v-for="(action, i) in bulkActionComponents"
                    :key="i"
                    :selection="selection"
                    :queryBulkAction="queryBulkAction"
                    :namespace="props.namespace"
                    :loadQuery="loadQuery"
                    @done="() => {toggleAllUnselected(); dataTable?.resetAndReload()}"
                />

                <KsDropdown data-test="executions-bulk-actions-dropdown">
                    <KsButton data-test="executions-bulk-actions" :aria-label="$t('bulk actions')">
                        <DotsVertical />
                    </KsButton>
                    <template #dropdown>
                        <KsDropdownMenu>
                            <KsDropdownItem data-test="executions-set-labels-item" v-if="canChangeLabels" :icon="LabelMultiple" :disabled="bulkActionDisabled(action.CHANGE_LABELS)" @click="isOpenLabelsModal = !isOpenLabelsModal">
                                <KsTooltip :content="bulkActionTooltip(action.CHANGE_LABELS)" :disabled="!bulkActionTooltip(action.CHANGE_LABELS)">
                                    <span>{{ $t("Set labels") }}</span>
                                </KsTooltip>
                            </KsDropdownItem>
                            <KsDropdownItem data-test="executions-resume-executions-item" v-if="canResume" :icon="Play" :disabled="bulkActionDisabled(action.RESUME)" @click="resumeExecutions()">
                                <KsTooltip :content="bulkActionTooltip(action.RESUME)" :disabled="!bulkActionTooltip(action.RESUME)">
                                    <span>{{ $t("resume") }}</span>
                                </KsTooltip>
                            </KsDropdownItem>
                            <KsDropdownItem data-test="executions-pause-executions-item" v-if="canPause" :icon="Pause" :disabled="bulkActionDisabled(action.PAUSE)" @click="pauseExecutions()">
                                <KsTooltip :content="bulkActionTooltip(action.PAUSE)" :disabled="!bulkActionTooltip(action.PAUSE)">
                                    <span>{{ $t("pause") }}</span>
                                </KsTooltip>
                            </KsDropdownItem>
                            <KsDropdownItem data-test="executions-unqueue-item" v-if="canUnqueue" :icon="QueueFirstInLastOut" :disabled="bulkActionDisabled(action.UNQUEUE)" @click="unqueueDialogVisible = true">
                                <KsTooltip :content="bulkActionTooltip(action.UNQUEUE)" :disabled="!bulkActionTooltip(action.UNQUEUE)">
                                    <span>{{ $t("unqueue") }}</span>
                                </KsTooltip>
                            </KsDropdownItem>
                            <KsDropdownItem data-test="executions-force-run-executions-item" v-if="canForceRun" :icon="RunFast" :disabled="bulkActionDisabled(action.FORCE_RUN)" @click="forceRunExecutions()">
                                <KsTooltip :content="bulkActionTooltip(action.FORCE_RUN)" :disabled="!bulkActionTooltip(action.FORCE_RUN)">
                                    <span>{{ $t("force run") }}</span>
                                </KsTooltip>
                            </KsDropdownItem>
                        </KsDropdownMenu>
                    </template>
                </KsDropdown>
                <KsDialog
                    data-test="executions-set-labels-dialog"
                    v-if="isOpenLabelsModal"
                    v-model="isOpenLabelsModal"
                    destroyOnClose
                    :appendToBody="true"
                    alignCenter
                    scrollable
                >
                    <template #header>
                        <h5>{{ $t("Set labels") }}</h5>
                    </template>

                    <template #footer>
                        <KsButton data-test="executions-set-labels-cancel" @click="isOpenLabelsModal = false">
                            {{ $t("cancel") }}
                        </KsButton>
                        <KsButton data-test="executions-set-labels-confirm" type="primary" :disabled="hasInvalidLabels" @click="setLabels()">
                            {{ $t("ok") }}
                        </KsButton>
                    </template>

                    <KsForm labelPosition="top">
                        <KsFormItem data-test="executions-execution-labels-field" :label="$t('execution labels')">
                            <LabelInput v-model:labels="executionLabels" />
                        </KsFormItem>
                    </KsForm>
                </KsDialog>
            </template>

            <KsTableColumn
                v-if="!hidden?.includes('id')"
                prop="id"
                sortable="custom"
                :sortOrders="['ascending', 'descending']"
                :label="$t('id')"
            >
                <template #default="scope">
                    <RouterLink
                        data-test="executions-update-link"
                        :data-value="scope.row?.id"
                        :to="{
                            name: 'executions/update',
                            params: {
                                namespace: scope.row?.namespace,
                                flowId: scope.row?.flowId,
                                id: scope.row?.id
                            }
                        }"
                        class="execution-id"
                        :aria-label="isMobile ? `${scope.row?.flowId} ${scope.row?.id}` : undefined"
                    >
                        <KsId :value="scope.row?.id" :shrink="true" placement="right" />
                    </RouterLink>
                </template>
            </KsTableColumn>

            <KsTableColumn
                v-for="col in visibleColumns"
                :key="col.prop"
                :prop="col.prop"
                :label="col.label"
                :class="col.prop === 'flowRevision' ? 'shrink' : ''"
                :align="col.prop === 'inputs' ? 'center' : undefined"
                :sortable="isColumnSortable(col.prop) ? 'custom' : false"
                :sortOrders="isColumnSortable(col.prop) ? ['ascending', 'descending'] : []"
            >
                <template #default="scope">
                    <template v-if="col.prop === 'state.startDate'">
                        <span data-test="executions-start-date">
                            <KsDateAgo :inverted="!isMobile && !relativeDates" :date="scope.row?.state?.startDate" />
                        </span>
                    </template>
                    <template v-else-if="col.prop === 'state.endDate'">
                        <KsDateAgo :inverted="true" :date="scope.row?.state?.endDate" />
                    </template>
                    <template v-else-if="col.prop === 'state.duration'">
                        <Duration :field="scope.row?.state?.duration" :startDate="scope.row?.state?.startDate" />
                    </template>
                    <template v-else-if="col.prop === 'namespace'">
                        <KsEntityLink
                            data-test="executions-namespaces-update-entity-link"
                            v-if="scope.row?.namespace"
                            entity="namespace"
                            :value="scope.row.namespace"
                            :to="{name: 'namespaces/update', params: {id: scope.row.namespace}}"
                        />
                    </template>
                    <template v-else-if="col.prop === 'flowId'">
                        <KsEntityLink
                            data-test="executions-flows-update-entity-link"
                            v-if="scope.row?.flowId"
                            entity="flow"
                            :value="scope.row.flowId"
                            :to="{name: 'flows/update', params: {namespace: scope.row?.namespace, id: scope.row?.flowId}}"
                        />
                    </template>
                    <template v-else-if="col.prop === 'labels'">
                        <Labels
                            :labels="filterHiddenLabels(scope.row?.labels, miscStore.configs?.hiddenLabelsPrefixes, route.query)"
                            :max="3"
                            @click.prevent.stop
                        />
                    </template>
                    <template v-else-if="col.prop === 'state.current'">
                        <KsExecutionStatus
                            data-test="executions-execution-status"
                            :status="scope.row?.state?.current"
                            size="small"
                            :dot="isMobile"
                            :clickable="!isMobile"
                            v-bind="isMobile ? {} : {'aria-label': $t('filter by status', {status: scope.row?.state?.current})}"
                            @click.stop="!isMobile && onStateClick(scope.row?.state?.current)"
                        />
                    </template>
                    <template v-else-if="col.prop === 'flowRevision'">
                        <code class="code-text">{{ scope.row?.flowRevision }}</code>
                    </template>
                    <template v-else-if="col.prop === 'inputs'">
                        <KsTooltip>
                            <template #content>
                                <ExecutionInputsPreview
                                    v-if="scope.row?.inputs"
                                    :namespace="scope.row.namespace"
                                    :flowId="scope.row.flowId"
                                    :flowRevision="scope.row.flowRevision"
                                    :inputs="scope.row.inputs"
                                />
                            </template>
                            <div>
                                <Import v-if="scope.row?.inputs" class="inputs-icon" />
                            </div>
                        </KsTooltip>
                    </template>
                    <template v-else-if="col.prop === 'taskRunList.taskId'">
                        <code class="code-text">
                            {{ scope.row?.lastTaskRun?.taskId }}
                            {{ scope.row?.lastTaskRun?.attempts > 1 ? `(${scope.row.lastTaskRun.attempts})` : "" }}
                        </code>
                    </template>
                    <template v-else-if="col.prop === 'trigger'">
                        <TriggerAvatar :execution="(scope.row as Execution)" />
                    </template>
                    <template v-else-if="col.prop === 'trigger.variables.executionId'">
                        <RouterLink
                            data-test="executions-parent-execution-link"
                            v-if="scope.row?.trigger?.type === 'io.kestra.plugin.core.flow.Subflow' && scope.row?.trigger?.variables?.executionId"
                            :to="{
                                name: 'executions/update',
                                params: {
                                    namespace: scope.row?.namespace,
                                    flowId: scope.row?.flowId,
                                    id: scope.row?.trigger?.variables?.executionId
                                }
                            }"
                        >
                            <KsId :value="scope.row?.trigger?.variables?.executionId" :shrink="true" />
                        </RouterLink>
                        <span v-else>-</span>
                    </template>
                    <template v-else-if="cellComponents[col.prop]">
                        <component :is="cellComponents[col.prop]" :execution="(scope.row as Execution)" />
                    </template>
                </template>
                <template v-if="col.prop === 'taskRunList.taskId'" #header="scope">
                    <KsTooltip :content="$t('taskid column details')">
                        {{ scope.column.label }}
                    </KsTooltip>
                </template>
            </KsTableColumn>
        </KsDataTable>
    </section>

    <KsDialog data-test="executions-change-state-dialog" v-if="changeStatusDialogVisible" v-model="changeStatusDialogVisible" :id="Utils.uid()" destroyOnClose :appendToBody="true" alignCenter>
        <template #header>
            <h5>{{ $t("confirmation") }}</h5>
        </template>

        <template #default>
            <i18n-t keypath="bulk change state" tag="p" scope="global">
                <template #executionCount><code data-test="executions-bulk-count">{{ bulkActionCount }}</code></template>
            </i18n-t>

            <KsSelect
                data-test="executions-change-state-select"
                :required="true"
                v-model="selectedStatus"
            >
                <KsOption
                    v-for="item in states"
                    :key="item.code"
                    :value="item.code"
                >
                    <template #default>
                        <KsExecutionStatus size="small" class="status-indicator" :status="item.code" />
                        <i18n-t keypath="mark as" tag="span" scope="global">
                            <template #status><code>{{ item.code }}</code></template>
                        </i18n-t>
                    </template>
                </KsOption>
            </KsSelect>
        </template>

        <template #footer>
            <KsButton data-test="executions-change-state-cancel" @click="changeStatusDialogVisible = false">
                {{ $t('cancel') }}
            </KsButton>
            <KsButton
                data-test="executions-change-state-confirm"
                type="primary"
                @click="changeStatus()"
            >
                {{ $t('ok') }}
            </KsButton>
        </template>
    </KsDialog>

    <KsDialog data-test="executions-unqueue-dialog" v-if="unqueueDialogVisible" v-model="unqueueDialogVisible" destroyOnClose :appendToBody="true">
        <template #header>
            <h5>{{ $t("confirmation") }}</h5>
        </template>

        <template #default>
            <i18n-t keypath="unqueue title multiple" tag="p" scope="global">
                <template #count><code data-test="executions-bulk-count">{{ bulkActionCount }}</code></template>
            </i18n-t>
            <p>{{ $t("unqueue multiple note") }}</p>

            <KsSelect
                data-test="executions-unqueue-state-select"
                :required="true"
                v-model="selectedStatus"
            >
                <KsOption
                    v-for="state in unqueueStates"
                    :key="state"
                    :value="state"
                >
                    <template #default>
                        <KsExecutionStatus size="small" class="status-indicator" :status="state" />
                        <i18n-t keypath="unqueue as" tag="span" scope="global">
                            <template #status><code>{{ state }}</code></template>
                        </i18n-t>
                    </template>
                </KsOption>
            </KsSelect>
        </template>

        <template #footer>
            <KsButton data-test="executions-unqueue-cancel" @click="unqueueDialogVisible = false">
                {{ $t('cancel') }}
            </KsButton>
            <KsButton
                data-test="executions-unqueue-confirm"
                type="primary"
                @click="unqueueExecutions()"
            >
                {{ $t('ok') }}
            </KsButton>
        </template>
    </KsDialog>

    <KsDialog data-test="executions-replay-dialog" v-if="isOpenReplayModal" v-model="isOpenReplayModal" :id="Utils.uid()" destroyOnClose :appendToBody="true" alignCenter>
        <template #header>
            <h5>{{ $t("confirmation") }}</h5>
        </template>

        <template #default>
            <i18n-t keypath="bulk replay" tag="p" scope="global">
                <template #executionCount><code data-test="executions-bulk-count">{{ bulkActionCount }}</code></template>
            </i18n-t>
        </template>

        <template #footer>
            <KsButton data-test="executions-replay-cancel" @click="isOpenReplayModal = false">
                {{ $t('cancel') }}
            </KsButton>
            <KsButton data-test="executions-replay-latest-revision" @click="replayExecutions(true)">
                {{ $t('replay latest revision') }}
            </KsButton>
            <KsButton
                data-test="executions-replay-confirm"
                type="primary"
                @click="replayExecutions(false)"
            >
                {{ $t('ok') }}
            </KsButton>
        </template>
    </KsDialog>

    <KsDialog data-test="executions-restart-dialog" v-if="isOpenRestartModal" v-model="isOpenRestartModal" :id="Utils.uid()" destroyOnClose :appendToBody="true" alignCenter>
        <template #header>
            <h5>{{ $t("confirmation") }}</h5>
        </template>

        <template #default>
            <i18n-t keypath="bulk restart" tag="p" scope="global">
                <template #executionCount><code data-test="executions-bulk-count">{{ bulkActionCount }}</code></template>
            </i18n-t>
        </template>

        <template #footer>
            <KsButton data-test="executions-restart-cancel" @click="isOpenRestartModal = false">
                {{ $t('cancel') }}
            </KsButton>
            <KsButton
                data-test="executions-restart-confirm"
                type="primary"
                @click="restartExecutions"
            >
                {{ $t('ok') }}
            </KsButton>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {filterHiddenLabels} from "../../utils/labels"
    import {useI18n} from "vue-i18n"
    import {useBulkAction} from "../../composables/useBulkAction"
    import {useRoute, useRouter} from "vue-router"
    import {routeFamily} from "../../utils/routeFamily"
    import {ref, computed, watch, useTemplateRef} from "vue"
    import {useIsMobile} from "../../composables/useIsMobile"
    import {isPlainRowActivation} from "../../utils/rowNavigation"
    import Play from "vue-material-design-icons/Play.vue"
    import BottomActionBar from "../layout/BottomActionBar.vue"
    import * as YAML_UTILS from "@kestra-io/topology/flow-yaml-utils"
    import {KsFormItem, KsMessageBox, normalizeRouteTimeRangeFilter} from "@kestra-io/design-system"
    import {useExecutionDeletionDialog} from "./composables/useExecutionDeletionDialog"
    import {bulkActionRules, isExecutionTerminated} from "./bulkActionEligibility"

    import Delete from "vue-material-design-icons/Delete.vue"
    import Pencil from "vue-material-design-icons/Pencil.vue"
    import Import from "vue-material-design-icons/Import.vue"
    import ExecutionInputsPreview from "./ExecutionInputsPreview.vue"
    import Restart from "vue-material-design-icons/Restart.vue"
    import RunFast from "vue-material-design-icons/RunFast.vue"
    import Pause from "vue-material-design-icons/Pause.vue"
    import DotsVertical from "vue-material-design-icons/DotsVertical.vue"
    import StateMachine from "vue-material-design-icons/StateMachine.vue"
    import LabelMultiple from "vue-material-design-icons/LabelMultiple.vue"
    import PlayBoxMultiple from "vue-material-design-icons/PlayBoxMultiple.vue"
    import StopCircleOutline from "vue-material-design-icons/StopCircleOutline.vue"
    import QueueFirstInLastOut from "vue-material-design-icons/QueueFirstInLastOut.vue"
    import Download from "vue-material-design-icons/Download.vue"
    import ChartLineVariant from "vue-material-design-icons/ChartLineVariant.vue"
    import Counter from "vue-material-design-icons/Counter.vue"

    import {KsId, type KsBreadcrumbItem, type KsDataTableMobileColumns} from "@kestra-io/design-system"
    import {State} from "@kestra-io/design-system"
    import {KsExecutionStatus} from "@kestra-io/design-system"
    import Labels from "../layout/Labels.vue"

    import {KsFilter as KSFilter} from "@kestra-io/design-system"
    import useRestoreUrl from "../../composables/useRestoreUrl"

    const {loadInit} = useRestoreUrl()
    import Sections from "../dashboard/sections/Sections.vue"
    import type {Chart} from "../dashboard/types"
    import ExecutionsTimeline from "./timeline/ExecutionsTimeline.vue"
    import TopNavBar from "../../components/layout/TopNavBar.vue"
    import NavBarActionsDropdown from "../../components/layout/NavBarActionsDropdown.vue"
    import NavBarAction from "../../components/layout/NavBarAction.vue"
    import LabelInput from "../../components/labels/LabelInput.vue"
    import TriggerFlow from "../../components/flows/TriggerFlow.vue"
    import TriggerAvatar from "../../components/flows/TriggerAvatar.vue"

    import {filterValidLabels, FILTER_FIELD_PATTERN, resetQueryToDefaults} from "./utils"
    import {
        defaultTimeRange,
        queryHasAbsoluteDateFilter,
        queryHasUserFilters,
        readTimeRangeFromQuery,
        widenEmptyTimeRange,
    } from "./timeRangeWiden"
    import {useExecutionsQueryScope} from "../../composables/useExecutionsQueryScope"
    import {hasInvalidLabelKeys, type ExecutionLabelInput} from "../../utils/executionLabels"
    import {useToast} from "../../utils/toast"
    import {operationExecutionsRoute} from "../../utils/notificationRoute"
    import {storageKeys} from "../../utils/constants"
    import {usePageSize} from "../../composables/usePageSize"
    import * as Utils from "../../utils/utils"
    import Duration from "../../components/dashboard/sections/table/columns/Duration.vue"

    import action from "../../models/action"
    import resource from "../../models/resource"

    import useRouteContext from "../../composables/useRouteContext"
    import {useIterationsListInfo} from "../../composables/useLoopLineage"
    import {iterationsListFilters} from "../../utils/loopLineage"
    import {sortFromQuery, useTableColumns} from "@kestra-io/design-system"

    import {useFlowStore} from "../../stores/flow"
    import {useAuthStore} from "override/stores/auth"
    import {useCanViewDashboardCharts} from "../../composables/useCanViewDashboardCharts"
    import {useMiscStore} from "override/stores/misc"
    import {type Execution, useExecutionsStore} from "../../stores/executions"
    import {getExtraColumns, cellComponents, bulkActionComponents} from "override/components/executions/executionsExtensions"

    import {useExecutionFilter} from "../filter/configurations/executionFilter"
    import {useFlowExecutionFilter} from "../filter/configurations/flowExecutionFilter"
    import {useStateFilter} from "../filter/composables/useStateFilter"
    import YAML_CHART from "../dashboard/assets/executions_timeseries_chart.yaml?raw"
    import {DEFAULT_DASHBOARD} from "../../stores/dashboard"
    import type {ApiAsyncOperationResponse, BulkResponse, QueryFilter} from "@kestra-io/kestra-sdk"

    const {t} = useI18n()
    const toast = useToast()

    const executionFilter = useExecutionFilter()
    const flowExecutionFilter = useFlowExecutionFilter()

    const props = withDefaults(defineProps<{
        embed?: boolean;
        filter?: boolean;
        topbar?: boolean;
        fitHeight?: boolean;
        id?: string | null;
        statuses?: string[];
        isReadOnly?: boolean;
        isConcurrency?: boolean;
        visibleCharts?: boolean;
        hidden?: string[] | null;
        flowId?: string | undefined;
        namespace?: string | undefined;
        defaultScopeFilter?: boolean;
        labels?: Record<string, string> | undefined;
        title?: string | undefined;
        noDataText?: string | undefined;
        hideChart?: boolean;
        columnsStorageKey?: string | undefined;
        defaultColumns?: string[];
        childFilter?: "MAIN" | "CHILD";
        /** Replaces opening the execution: a plain click on a row calls it, at every width. */
        openRow?: (row: Execution) => void;
        mobileColumns?: KsDataTableMobileColumns;
        /** Shows the start date as time elapsed at every width, the exact date staying in its tooltip. */
        relativeDates?: boolean;
    }>(), {
        embed: false,
        filter: true,
        topbar: true,
        fitHeight: undefined,
        id: null,
        statuses: () => [],
        isReadOnly: false,
        isConcurrency: false,
        visibleCharts: false,
        hidden: null,
        flowId: undefined,
        namespace: undefined,
        defaultScopeFilter: false,
        labels: undefined,
        title: undefined,
        noDataText: undefined,
        hideChart: false,
        columnsStorageKey: undefined,
        defaultColumns: () => [],
        childFilter: undefined,
        openRow: undefined,
        mobileColumns: undefined,
        relativeDates: false,
    })

    const emit = defineEmits<{
        "state-count": [payload: { runningCount: number; totalCount: number }];
    }>()

    const route = useRoute()
    const router = useRouter()

    const authStore = useAuthStore()
    const flowStore = useFlowStore()
    const miscStore = useMiscStore()
    const executionsStore = useExecutionsStore()

    const executionLabels = ref<ExecutionLabelInput[]>([])
    const hasInvalidLabels = computed(() => hasInvalidLabelKeys(executionLabels.value))
    const recomputeInterval = ref(false)
    const isOpenLabelsModal = ref(false)
    const isOpenReplayModal = ref(false)
    const isOpenRestartModal = ref(false)
    const selectedStatus = ref(undefined)
    const lastRefreshDate = ref(new Date())
    const unqueueDialogVisible = ref(false)
    const changeStatusDialogVisible = ref(false)
    const actionOptions = ref<Record<string, unknown>>({})
    const dblClickRouteName = ref("executions/update")

    type ChartMode = "counts" | "timeline"
    const showChart = ref(localStorage.getItem(storageKeys.SHOW_CHART) !== "false")
    const chartMode = ref<ChartMode>(localStorage.getItem(storageKeys.EXECUTIONS_CHART_MODE) === "timeline" ? "timeline" : "counts")
    const timelineExpanded = ref(false)
    const timelineRef = useTemplateRef<InstanceType<typeof ExecutionsTimeline>>("timelineRef")
    const fitHeightResolved = computed(() => (props.fitHeight ?? props.topbar) && !(showStatChart("timeline") && timelineExpanded.value))
    const chartModeOptions = computed(() => [
        {label: t("chart mode.counts"), value: "counts", icon: Counter},
        {label: t("chart mode.timeline"), value: "timeline", icon: ChartLineVariant},
    ])

    const optionalColumns = ref([
        {
            label: t("state"),
            prop: "state.current",
            default: true,
            description: t("filter.table_column.executions.state"),
        },
        {
            label: t("flow"),
            prop: "flowId",
            default: true,
            description: t("filter.table_column.executions.flow"),
        },
        {
            label: t("namespace"),
            prop: "namespace",
            default: true,
            description: t("filter.table_column.executions.namespace"),
        },
        {
            label: t("start date"),
            prop: "state.startDate",
            default: true,
            description: t("filter.table_column.executions.start-date"),
        },
        {
            label: t("end date"),
            prop: "state.endDate",
            default: true,
            description: t("filter.table_column.executions.end-date"),
        },
        {
            label: t("duration"),
            prop: "state.duration",
            default: true,
            description: t("filter.table_column.executions.duration"),
        },
        {
            label: t("labels"),
            prop: "labels",
            default: true,
            description: t("filter.table_column.executions.labels"),
        },
        {
            label: t("revision"),
            prop: "flowRevision",
            default: false,
            description: t("filter.table_column.executions.revision"),
        },
        {
            label: t("inputs"),
            prop: "inputs",
            default: false,
            description: t("filter.table_column.executions.inputs"),
        },
        {
            label: t("task id"),
            // Reads `lastTaskRun`; the prop is kept as-is because it is the key persisted in the user's column preferences.
            prop: "taskRunList.taskId",
            default: false,
            description: t("filter.table_column.executions.task-id"),
        },
        {
            label: t("triggers"),
            prop: "trigger",
            default: true,
            description: t("filter.table_column.executions.trigger"),
        },
        {
            label: t("parent execution"),
            prop: "trigger.variables.executionId",
            default: false,
            description: t("filter.table_column.executions.parent-execution"),
        },
    ])

    const storageKey = computed(() =>
        props.columnsStorageKey
        ?? (routeFamily(route.name) === "flows/update"
            ? storageKeys.DISPLAY_FLOW_EXECUTIONS_COLUMNS
            : storageKeys.DISPLAY_EXECUTIONS_COLUMNS),
    )

    const allColumns = computed(() => {
        const columns = [
            ...optionalColumns.value,
            ...getExtraColumns(route.name as string).map(col => ({...col, label: t(col.label)})),
        ]
        const rank = (prop: string) => {
            const index = props.defaultColumns.indexOf(prop)
            return index === -1 ? props.defaultColumns.length : index
        }
        return columns.sort((a, b) => rank(a.prop) - rank(b.prop))
    })

    const {visibleColumns: displayColumns, orderedVisibleColumns, updateVisibleColumns: updateDisplayColumns} = useTableColumns({
        columns: allColumns.value,
        storageKey: storageKey.value,
        initialVisibleColumns: props.defaultColumns,
    })

    const visibleColumns = computed(() =>
        orderedVisibleColumns.value
            .map(prop => allColumns.value.find(c => c.prop === prop))
            .filter((c): c is NonNullable<typeof c> => {
                const condition = (c as {condition?: () => boolean} | undefined)?.condition
                return Boolean(c && (!condition || condition()))
            }),
    )

    const isMobile = useIsMobile()

    const mobileColumns = computed(() => {
        if (props.mobileColumns) return props.mobileColumns
        const shown = new Set([...(props.hidden?.includes("id") ? [] : ["id"]), ...visibleColumns.value.map((column) => column.prop)])
        const inFlow = routeFamily(route.name) === "flows/update"
        const pick = (prop: string) => shown.has(prop) && !(inFlow && (prop === "flowId" || prop === "namespace")) ? prop : undefined
        const title = pick("flowId") ?? pick("id") ?? visibleColumns.value[0]?.prop ?? "id"
        return {
            leading: pick("state.current"),
            title,
            titleAside: pick("state.startDate"),
            meta: ["namespace", "id"].filter((prop) => prop !== title && pick(prop)),
            metaAside: pick("state.duration"),
        }
    })

    const onRowClick = (row: Execution, column: {type?: string} | null | undefined, event: Event) => {
        if (!isPlainRowActivation(column, event)) return
        if (props.openRow) props.openRow(row)
        else if (isMobile.value) router.push({name: dblClickRouteName.value, params: executionParams(row)})
    }

    const isColumnSortable = (prop: string) => {
        if (prop in cellComponents) return false
        return !["labels", "flowRevision", "inputs", "taskRunList.taskId", "trigger", "trigger.variables.executionId"].includes(prop)
    }

    const selectionMapper = (execution: Execution) => {
        return execution.id
    }

    const {filterByState, navigateToStateFilter} = useStateFilter()

    const onStateClick = (state?: string) => {
        if (!state) return
        if (!props.embed) {
            filterByState(state)
            return
        }
        const scope: Record<string, string> = {}
        if (props.namespace) scope[`filters[namespace][${props.flowId ? "IN" : "PREFIX"}]`] = props.namespace
        if (props.flowId) scope["filters[flowId][EQUALS]"] = props.flowId
        navigateToStateFilter(state, scope)
    }

    const ready = ref(false)
    const dataTable = useTemplateRef<{
        resetAndReload: () => void;
        reload: () => void;
        toggleAllUnselected: () => void;
        selection?: string[];
        queryBulkAction?: boolean;
    }>("dataTable")
    const {runBulkAction} = useBulkAction(dataTable)
    const chartDefaultDuration = computed(() => defaultTimeRange(miscStore.configs?.chartDefaultDuration))

    let hasAttemptedTimeRangeWiden = false

    const timelineDrillNamespace = ref<string | undefined>(undefined)
    const timelineDrillFlowId = ref<string | undefined>(undefined)

    const loadData = async ({page, size, sort}: {page: number; size: number; sort?: string}) => {
        if (!loadInit.value) return
        lastRefreshDate.value = new Date()

        const query = loadQuery({
            size,
            page,
            sort: sort ?? String(route.query.sort ?? "state.startDate:desc"),
            state: route.query?.state ? [route.query?.state] : props.statuses,
        }) as Record<string, unknown>

        await executionsStore.findExecutions(query)

        const currentTimeRange = readTimeRangeFromQuery(query)
        if (currentTimeRange && !hasAttemptedTimeRangeWiden) {
            hasAttemptedTimeRangeWiden = true
            const widened = await widenEmptyTimeRange({
                currentTimeRange,
                defaultTimeRange: chartDefaultDuration.value,
                hasAbsoluteDateFilter: queryHasAbsoluteDateFilter(query),
                alreadyAttempted: false,
                hasUserFilters: queryHasUserFilters(query),
                currentTotal: executionsStore.total ?? 0,
                search: async (timeRange) => {
                    await executionsStore.findExecutions(
                        normalizeRouteTimeRangeFilter({...query, page: 1}, timeRange),
                    )
                    return executionsStore.total ?? 0
                },
            })
            if (widened.widened && widened.timeRange) {
                if (props.embed) {
                    localPage.value = 1
                }
                await router.replace({
                    ...route,
                    query: {
                        ...normalizeRouteTimeRangeFilter({...route.query}, widened.timeRange),
                        page: "1",
                    },
                })
            }
        }

        if (props.isConcurrency) {
            emitStateCount()
        }
    }

    const filterQueryKey = computed(() => {
        const {page: _p, size: _s, sort: _so, ...filters} = route.query
        const relevant = props.embed
            ? Object.fromEntries(Object.entries(filters).filter(([key]) => key === "q" || FILTER_FIELD_PATTERN.test(key)))
            : filters
        return JSON.stringify(relevant)
    })

    const urlPage = computed(() => Number(route.query.page) || 1)
    const defaultSort = sortFromQuery(route.query.sort, {prop: "state.startDate", order: "descending"})
    const {pageSize: urlSize, rememberPageSize} = usePageSize(computed(() => route.query.size))
    const localPage = ref(1)
    const localSize = ref(25)
    const currentPage = computed(() => props.embed ? localPage.value : urlPage.value)
    const currentSize = computed(() => props.embed ? localSize.value : urlSize.value)

    const onPageChanged = ({page, size, replace}: {page: number; size: number; replace?: boolean}) => {
        if (props.embed) {
            localPage.value = page
            localSize.value = size
        } else {
            rememberPageSize(size)
            router[replace ? "replace" : "push"]({query: {...route.query, page: String(page), size: String(size)}})
        }
    }

    watch(filterQueryKey, () => {
        dataTable.value?.resetAndReload()
    })

    watch([timelineDrillNamespace, timelineDrillFlowId], () => {
        dataTable.value?.resetAndReload()
    })

    const iterationsListInfo = useIterationsListInfo(() => !props.embed && !props.title)
    // The executions chart cannot filter on a Loop's parent and task, so it would count every iteration of every Loop.
    const chartHidden = computed(() => props.hideChart || iterationsListFilters(route.query) !== undefined)
    const routeInfo = computed<{title: string; breadcrumb?: KsBreadcrumbItem[]}>(() => iterationsListInfo.value ?? {title: props.title ?? t("executions")})
    useRouteContext(routeInfo, props.embed)

    const selection = computed(() => dataTable.value?.selection ?? [])
    const queryBulkAction = computed(() => dataTable.value?.queryBulkAction ?? false)
    const selectedExecutions = computed(() => {
        const ids = new Set(selection.value as string[])
        return (executionsStore.executions ?? []).filter(e => ids.has(e.id))
    })

    const toggleAllUnselected = () => dataTable.value?.toggleAllUnselected()


    const displayButtons = computed(() => {
        return (routeFamily(route.name) === "flows/update") || (route.name === "executions/list")
    })

    const isAllowedOnExecutions = (executionAction: string) => props.namespace
        ? authStore.user?.isAllowed(resource.EXECUTION, executionAction, props.namespace)
        : authStore.user?.hasAnyActionOnAnyNamespace(resource.EXECUTION, executionAction)

    const canRestart = computed(() => {
        return isAllowedOnExecutions(action.RESTART)
    })

    const canReplay = computed(() => {
        return isAllowedOnExecutions(action.REPLAY)
    })

    const canUpdate = computed(() => {
        return isAllowedOnExecutions(action.UPDATE)
    })

    const canDelete = computed(() => {
        return isAllowedOnExecutions(action.DELETE)
    })

    const canKill = computed(() => {
        return isAllowedOnExecutions(action.KILL)
    })

    const canForceRun = computed(() => {
        return isAllowedOnExecutions(action.FORCE_RUN)
    })

    const canUnqueue = computed(() => {
        return isAllowedOnExecutions(action.UNQUEUE)
    })

    const canChangeLabels = computed(() => {
        return isAllowedOnExecutions(action.CHANGE_LABELS)
    })

    const canPause = computed(() => {
        return isAllowedOnExecutions(action.PAUSE)
    })

    const canResume = computed(() => {
        return isAllowedOnExecutions(action.RESUME)
    })

    const bulkActionDisabled = (executionAction: string) => {
        if (queryBulkAction.value) {
            return false
        }

        const rule = bulkActionRules[executionAction]
        if (!rule) {
            return false
        }

        return selectedExecutions.value
            .some(execution => !rule.allowed(execution))
    }

    const bulkActionTooltip = (executionAction: string) => {
        if (queryBulkAction.value) {
            return undefined
        }

        const rule = bulkActionRules[executionAction]
        if (!rule) {
            return undefined
        }

        const selected = selectedExecutions.value
        const invalidCount = selected.filter(execution => !rule.allowed(execution)).length

        return invalidCount > 0
            ? t(rule.tooltipKey, {count: invalidCount, total: selected.length, ...(rule.tooltipParams ?? {})})
            : undefined
    }

    const canCheck = computed(() => {
        return [
            canDelete, canUpdate, canKill, canForceRun, canUnqueue,
            canRestart, canReplay, canChangeLabels, canPause, canResume,
        ].some(can => can.value)
    })

    const isAllowedEdit = computed(() => {
        return authStore.user?.isAllowed(resource.FLOW, action.UPDATE, flowStore.flow?.namespace)
    })

    const hasAnyExecute = computed(() => {
        return authStore.user?.hasAnyActionOnAnyNamespace(resource.FLOW, action.EXECUTE)
    })

    const isDisplayedTop = computed(() => props.filter || props.visibleCharts)

    const states = computed(() => {
        return [State.FAILED, State.SUCCESS, State.WARNING, State.CANCELLED].map(value => ({code: value}))
    })

    const unqueueStates = [State.RUNNING, State.CANCELLED, State.FAILED]

    const bulkActionCount = computed(() => queryBulkAction.value ? executionsStore.total : selection.value.length)

    const charts = computed(() => {
        const chart = YAML_UTILS.parse<Chart>(YAML_CHART)
        return chart ? [{...chart, content: YAML_CHART}] : []
    })

    const lockedFilters = computed<QueryFilter[]>(() => {
        const filters: QueryFilter[] = []

        if (props.namespace) {
            // As on the flow page: a prefix would also count a flow with the same id in a child namespace.
            filters.push({field: "namespace", operation: props.flowId ? "EQUALS" : "PREFIX", value: props.namespace})
        }

        if (props.flowId) {
            filters.push({field: "flowId", operation: "EQUALS", value: props.flowId})
        }

        if (props.labels) {
            filters.push({field: "labels", operation: "EQUALS", value: props.labels})
        }

        return filters
    })

    const executionParams = (row: Execution) => {
        return {
            namespace: row?.namespace,
            flowId: row?.flowId,
            id: row?.id,
        }
    }

    const resetTimelineState = () => {
        timelineDrillNamespace.value = undefined
        timelineDrillFlowId.value = undefined
        timelineExpanded.value = false
    }

    const onChartModeChange = (value: ChartMode) => {
        chartMode.value = value
        localStorage.setItem(storageKeys.EXECUTIONS_CHART_MODE, value)
        if (value !== "timeline") resetTimelineState()
    }

    const onShowChartChange = (value: boolean) => {
        showChart.value = value
        localStorage.setItem(storageKeys.SHOW_CHART, value.toString())
        if (!value) resetTimelineState()
    }

    const canViewCharts = useCanViewDashboardCharts(() => props.namespace)

    function showStatChart(mode: ChartMode) {
        return !chartHidden.value && canViewCharts.value && isDisplayedTop.value && showChart.value && chartMode.value === mode
    }

    const refresh = () => {
        recomputeInterval.value = !recomputeInterval.value
        dataTable.value?.reload()
        timelineRef.value?.reload()
    }

    const activeFilterConfiguration = computed(() =>
        (props.namespace === undefined || props.flowId === undefined) ? executionFilter.value : flowExecutionFilter.value,
    )
    const executionsQueryScope = computed(() => ({
        namespace: timelineDrillNamespace.value ?? props.namespace,
        flowId: props.flowId ?? timelineDrillFlowId.value,
        statuses: props.statuses,
        labels: props.labels,
        childFilter: props.childFilter,
    }))
    const {loadQuery} = useExecutionsQueryScope(activeFilterConfiguration, executionsQueryScope)

    const defaultFilterOptions = computed(() => {
        const keys = activeFilterConfiguration.value.keys ?? []
        return {
            namespace: keys.some(key => key.key === "namespace") ? undefined : null,
            includeScope: props.defaultScopeFilter ?? keys.some(key => key.key === "scope"),
            includeTimeRange: keys.some(key => key.key === "timeRange"),
            defaultDuration: chartDefaultDuration.value,
        }
    })

    const resetFiltersToDefaults = () => {
        router.replace({query: resetQueryToDefaults(route.query, defaultFilterOptions.value)})
    }

    const genericConfirmAction = (message: string, queryAction: string, byIdAction: string, success: string, showCancelButton = true) => {
        toast.confirm(
            t(message, {"executionCount": bulkActionCount.value}),
            () => genericConfirmCallback(queryAction, byIdAction, success),
            "warning",
            showCancelButton,
        )
    }

    const affectedCount = (response: ApiAsyncOperationResponse | BulkResponse) => {
        if ("totalItems" in response) {
            return response.totalItems ?? 0
        }
        if ("count" in response) {
            return response.count ?? 0
        }
        return 0
    }

    const reportBulkSuccess = (message: string, response: ApiAsyncOperationResponse | BulkResponse) => {
        const operationId = "operationId" in response ? response.operationId : undefined
        toast.success(message, undefined, operationId ? {
            action: {label: t("view executions"), onClick: () => router.push(operationExecutionsRoute(operationId))},
        } : undefined)
    }

    type BulkActionFn = (options: Record<string, unknown>) => Promise<ApiAsyncOperationResponse | BulkResponse>

    const genericConfirmCallback = (queryAction: string, byIdAction: string, success: string, params?: Record<string, unknown>) => {
        const actionMap: Record<string, BulkActionFn> = {
            "queryResumeExecution": executionsStore.queryResumeExecution as BulkActionFn,
            "bulkResumeExecution": executionsStore.bulkResumeExecution as BulkActionFn,
            "queryPauseExecution": executionsStore.queryPauseExecution as BulkActionFn,
            "bulkPauseExecution": executionsStore.bulkPauseExecution as BulkActionFn,
            "queryUnqueueExecution": executionsStore.queryUnqueueExecution as BulkActionFn,
            "bulkUnqueueExecution": executionsStore.bulkUnqueueExecution as BulkActionFn,
            "queryForceRunExecution": executionsStore.queryForceRunExecution as BulkActionFn,
            "bulkForceRunExecution": executionsStore.bulkForceRunExecution as BulkActionFn,
            "queryRestartExecution": executionsStore.queryRestartExecution as BulkActionFn,
            "bulkRestartExecution": executionsStore.bulkRestartExecution as BulkActionFn,
            "queryReplayExecution": executionsStore.queryReplayExecution as BulkActionFn,
            "bulkReplayExecution": executionsStore.bulkReplayExecution as BulkActionFn,
            "queryChangeExecutionStatus": executionsStore.queryChangeExecutionStatus as BulkActionFn,
            "bulkChangeExecutionStatus": executionsStore.bulkChangeExecutionStatus as BulkActionFn,
            "queryDeleteExecution": executionsStore.queryDeleteExecution as BulkActionFn,
            "bulkDeleteExecution": executionsStore.bulkDeleteExecution as BulkActionFn,
            "queryKill": executionsStore.queryKill as BulkActionFn,
            "bulkKill": executionsStore.bulkKill as BulkActionFn,
        }

        return runBulkAction({
            byQuery: () => actionMap[queryAction]({
                ...loadQuery({
                    sort: route.query.sort as string || "state.startDate:desc",
                    state: route.query.state ? [route.query.state] : props.statuses,
                }),
                ...actionOptions.value,
                ...params,
            }),
            byIds: () => actionMap[byIdAction]({executionsId: selection.value, ...actionOptions.value, ...params}),
            report: (response) => {
                const count = affectedCount(response)
                const message = t(success, {executionCount: count}, count)
                // Deleted executions can no longer be listed.
                if (queryAction === "queryDeleteExecution") {
                    toast.success(message)
                } else {
                    reportBulkSuccess(message, response)
                }
            },
        })
    }

    const resumeExecutions = () => {
        genericConfirmAction(
            "bulk resume",
            "queryResumeExecution",
            "bulkResumeExecution",
            "executions resumed",
            false,
        )
    }

    const pauseExecutions = () => {
        genericConfirmAction(
            "bulk pause",
            "queryPauseExecution",
            "bulkPauseExecution",
            "executions paused",
        )
    }

    const unqueueExecutions = () => {
        unqueueDialogVisible.value = false
        actionOptions.value.newStatus = selectedStatus.value

        genericConfirmCallback(
            "queryUnqueueExecution",
            "bulkUnqueueExecution",
            "executions unqueue",
        )
    }

    const forceRunExecutions = () => {
        genericConfirmAction(
            "bulk force run",
            "queryForceRunExecution",
            "bulkForceRunExecution",
            "executions force run",
        )
    }

    const restartExecutions = () => {
        isOpenRestartModal.value = false

        genericConfirmCallback(
            "queryRestartExecution",
            "bulkRestartExecution",
            "executions restarted",
        )
    }

    const replayExecutions = (latestRevision: boolean) => {
        isOpenReplayModal.value = false

        genericConfirmCallback(
            "queryReplayExecution",
            "bulkReplayExecution",
            "executions replayed",
            {latestRevision: latestRevision},
        )
    }

    const changeStatus = async () => {
        changeStatusDialogVisible.value = false
        actionOptions.value.newStatus = selectedStatus.value

        const succeeded = await genericConfirmCallback(
            "queryChangeExecutionStatus",
            "bulkChangeExecutionStatus",
            "executions state changed",
        )
        if (succeeded) {
            window.setTimeout(() => dataTable.value?.reload(), 100)
        }
    }


    const {confirmExecutionDeletion} = useExecutionDeletionDialog()

    const deleteExecutions = async () => {
        const count = bulkActionCount.value
        const nonTerminatedCount = queryBulkAction.value
            ? 0
            : selectedExecutions.value.filter(execution => !isExecutionTerminated(execution)).length
        const options = await confirmExecutionDeletion(t("bulk delete", {"executionCount": count}), {
            offerNonTerminated: true,
            nonTerminatedCount,
            total: selectedExecutions.value.length,
        })
        if (!options) return

        Object.assign(actionOptions.value, options)
        genericConfirmCallback(
            "queryDeleteExecution",
            "bulkDeleteExecution",
            "executions deleted",
        )
    }

    const killExecutions = () => {
        genericConfirmAction(
            "bulk kill",
            "queryKill",
            "bulkKill",
            "executions killed",
        )
    }

    const setLabels = () => {
        const filtered = filterValidLabels(executionLabels.value)

        if (filtered.error) {
            toast.error(t("wrong labels"), t("error"))
            return
        }

        if (hasInvalidLabelKeys(filtered.labels)) {
            toast.error(t("invalid label key"), t("error"))
            return
        }

        KsMessageBox.confirm(
            t("bulk set labels", {"executionCount": bulkActionCount.value}),
            t("confirmation"),
            {dangerouslyUseHTMLString: true},
        ).then(() => runBulkAction({
            byQuery: () => executionsStore.querySetLabels({
                params: loadQuery({
                    sort: route.query.sort as string || "state.startDate:desc",
                    state: route.query.state ? [route.query.state] : props.statuses,
                }),
                data: filtered.labels,
            }),
            byIds: () => executionsStore.bulkSetLabels({
                executionsId: selection.value,
                executionLabels: filtered.labels,
            }),
            report: (response) => reportBulkSuccess(t("Set labels done", {executionCount: affectedCount(response)}), response),
        }),
        )
        isOpenLabelsModal.value = false
    }

    const editFlow = () => {
        router.push({
            name: "flows/update/edit",
            params: {
                namespace: flowStore.flow?.namespace,
                id: flowStore.flow?.id,
                tenant: route.params?.tenant,
            },
        })
    }

    const emitStateCount = () => {
        const runningCount = executionsStore.executions?.filter(execution =>
            execution?.state?.current === State.RUNNING,
        )?.length ?? 0
        const totalCount = executionsStore.total
        emit("state-count", {runningCount, totalCount})
    }

    watch(isOpenLabelsModal, (opening) => {
        if (opening) {
            executionLabels.value = []
        }
    })

    async function exportExecutionsAsStream() {
        await executionsStore.exportExecutionsAsCSV(loadQuery({}))
    }
</script>

<style scoped>
.stat-charts {
    margin-bottom: var(--ks-spacing-5);
}

.inputs-icon {
    font-size: var(--ks-font-size-xl);
}

.status-indicator {
    margin-inline-end: var(--ks-spacing-1);
}

.full-container {
    min-height: 0;
    display: flex;
    flex-direction: column;

    & > * {
        flex: 1;
    }
}

.shadow {
    box-shadow: 0px 2px 4px 0px var(--ks-shadow-element) !important;
}

.code-text {
    color: var(--ks-text-primary);
}

.execution-id {
    --ks-id-color: var(--ks-text-link);
}
</style>
