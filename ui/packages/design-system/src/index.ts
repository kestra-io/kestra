import {defineAsyncComponent, nextTick} from "vue"
import type {App, AsyncComponentLoader, Component} from "vue"
import {
    INSTALLED_KEY,
    provideGlobalConfig,
    ElInfiniteScroll,
    ElLoading,
    ElMessage,
    ElMessageBox,
    ElNotification,
    ElPopoverDirective,
} from "element-plus"
import type {I18n} from "vue-i18n"
import {registerDesignSystemI18n} from "./i18n"

type InstalledApp = App & {
    [INSTALLED_KEY]?: boolean
}
// defineAsyncComponent names its wrapper "AsyncComponentWrapper"; keeping the
// real name lets consumers stub the component by name in tests and read it in
// devtools, exactly as they could before it was made async.
// Shared through globalThis because unit tests reset the module registry per file, which leaves several copies of this module alive in one worker.
// Holds the wrappers whose import has started (a bounded set, one entry per lazy component), not the import promises: a promise dropped from a
// set once it settled would let `designSystemAsyncComponentsReady` miss the few microtasks Vue still needs to render the loaded component.
const ASYNC_LOADER = "__asyncLoader"
type AsyncWrapper = Component & {[ASYNC_LOADER]?: () => Promise<unknown>}
const STARTED_LOADS_KEY = Symbol.for("kestra.designSystem.startedAsyncComponents")
const startedAsyncComponents: Set<AsyncWrapper> = ((globalThis as Record<symbol, unknown>)[STARTED_LOADS_KEY] ??= new Set<AsyncWrapper>()) as Set<AsyncWrapper>
// Pure so a consumer that never renders these components drops their lazy chunks from its build.
const asyncComponent = /* @__NO_SIDE_EFFECTS__ */ (name: string, loader: AsyncComponentLoader) => {
    const wrapper: AsyncWrapper = defineAsyncComponent(() => {
        startedAsyncComponents.add(wrapper)
        return loader()
    })
    return Object.assign(wrapper, {name})
}

import KsAlert from "./components/Feedback/KsAlert.vue"
// Async on purpose: every chart statically pulls ECharts, which the barrel would
// otherwise put in the app's eager bundle on behalf of consumers that never
// render a chart.
import type KsEchartSfc from "./components/Charts/KsEchart.vue"
import type KsGraphSfc from "./components/Charts/KsGraph.vue"
import type KsLineSfc from "./components/Charts/KsLine.vue"
import type KsBarSfc from "./components/Charts/KsBar.vue"
import type KsPieSfc from "./components/Charts/KsPie.vue"
const KsEchart = asyncComponent("KsEchart",
    () => import("./components/Charts/KsEchart.vue"),
) as unknown as typeof KsEchartSfc
const KsGraph = asyncComponent("KsGraph",
    () => import("./components/Charts/KsGraph.vue"),
) as unknown as typeof KsGraphSfc
const KsLine = asyncComponent("KsLine",
    () => import("./components/Charts/KsLine.vue"),
) as unknown as typeof KsLineSfc
const KsBar = asyncComponent("KsBar",
    () => import("./components/Charts/KsBar.vue"),
) as unknown as typeof KsBarSfc
const KsPie = asyncComponent("KsPie",
    () => import("./components/Charts/KsPie.vue"),
) as unknown as typeof KsPieSfc
import KsAutocomplete from "./components/Form/KsAutocomplete.vue"
import KsAvatar from "./components/Data/KsAvatar.vue"
import KsBadge from "./components/Data/KsBadge.vue"
import KsNewBadge from "./components/Data/KsNewBadge.vue"
import KsBreadcrumb from "./components/Navigation/KsBreadcrumb/KsBreadcrumb.vue"
import KsBulkSelect from "./components/Data/KsDataTable/KsBulkSelect.vue"
import KsDrillRow from "./components/Navigation/KsDrillRow/KsDrillRow.vue"
import KsButton from "./components/Basic/KsButton/KsButton.vue"
export type {KsButtonProps, KsButtonType} from "./components/Basic/KsButton/KsButton.vue"
export type {KsTooltipProps} from "./components/Feedback/KsTooltip.vue"
export type {NativeAttributes} from "./utils/nativeAttributes"
import KsButtonGroup from "./components/Basic/KsButton/KsButtonGroup.vue"
import KsCard from "./components/Data/KsCard.vue"
import KsTopologyDetails from "./components/Data/KsTopologyDetails.vue"
import KsDateAgo from "./components/Data/KsDateAgo.vue"
import KsDataTable from "./components/Data/KsDataTable/KsDataTable.vue"
export type {SortItem, KsDataTableInstance} from "./components/Data/KsDataTable/KsDataTable.vue"
export type {KsDataTableMobileColumns} from "./components/Data/KsDataTable/mobileColumns"
import KsCascaderPanel from "./components/Form/KsCascaderPanel.vue"
import KsChangeReview from "./components/Data/KsChangeReview.vue"
export type {KsChangeReviewTone, KsChangeReviewSegment, KsChangeReviewTab} from "./components/Data/KsChangeReview.vue"
export {KS_CHANGE_REVIEW_ALL} from "./components/Data/KsChangeReview.vue"
import KsCheckbox from "./components/Form/KsCheckbox/KsCheckbox.vue"
import KsCheckboxButton from "./components/Form/KsCheckbox/KsCheckboxButton.vue"
import KsCheckboxGroup from "./components/Form/KsCheckbox/KsCheckboxGroup.vue"
import KsCheckTag from "./components/Data/KsTag/KsCheckTag.vue"
import KsCheckItem from "./components/Data/KsCheckItem.vue"
import KsCodeStatus from "./components/Data/KsCodeStatus.vue"
import KsCol from "./components/Basic/KsRow/KsCol.vue"
import KsCollapse from "./components/Data/KsCollapse/KsCollapse.vue"
import KsCollapseItem from "./components/Data/KsCollapse/KsCollapseItem.vue"
import KsColorPicker from "./components/Form/KsColorPicker.vue"
import KsContainer from "./components/Basic/KsContainer/KsContainer.vue"
import KsHeader from "./components/Basic/KsContainer/KsHeader.vue"
import KsListingPage from "./components/Basic/KsContainer/KsListingPage.vue"
import KsSettingsPage from "./components/Basic/KsContainer/KsSettingsPage.vue"
import KsSettingsSection from "./components/Data/KsSettings/KsSettingsSection.vue"
import KsSettingRow from "./components/Data/KsSettings/KsSettingRow.vue"
import KsMain from "./components/Basic/KsContainer/KsMain.vue"
import KsDatePicker from "./components/Form/KsDatePicker.vue"
import KsDialog from "./components/Feedback/KsDialog.vue"
import KsDivider from "./components/Others/KsDivider.vue"
import KsDrawer from "./components/Feedback/KsDrawer.vue"
import KsDurationPicker from "./components/Form/KsDurationPicker.vue"
// Async on purpose: KsEditor statically pulls the whole Monaco toolchain, which
// must stay out of the app's eager bundle (see the "monaco" chunk group).
import type KsEditorSfc from "./components/Form/KsEditor.vue"
const KsEditor = asyncComponent("KsEditor",
    () => import("./components/Form/KsEditor.vue"),
) as unknown as typeof KsEditorSfc
export type {KsEditorSchemaType, KsEditorExposes, EditorOptions, KsEditorOptions, KsEditorRunGlyph, KsEditorRunLines} from "./utils/editorTypes"
export {TASK_ICON_INJECTION_KEY, useTaskIcon} from "./composables/taskIcon"
export type {TaskIconProps, PluginIconData, PluginIconMap} from "./composables/taskIcon"
export {findDuplicateTaskIds} from "./utils/yamlValidation"
export type {EditorMarker} from "./utils/yamlValidation"
export {isOffsetInPebbleBlock} from "./utils/pebbleBlock"
import KsDropdown from "./components/Navigation/KsDropdown/KsDropdown.vue"
import KsDropdownItem from "./components/Navigation/KsDropdown/KsDropdownItem.vue"
import KsDropdownMenu from "./components/Navigation/KsDropdown/KsDropdownMenu.vue"
import KsEmpty from "./components/Data/KsEmpty.vue"
import KsEmptyState from "./components/Data/KsEmptyState.vue"
import KsEntityLink from "./components/Data/KsEntityLink/KsEntityLink.vue"
export type {KsEntityLinkEntity} from "./components/Data/KsEntityLink/KsEntityLink.vue"
import KsExecutionStatus from "./components/Data/KsExecutionStatus/KsExecutionStatus.vue"
import KsFileTag from "./components/Data/KsFileTag.vue"
import KsFilter from "./components/Data/KsDataTable/KsFilter.vue"
import KsForm from "./components/Form/KsForm/KsForm.vue"
import KsFormItem from "./components/Form/KsForm/KsFormItem.vue"
import KsId from "./components/Data/KsId.vue"
import KsIcon from "./components/Basic/KsIcon.vue"
import KsIconButton from "./components/Basic/KsIconButton/KsIconButton.vue"
import KsInput from "./components/Form/KsInput.vue"
import KsSearch from "./components/Form/KsSearch.vue"
import KsPassword from "./components/Form/KsPassword.vue"
import KsPasswordRequirements from "./components/Form/KsPasswordRequirements.vue"
import KsInputNumber from "./components/Form/KsInputNumber.vue"
import KsLink from "./components/Basic/KsLink.vue"
// Async on purpose: KsMarkdown pulls the whole markdown/Shiki toolchain, which
// must stay out of the app's eager bundle (see the "markdown" chunk group).
import type KsMarkdownSfc from "./components/Data/KsMarkdown/KsMarkdown.vue"
const KsMarkdown = asyncComponent("KsMarkdown",
    () => import("./components/Data/KsMarkdown/KsMarkdown.vue"),
) as unknown as typeof KsMarkdownSfc
import KsMenu from "./components/Navigation/KsMenu/KsMenu.vue"
import KsMenuItem from "./components/Navigation/KsMenu/KsMenuItem.vue"
import KsOption from "./components/Form/KsSelect/KsOption.vue"
import KsOptionGroup from "./components/Form/KsOptionGroup.vue"
import KsPagination from "./components/Data/KsPagination.vue"
import KsPopover from "./components/Feedback/KsPopover.vue"
import KsProgress from "./components/Data/KsProgress.vue"
import KsRadio from "./components/Form/KsRadio/KsRadio.vue"
import KsRadioButton from "./components/Form/KsRadio/KsRadioButton.vue"
import KsRadioCardGroup from "./components/Form/KsRadio/KsRadioCardGroup.vue"
import KsRadioGroup from "./components/Form/KsRadio/KsRadioGroup.vue"
import KsRow from "./components/Basic/KsRow/KsRow.vue"
import KsScrollbar from "./components/Basic/KsScrollbar.vue"
import KsSegmented from "./components/Data/KsSegmented.vue"
import KsSelect from "./components/Form/KsSelect/KsSelect.vue"
import KsSideBar from "./components/Navigation/KsSideBar/KsSideBar.vue"
import KsSideBarItem from "./components/Navigation/KsSideBar/KsSideBarItem.vue"
import KsSideBarSection from "./components/Navigation/KsSideBar/KsSideBarSection.vue"
import KsSelectableListItem from "./components/Navigation/KsSelectableListItem.vue"
import KsSkeleton from "./components/Data/KsSkeleton.vue"
import KsSplitter from "./components/Basic/KsSplitter/KsSplitter.vue"
import KsSplitterPanel from "./components/Basic/KsSplitter/KsSplitterPanel.vue"
import KsStep from "./components/Navigation/KsSteps/KsStep.vue"
import KsSteps from "./components/Navigation/KsSteps/KsSteps.vue"
import KsSwitch from "./components/Form/KsSwitch.vue"
import KsTabPane from "./components/Navigation/KsTabs/KsTabPane.vue"
import KsTabs from "./components/Navigation/KsTabs/KsTabs.vue"
import KsTable from "./components/Data/KsTable/KsTable.vue"
import KsTableColumn from "./components/Data/KsTable/KsTableColumn.vue"
import KsNoData from "./components/Data/KsNoData.vue"
import KsTag from "./components/Data/KsTag/KsTag.vue"
export type {KsTagType} from "./components/Data/KsTag/KsTag.vue"
import KsText from "./components/Basic/KsText.vue"
import KsThemePicker from "./components/Form/KsThemePicker/KsThemePicker.vue"
export type {ThemeOption} from "./components/Form/KsThemePicker/KsThemePicker.vue"
import KsTimeline from "./components/Data/KsTimeline/KsTimeline.vue"
import KsTimelineItem from "./components/Data/KsTimeline/KsTimelineItem.vue"
import KsTimePicker from "./components/Form/KsTimePicker.vue"
import KsTooltip from "./components/Feedback/KsTooltip.vue"
import KsTopNavBar from "./components/Navigation/KsTopNavBar/KsTopNavBar.vue"
import KsLogoBadge from "./components/Kestra/KsLogoBadge.vue"
import KsTree from "./components/Data/KsTree.vue"
export type {KsTreeNode, KsTreeInstance} from "./components/Data/KsTree.vue"
export type {TreeOptionProps} from "element-plus"
import KsJsonTree from "./components/Data/KsJsonTree.vue"
import KsUpload from "./components/Form/KsUpload.vue"
import KsSubMenu from "./components/Navigation/KsMenu/KsSubMenu.vue"
import KsPageHeader from "./components/Data/KsPageHeader.vue"
import KsDescriptions from "./components/Data/KsDescriptions.vue"
import KsDescriptionsItem from "./components/Data/KsDescriptionsItem.vue"
import KsCarousel from "./components/Data/KsCarousel.vue"
import KsCarouselItem from "./components/Data/KsCarouselItem.vue"
import KsResult from "./components/Feedback/KsResult.vue"
import KsBacktop from "./components/Others/KsBacktop.vue"
import KsFilterChip from "./components/Data/KsDataTable/filter/layout/FilterChip.vue"

import {vKsLoading} from "./components/Feedback/KsLoading"
export {vKsLoading} from "./components/Feedback/KsLoading"

export {KsMessage} from "./components/Feedback/KsMessage"
export {KsMessageBox} from "./components/Feedback/KsMessageBox"
export {KsNotification} from "./components/Feedback/KsNotification"

export {cssVar} from "./utils/css"
export {copyToClipboard} from "./utils/clipboard"
export * as dateUtils from "./utils/date"
export * as stringUtils from "./utils/string"
export {rowKey} from "./utils/rowKey"
export {sortFromQuery} from "./utils/tableSort"
export * as fileUtils from "./utils/file"
export * as durationUtils from "./utils/duration"
export {
    cloneDeep,
    debounce,
    deepMerge,
    escapeHtml,
    getPath,
    groupBy,
    isDeepEqual,
    isPlainObject,
    mapValues,
    setPath,
    throttle,
} from "./utils/lang"
export type {PathSegments, Scheduled} from "./utils/lang"
export * as State from "./utils/state"
export {LOG_LEVELS, STATES} from "./utils/state"
export {SECTIONS, CLUSTER_PREFIX} from "./utils/constants"
export {editorFontFamily} from "./utils/editorFont"
export {dayjs, type Dayjs} from "./date/index"
export type {KsChartSeriesItem} from "./components/Charts/KsEchart.vue"
export type {KsGraphNode, KsGraphEdge} from "./components/Charts/KsGraph.vue"
export type {KsBreadcrumbItem, KsBreadcrumbLoader} from "./components/Navigation/KsBreadcrumb/types"
export {Comparators} from "./components/Data/KsDataTable/filter/utils/filterTypes"
export {ALL_TIME_RANGE} from "./components/Data/KsDataTable/filter/utils/constants"
export {normalizeRelativeDate} from "./components/Data/KsDataTable/filter/utils/relativeDates"
export type {InputInstance, FormItemRule, FormRules, FormInstance, CascaderOption, CascaderProps} from "element-plus"
export {TooltipType, ChartRenderer, ChartFeature} from "./utils/chart"
export {designSystemLocale, setDesignSystemLocale, registerDesignSystemI18n} from "./i18n"

let i18nRegistration: Promise<void> = Promise.resolve()

/** The registration `install` started, so a caller can await it rather than leave it in flight. */
export const designSystemI18nReady = (): Promise<void> => i18nRegistration

/**
 * The lazy component imports (`KsMarkdown`, charts, `KsEditor`) still in flight, and the render of what they loaded, so a caller can await them
 * rather than leave them in flight. `ASYNC_LOADER` is Vue's own handle on the wrapper's load: it returns the same promise Vue chained its
 * `loaded` flag on, so once it settles the re-render is already queued and `nextTick` waits for it. A component the load itself mounts can start
 * a further lazy import, hence the loop.
 */
export const designSystemAsyncComponentsReady = async (): Promise<void> => {
    let started: number
    do {
        started = startedAsyncComponents.size
        await Promise.allSettled([...startedAsyncComponents].map(component => component[ASYNC_LOADER]?.()))
        await nextTick()
    } while (startedAsyncComponents.size !== started)
}
export {useDiscardGuard} from "./composables/useDiscardGuard"
export {useTopLayer} from "./composables/useTopLayer"
export type {FilterContext} from "./components/Data/KsDataTable/filter/utils/filterInjectionKeys"
export {SAVED_FILTER_ANALYTICS_INJECTION_KEY} from "./components/Data/KsDataTable/filter/utils/filterAnalytics"
export type {SavedFilterAction, SavedFilterAnalyticsEvent, SavedFilterAnalyticsTracker} from "./components/Data/KsDataTable/filter/utils/filterAnalytics"
export {applyDefaultFilters} from "./components/Data/KsDataTable/filter/composables/useDefaultFilter"
export {useRouteFilterPolicy} from "./components/Data/KsDataTable/filter/composables/useRouteFilterPolicy"
export {
    useFilterGroups,
    findLeafById,
    findLeafContaining,
    allFilters,
    newGroupId,
    emptyLeafGroup,
} from "./components/Data/KsDataTable/filter/composables/useFilterGroups"
export {useDismissedKeys} from "./components/Data/KsDataTable/filter/composables/useDismissedKeys"
export {useTableColumns} from "./components/Data/KsDataTable/filter/composables/useTableColumns"
export type {ColumnConfig, UseTableColumnsOptions} from "./components/Data/KsDataTable/filter/composables/useTableColumns"
export {EXECUTION_STATUSES, type ExecutionStatus, type ExecutionStatusModel} from "./components/Data/KsExecutionStatus/types"
export {
    decodeSearchParams,
    encodeFiltersToQuery,
    encodeFilterGroupsToQuery,
    getUniqueFilters,
    isValidFilter,
    keyOfComparator,
    getComparator,
    clearFilterQueryParams,
    isSearchPath,
    isUnrenderableFilterKey,
    findUnrenderableFilterKeys,
    serializeFiltersToString,
    parseFiltersFromString,
    validStructureSignature,
    parseFilterKey,
    decodeFilterValue,
    type DecodedParam,
    type ParsedFilterKey,
    type PrefixSegment,
} from "./components/Data/KsDataTable/filter/utils/helpers"
export {pickStarterField} from "./components/Data/KsDataTable/filter/utils/filterChipFactory"
export {
    readRouteLevelFilter,
    hasUnsupportedRouteLevelComparator,
    readAppliedLevelFilter,
    normalizeRouteLevelFilter,
    levelToRequestParams,
} from "./components/Data/KsDataTable/filter/utils/logLevelQuery"
export type {
    LevelFilterValue,
    LevelFilterDirection,
} from "./components/Data/KsDataTable/filter/utils/logLevelQuery"
export {
    normalizeRouteTimeRangeFilter,
} from "./components/Data/KsDataTable/filter/utils/timeRangeQuery"
export type {
    FilterConfiguration,
    AppliedFilter,
    FilterGroup,
    LeafFilterGroup,
    WrapperGroup,
    LogicalOperator,
    SavedFilter,
    TableOptions,
    TableProperties,
    FilterKeyConfig,
    FilterValue,
    FilterMeta,
} from "./components/Data/KsDataTable/filter/utils/filterTypes"
export {
    isWrapperGroup,
    isLeafGroup,
    flipLogical,
} from "./components/Data/KsDataTable/filter/utils/filterTypes"

const components: Record<string, Component> = {
    KsAlert,
    KsEchart,
    KsGraph,
    KsLine,
    KsBar,
    KsPie,
    KsAutocomplete,
    KsAvatar,
    KsBadge,
    KsNewBadge,
    KsBreadcrumb,
    KsBulkSelect,
    KsDrillRow,
    KsButton,
    KsButtonGroup,
    KsCard,
    KsTopologyDetails,
    KsDateAgo,
    KsDataTable,
    KsCascaderPanel,
    KsChangeReview,
    KsCheckbox,
    KsCheckboxButton,
    KsCheckboxGroup,
    KsCheckTag,
    KsCheckItem,
    KsCodeStatus,
    KsCol,
    KsCollapse,
    KsCollapseItem,
    KsColorPicker,
    KsContainer,
    KsHeader,
    KsListingPage,
    KsSettingsPage,
    KsSettingsSection,
    KsSettingRow,
    KsMain,
    KsDatePicker,
    KsDialog,
    KsDivider,
    KsDrawer,
    KsDurationPicker,
    KsDropdown,
    KsDropdownItem,
    KsDropdownMenu,
    KsEditor,
    KsEmpty,
    KsEmptyState,
    KsEntityLink,
    KsExecutionStatus,
    KsFileTag,
    KsFilter,
    KsForm,
    KsFormItem,
    KsId,
    KsIcon,
    KsIconButton,
    KsInput,
    KsInputNumber,
    KsPassword,
    KsPasswordRequirements,
    KsLink,
    KsMarkdown,
    KsMenu,
    KsMenuItem,
    KsOption,
    KsOptionGroup,
    KsPagination,
    KsPopover,
    KsProgress,
    KsRadio,
    KsRadioButton,
    KsRadioCardGroup,
    KsRadioGroup,
    KsRow,
    KsScrollbar,
    KsSearch,
    KsSegmented,
    KsSelect,
    KsSideBar,
    KsSideBarItem,
    KsSideBarSection,
    KsSelectableListItem,
    KsSkeleton,
    KsSplitter,
    KsSplitterPanel,
    KsStep,
    KsSteps,
    KsSwitch,
    KsTabPane,
    KsTabs,
    KsTable,
    KsTableColumn,
    KsNoData,
    KsTag,
    KsLogoBadge,
    KsText,
    KsThemePicker,
    KsTimeline,
    KsTimelineItem,
    KsTimePicker,
    KsTooltip,
    KsTopNavBar,
    KsTree,
    KsJsonTree,
    KsUpload,
    KsSubMenu,
    KsPageHeader,
    KsDescriptions,
    KsDescriptionsItem,
    KsCarousel,
    KsCarouselItem,
    KsResult,
    KsBacktop,
}

export {
    KsAlert,
    KsEchart,
    KsGraph,
    KsLine,
    KsBar,
    KsPie,
    KsAutocomplete,
    KsAvatar,
    KsBadge,
    KsNewBadge,
    KsBreadcrumb,
    KsBulkSelect,
    KsDrillRow,
    KsButton,
    KsButtonGroup,
    KsCard,
    KsTopologyDetails,
    KsDateAgo,
    KsDataTable,
    KsCascaderPanel,
    KsChangeReview,
    KsCheckbox,
    KsCheckboxButton,
    KsCheckboxGroup,
    KsCheckTag,
    KsCheckItem,
    KsCodeStatus,
    KsCol,
    KsCollapse,
    KsCollapseItem,
    KsColorPicker,
    KsContainer,
    KsHeader,
    KsListingPage,
    KsSettingsPage,
    KsSettingsSection,
    KsSettingRow,
    KsMain,
    KsDatePicker,
    KsDialog,
    KsDivider,
    KsDrawer,
    KsDurationPicker,
    KsDropdown,
    KsDropdownItem,
    KsDropdownMenu,
    KsEditor,
    KsEmpty,
    KsEmptyState,
    KsEntityLink,
    KsExecutionStatus,
    KsFileTag,
    KsFilter,
    KsForm,
    KsFormItem,
    KsId,
    KsIcon,
    KsIconButton,
    KsInput,
    KsInputNumber,
    KsPassword,
    KsPasswordRequirements,
    KsLink,
    KsMarkdown,
    KsMenu,
    KsMenuItem,
    KsOption,
    KsOptionGroup,
    KsPagination,
    KsPopover,
    KsProgress,
    KsRadio,
    KsRadioButton,
    KsRadioCardGroup,
    KsRadioGroup,
    KsRow,
    KsScrollbar,
    KsSearch,
    KsSegmented,
    KsSelect,
    KsSideBar,
    KsSideBarItem,
    KsSideBarSection,
    KsSelectableListItem,
    KsSkeleton,
    KsSplitter,
    KsSplitterPanel,
    KsStep,
    KsSteps,
    KsSwitch,
    KsTabPane,
    KsTabs,
    KsTable,
    KsTableColumn,
    KsNoData,
    KsTag,
    KsLogoBadge,
    KsText,
    KsThemePicker,
    KsTimeline,
    KsTimelineItem,
    KsTimePicker,
    KsTooltip,
    KsTopNavBar,
    KsTree,
    KsJsonTree,
    KsUpload,
    KsSubMenu,
    KsPageHeader,
    KsDescriptions,
    KsDescriptionsItem,
    KsCarousel,
    KsCarouselItem,
    KsResult,
    KsBacktop,
    KsFilterChip,
}

const KestraDesignSystem = {
    install(app: App) {
        const installedApp = app as InstalledApp
        if (!installedApp[INSTALLED_KEY]) {
            // Every Ks* component imports its own El* dependency directly, so global registration
            // is unneeded and only defeats tree-shaking of the ~96 Element Plus components. The
            // services below still need app.use(): it's what wires their _context to this app, so
            // their detached render trees (e.g. an ElNotification's content) can still resolve
            // globally-registered Ks* components like KsButton/KsMarkdown.
            installedApp[INSTALLED_KEY] = true
            provideGlobalConfig({namespace: "kel"}, app, true)
            for (const plugin of [ElInfiniteScroll, ElLoading, ElMessage, ElMessageBox, ElNotification, ElPopoverDirective]) {
                app.use(plugin)
            }
        }
        for (const [name, component] of Object.entries(components)) {
            app.component(name, component)
        }
        app.directive("ks-loading", vKsLoading)

        const symbol = (app as unknown as {__VUE_I18N_SYMBOL__?: symbol}).__VUE_I18N_SYMBOL__
        const i18n = symbol ? (app._context.provides[symbol] as I18n | undefined) : undefined
        // Chained rather than replaced, so a second install cannot drop a pending registration and
        // leave its locale imports unawaitable; settled either way, so one failure blocks no other.
        if (i18n) {
            const register = () => registerDesignSystemI18n(i18n)
            i18nRegistration = i18nRegistration.then(register, register)
        }
    },
}

export default KestraDesignSystem

declare module "vue" {
    interface GlobalComponents {
        KsAlert: typeof KsAlert
        KsEchart: typeof KsEchart
        KsGraph: typeof KsGraph
        KsLine: typeof KsLine
        KsBar: typeof KsBar
        KsPie: typeof KsPie
        KsAutocomplete: typeof KsAutocomplete
        KsAvatar: typeof KsAvatar
        KsBadge: typeof KsBadge
        KsNewBadge: typeof KsNewBadge
        KsBreadcrumb: typeof KsBreadcrumb
        KsDrillRow: typeof KsDrillRow
        KsButton: typeof KsButton
        KsButtonGroup: typeof KsButtonGroup
        KsCard: typeof KsCard
        KsTopologyDetails: typeof KsTopologyDetails
        KsDateAgo: typeof KsDateAgo
        KsDataTable: typeof KsDataTable
        KsCascaderPanel: typeof KsCascaderPanel
        KsChangeReview: typeof KsChangeReview
        KsCheckbox: typeof KsCheckbox
        KsCheckboxButton: typeof KsCheckboxButton
        KsCheckboxGroup: typeof KsCheckboxGroup
        KsCheckTag: typeof KsCheckTag
        KsCheckItem: typeof KsCheckItem
        KsCodeStatus: typeof KsCodeStatus
        KsCol: typeof KsCol
        KsCollapse: typeof KsCollapse
        KsCollapseItem: typeof KsCollapseItem
        KsColorPicker: typeof KsColorPicker
        KsContainer: typeof KsContainer
        KsHeader: typeof KsHeader
        KsListingPage: typeof KsListingPage
        KsSettingsPage: typeof KsSettingsPage
        KsSettingsSection: typeof KsSettingsSection
        KsSettingRow: typeof KsSettingRow
        KsMain: typeof KsMain
        KsDatePicker: typeof KsDatePicker
        KsDescriptions: typeof KsDescriptions
        KsDescriptionsItem: typeof KsDescriptionsItem
        KsDialog: typeof KsDialog
        KsDivider: typeof KsDivider
        KsDrawer: typeof KsDrawer
        KsDurationPicker: typeof KsDurationPicker
        KsEditor: typeof KsEditor
        KsDropdown: typeof KsDropdown
        KsDropdownItem: typeof KsDropdownItem
        KsDropdownMenu: typeof KsDropdownMenu
        KsEmpty: typeof KsEmpty
        KsEmptyState: typeof KsEmptyState
        KsEntityLink: typeof KsEntityLink
        KsExecutionStatus: typeof KsExecutionStatus
        KsFileTag: typeof KsFileTag
        KsFilter: typeof KsFilter
        KsForm: typeof KsForm
        KsFormItem: typeof KsFormItem
        KsId: typeof KsId
        KsIcon: typeof KsIcon
        KsIconButton: typeof KsIconButton
        KsInput: typeof KsInput
        KsInputNumber: typeof KsInputNumber
        KsPassword: typeof KsPassword
        KsPasswordRequirements: typeof KsPasswordRequirements
        KsLink: typeof KsLink
        KsMarkdown: typeof KsMarkdown
        KsMenu: typeof KsMenu
        KsMenuItem: typeof KsMenuItem
        KsOption: typeof KsOption
        KsOptionGroup: typeof KsOptionGroup
        KsPagination: typeof KsPagination
        KsPopover: typeof KsPopover
        KsProgress: typeof KsProgress
        KsRadio: typeof KsRadio
        KsRadioButton: typeof KsRadioButton
        KsRadioCardGroup: typeof KsRadioCardGroup
        KsRadioGroup: typeof KsRadioGroup
        KsRow: typeof KsRow
        KsScrollbar: typeof KsScrollbar
        KsSearch: typeof KsSearch
        KsSegmented: typeof KsSegmented
        KsSelect: typeof KsSelect
        KsSideBar: typeof KsSideBar
        KsSideBarItem: typeof KsSideBarItem
        KsSideBarSection: typeof KsSideBarSection
        KsSelectableListItem: typeof KsSelectableListItem
        KsSkeleton: typeof KsSkeleton
        KsSplitter: typeof KsSplitter
        KsSplitterPanel: typeof KsSplitterPanel
        KsStep: typeof KsStep
        KsSteps: typeof KsSteps
        KsSwitch: typeof KsSwitch
        KsTabPane: typeof KsTabPane
        KsTabs: typeof KsTabs
        KsTable: typeof KsTable
        KsTableColumn: typeof KsTableColumn
        KsNoData: typeof KsNoData
        KsTag: typeof KsTag
        KsLogoBadge: typeof KsLogoBadge
        KsText: typeof KsText
        KsThemePicker: typeof KsThemePicker
        KsTimeline: typeof KsTimeline
        KsTimelineItem: typeof KsTimelineItem
        KsTimePicker: typeof KsTimePicker
        KsTooltip: typeof KsTooltip
        KsTopNavBar: typeof KsTopNavBar
        KsTree: typeof KsTree
        KsJsonTree: typeof KsJsonTree
        KsUpload: typeof KsUpload
    }

    interface GlobalDirectives {
        vKsLoading: typeof vKsLoading
    }
}
