<template>
    <TopNavBar :title="routeInfo.title" />

    <KsSettingsPage>
        <KsSettingsSection :heading="$t('settings.blocks.configuration.label')">
            <KsSettingRow
                v-if="allowDefaultNamespace"
                :label="$t('settings.blocks.configuration.fields.default_namespace')"
                :description="$t('settings.blocks.configuration.descriptions.default_namespace')"
            >
                <NamespaceSelect fit :autoDefault="false" :modelValue="settings.defaultNamespace ?? undefined" @update:model-value="onNamespace" />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.log_level')"
                :description="$t('settings.blocks.configuration.descriptions.log_level')"
            >
                <LogLevelSelector fit :value="settings.defaultLogLevel" @update:model-value="onLogLevel" />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.log_display')"
                :description="$t('settings.blocks.configuration.descriptions.log_display')"
            >
                <KsSelect data-test="basic-settings-log-display-select" fit :modelValue="settings.logDisplay" @update:model-value="onLogDisplay">
                    <KsOption v-for="item in logDisplayOptions" :key="item.value" :label="item.text" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.editor_type')"
                :description="$t('settings.blocks.configuration.descriptions.editor_type')"
            >
                <KsSelect data-test="basic-settings-editor-type-select" fit :modelValue="settings.editorType" @update:model-value="onEditorType">
                    <KsOption v-for="item in editorTypeOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.topology_orientation')"
                :description="$t('settings.blocks.configuration.descriptions.topology_orientation')"
            >
                <KsSelect data-test="basic-settings-topology-orientation-select" fit :modelValue="settings.topologyOrientation" @update:model-value="onTopologyOrientation">
                    <KsOption v-for="item in topologyOrientationOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.task_edit_default_mode')"
                :description="$t('settings.blocks.configuration.descriptions.task_edit_default_mode')"
            >
                <KsSelect data-test="basic-settings-task-edit-default-mode-select" fit :modelValue="settings.taskEditDefaultMode" @update:model-value="onTaskEditDefaultMode">
                    <KsOption v-for="item in taskEditDefaultModeOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.execute_flow')"
                :description="$t('settings.blocks.configuration.descriptions.execute_flow')"
            >
                <KsSelect data-test="basic-settings-execute-flow-behaviour-select" fit :modelValue="settings.executeFlowBehaviour" @update:model-value="onExecuteFlowBehaviour">
                    <KsOption v-for="item in executeFlowOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.execute_default_tab')"
                :description="$t('settings.blocks.configuration.descriptions.execute_default_tab')"
            >
                <KsSelect data-test="basic-settings-execute-default-tab-select" fit :modelValue="settings.executeDefaultTab" @update:model-value="onExecuteDefaultTab">
                    <KsOption v-for="item in executeDefaultTabOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.flow_default_tab')"
                :description="$t('settings.blocks.configuration.descriptions.flow_default_tab')"
            >
                <KsSelect data-test="basic-settings-flow-default-tab-select" fit :modelValue="settings.flowDefaultTab" @update:model-value="onFlowDefaultTab">
                    <KsOption v-for="item in flowDefaultTabOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.triggers_default_tab')"
                :description="$t('settings.blocks.configuration.descriptions.triggers_default_tab')"
            >
                <KsSelect data-test="basic-settings-triggers-default-tab-select" fit :modelValue="settings.triggersDefaultTab" @update:model-value="onTriggersDefaultTab">
                    <KsOption v-for="item in triggersDefaultTabOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.auto_refresh_interval')"
                :description="$t('settings.blocks.configuration.descriptions.auto_refresh_interval')"
            >
                <KsSelect data-test="basic-settings-auto-refresh-interval-select" fit :modelValue="settings.autoRefreshInterval" @update:model-value="onAutoRefreshInterval">
                    <KsOption v-for="item in autoRefreshOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.playground')"
                :description="$t('settings.blocks.configuration.descriptions.playground')"
            >
                <KsSwitch
                    data-test="basic-settings-editor-playground-switch"
                    :aria-label="$t('settings.blocks.configuration.fields.playground')"
                    :modelValue="settings.editorPlayground"
                    @change="onEditorPlayground"
                />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.open_docs_tab')"
                :description="$t('settings.blocks.configuration.descriptions.open_docs_tab')"
            >
                <KsSwitch
                    :aria-label="$t('settings.blocks.configuration.fields.open_docs_tab')"
                    :modelValue="settings.editorOpenDocsTab"
                    data-test="open-docs-tab-switch"
                    @change="onEditorOpenDocsTab"
                />
            </KsSettingRow>

            <KsSettingRow
                stacked
                :label="$t('settings.blocks.configuration.fields.flow_template')"
                :description="$t('settings.blocks.configuration.descriptions.flow_template')"
            >
                <div class="flow-template">
                    <KsEditor
                        v-bind="editorBindings"
                        v-model="settings.flowTemplate"
                        lang="yaml"
                        :options="{fullHeight: false, lineNumbers: true}"
                        :navbar="false"
                        class="flow-template-editor"
                        data-test="flow-template-editor"
                        @focusout="onFlowTemplate"
                    />

                    <div class="flow-template-footer">
                        <KsAlert
                            v-if="flowTemplateError"
                            type="warning"
                            :closable="false"
                            class="flow-template-error"
                            data-test="flow-template-error"
                        >
                            {{ $t(`settings.blocks.configuration.flow_template_error.${flowTemplateError.errorCode}`) }}
                            <template v-if="flowTemplateError.parseMessage">
                                <br>
                                <KsText class="flow-template-error-detail">{{ flowTemplateError.parseMessage }}</KsText>
                            </template>
                        </KsAlert>

                        <KsButton
                            link
                            class="flow-template-reset"
                            :disabled="!settings.flowTemplate.trim()"
                            data-test="flow-template-reset"
                            @click="onFlowTemplateReset"
                        >
                            {{ $t("settings.blocks.configuration.flow_template_reset") }}
                        </KsButton>
                    </div>
                </div>
            </KsSettingRow>
        </KsSettingsSection>

        <KsSettingsSection :heading="$t('settings.blocks.theme.label')">
            <KsSettingRow
                stacked
                :label="$t('settings.blocks.theme.fields.color_mode')"
            >
                <template #description>
                    <span>{{ $t("settings.blocks.theme.descriptions.color_mode") }}</span><br>
                    <i18n-t keypath="settings.blocks.theme.descriptions.color_mode_shortcut" tag="span" scope="global">
                        <template #ctrl><kbd class="shortcut-key">Ctrl</kbd></template>
                        <template #shift><kbd class="shortcut-key">Shift</kbd></template>
                        <template #key><kbd class="shortcut-key">L</kbd></template>
                    </i18n-t>
                </template>
                <KsThemePicker data-test="basic-settings-theme-picker" :modelValue="settings.theme" :options="themeOptions" @update:model-value="onTheme" />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.app_font_size')"
                :description="$t('settings.blocks.theme.descriptions.app_font_size')"
            >
                <KsSelect data-test="basic-settings-app-font-size-select" fit :modelValue="settings.appFontSize" @update:model-value="onAppFontSize">
                    <KsOption v-for="item in appFontSizeOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.logs_font_size')"
                :description="$t('settings.blocks.theme.descriptions.logs_font_size')"
            >
                <KsSelect data-test="basic-settings-logs-font-size-select" fit :modelValue="logsFontSize" @update:model-value="onLogsFontSize">
                    <KsOption v-for="item in fontSizeOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_font_size')"
                :description="$t('settings.blocks.theme.descriptions.editor_font_size')"
            >
                <KsSelect data-test="basic-settings-effective-editor-font-size-select" fit :modelValue="effectiveEditorFontSize" @update:model-value="onFontSize">
                    <KsOption v-for="item in fontSizeOptions" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_font_family')"
                :description="$t('settings.blocks.theme.descriptions.editor_font_family')"
            >
                <KsSelect data-test="basic-settings-editor-font-family-select" fit :modelValue="settings.editorFontFamily" @update:model-value="onFontFamily">
                    <KsOption v-for="item in fontFamilyOptions" :key="item.value" :label="item.text" :value="item.value">
                        <span :style="{fontFamily: item.value}">{{ item.text }}</span>
                    </KsOption>
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_dark_theme')"
                :description="$t('settings.blocks.theme.descriptions.editor_dark_theme')"
            >
                <KsSelect fit data-test="editor-dark-theme" :modelValue="editorDarkTheme ?? MATCH_APP_THEME" @update:model-value="onEditorDarkTheme">
                    <KsOption v-for="item in editorThemeOptions('dark')" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_light_theme')"
                :description="$t('settings.blocks.theme.descriptions.editor_light_theme')"
            >
                <KsSelect fit data-test="editor-light-theme" :modelValue="editorLightTheme ?? MATCH_APP_THEME" @update:model-value="onEditorLightTheme">
                    <KsOption v-for="item in editorThemeOptions('light')" :key="item.value" :label="item.label" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_folding_stratgy')"
                :description="$t('settings.blocks.theme.descriptions.editor_folding_stratgy')"
            >
                <KsSwitch
                    data-test="basic-settings-autofold-text-editor-switch"
                    :aria-label="$t('settings.blocks.theme.fields.editor_folding_stratgy')"
                    :modelValue="settings.autofoldTextEditor"
                    @change="onAutofold"
                />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_hover_description')"
                :description="$t('settings.blocks.theme.descriptions.editor_hover_description')"
            >
                <KsSwitch
                    data-test="basic-settings-hover-text-editor-switch"
                    :aria-label="$t('settings.blocks.theme.fields.editor_hover_description')"
                    :modelValue="settings.hoverTextEditor"
                    @change="onHover"
                />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.editor_pebble_hover')"
                :description="$t('settings.blocks.theme.descriptions.editor_pebble_hover')"
            >
                <KsSwitch
                    data-test="basic-settings-pebble-hover-switch"
                    :aria-label="$t('settings.blocks.theme.fields.editor_pebble_hover')"
                    :modelValue="settings.pebbleHover"
                    @change="onPebbleHover"
                />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.environment_name')"
                :description="isEnvNameFromConfig ? $t('settings.blocks.theme.fields.environment_name_tooltip') : $t('settings.blocks.theme.descriptions.environment_name')"
            >
                <KsInput
                    data-test="basic-settings-env-name-input"
                    v-model="settings.envName"
                    @change="onEnvName"
                    :placeholder="$t('name')"
                    clearable
                />
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.theme.fields.environment_color')"
                :description="$t('settings.blocks.theme.descriptions.environment_color')"
            >
                <KsColorPicker
                    data-test="basic-settings-env-color-picker"
                    :modelValue="settings.envColor"
                    @change="onEnvColor"
                    showAlpha
                />
            </KsSettingRow>
        </KsSettingsSection>

        <KsSettingsSection v-if="menu.some((section) => section.child?.length)" :heading="$t('settings.blocks.sidebar.label')">
            <KsSettingRow
                :label="$t('settings.blocks.sidebar.fields.items')"
                :description="$t('settings.blocks.sidebar.descriptions.items')"
            >
                <KsButton data-test="basic-settings-show-sidebar-customize" @click="showSidebarCustomize = true">
                    {{ $t("customize sidebar") }}
                </KsButton>
            </KsSettingRow>
        </KsSettingsSection>

        <KsSettingsSection :heading="$t('settings.blocks.localization.label')">
            <KsSettingRow
                :label="$t('settings.blocks.configuration.fields.language')"
                :description="$t('settings.blocks.localization.descriptions.language')"
            >
                <KsSelect data-test="basic-settings-lang-select" fit :modelValue="settings.lang" @update:model-value="onLang">
                    <KsOption v-for="item in langOptions" :key="item.value" :label="item.text" :value="item.value" />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.localization.fields.time_zone')"
                :description="$t('settings.blocks.localization.descriptions.time_zone')"
            >
                <KsSelect data-test="basic-settings-timezone-select" fit :modelValue="settings.timezone" @update:model-value="onTimezone" filterable>
                    <KsOption
                        v-for="item in zonesWithOffset"
                        :key="item.zone"
                        :label="`${item.zone} (UTC${item.offset === 0 ? '' : item.formattedOffset})`"
                        :value="item.zone"
                    />
                </KsSelect>
            </KsSettingRow>

            <KsSettingRow
                :label="$t('settings.blocks.localization.fields.date_format')"
                :description="$t('settings.blocks.localization.descriptions.date_format')"
            >
                <KsSelect data-test="basic-settings-date-format-select" fit :modelValue="settings.dateFormat" @update:model-value="onDateFormat" :key="localeKey">
                    <KsOption
                        v-for="item in dateFormats"
                        :key="settings.timezone + item.value"
                        :label="formatDate(item.value)"
                        :value="item.value"
                    />
                </KsSelect>
            </KsSettingRow>
        </KsSettingsSection>
    </KsSettingsPage>

    <SidebarCustomizeModal v-model="showSidebarCustomize" :menu="menu" />
</template>

<script setup lang="ts">
    import {computed, reactive, ref, watch, onMounted} from "vue"
    import {useI18n} from "vue-i18n"
    import {dateUtils, dayjs, editorFontFamily} from "@kestra-io/design-system"
    import useRouteContext from "../../composables/useRouteContext"
    import {useToast} from "../../utils/toast"
    import {date as dateFilter} from "../../utils/filters"
    import * as Utils from "../../utils/utils"
    import type {SelectedTheme} from "../../utils/utils"
    import {logDisplayTypes, storageKeys, executeFlowBehaviours, taskEditDefaultModes, topologyOrientations} from "../../utils/constants"
    import {DEFAULT_EXECUTION_TAB} from "../executions/executionTabs"
    import {applyFontScale, APP_FONT_SIZE_KEY, type AppFontSizeMode} from "../../utils/appFontSize"
    import {appFontSizeMode, logsFontSizeOverride, effectiveEditorFontSize, editorFontSizeOverride, logsFontSize} from "../../composables/useLogDisplay"
    import {editorDarkTheme, editorLightTheme} from "../../composables/useTheme"
    import {themes, type ThemeKind} from "@kestra-io/plumage"
    import {defaultNamespace} from "../../composables/useNamespaces"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {validateFlowTemplate, type FlowTemplateValidation} from "../../utils/newFlowTemplate"
    import {useMiscStore} from "override/stores/misc"
    import {useLayoutStore} from "../../stores/layout"
    import {useLeftMenu} from "override/components/useLeftMenu"

    import TopNavBar from "../../components/layout/TopNavBar.vue"
    import NamespaceSelect from "../../components/namespaces/components/NamespaceSelect.vue"
    import LogLevelSelector from "../../components/logs/LogLevelSelector.vue"
    import {KsThemePicker, type ThemeOption} from "@kestra-io/design-system"
    import SidebarCustomizeModal from "../layout/SidebarCustomizeModal.vue"
    import {KsButton} from "@kestra-io/design-system"

    const FONT_SIZES = [10, 11, 12, 13, 14, 15, 16, 18, 20]
    const AUTO_REFRESH_INTERVALS = [5, 10, 15, 30, 60, 120]

    const CONFIG = "settings.blocks.configuration"
    const THEME = "settings.blocks.theme"
    const LOCALE = "settings.blocks.localization"
    const MATCH_APP_THEME = "app"

    const SETTING_TOASTS = {
        [storageKeys.DEFAULT_NAMESPACE]: [`${CONFIG}.fields.default_namespace`, `${CONFIG}.descriptions.default_namespace`],
        [storageKeys.DEFAULT_LOG_LEVEL]: [`${CONFIG}.fields.log_level`, `${CONFIG}.descriptions.log_level`],
        [storageKeys.LOG_DISPLAY]: [`${CONFIG}.fields.log_display`, `${CONFIG}.descriptions.log_display`],
        [storageKeys.EDITOR_VIEW_TYPE]: [`${CONFIG}.fields.editor_type`, `${CONFIG}.descriptions.editor_type`],
        [storageKeys.TASK_EDIT_DEFAULT_MODE]: [`${CONFIG}.fields.task_edit_default_mode`, `${CONFIG}.descriptions.task_edit_default_mode`],
        [storageKeys.EXECUTE_FLOW_BEHAVIOUR]: [`${CONFIG}.fields.execute_flow`, `${CONFIG}.descriptions.execute_flow`],
        [storageKeys.EXECUTION_DEFAULT_TAB]: [`${CONFIG}.fields.execute_default_tab`, `${CONFIG}.descriptions.execute_default_tab`],
        [storageKeys.FLOW_DEFAULT_TAB]: [`${CONFIG}.fields.flow_default_tab`, `${CONFIG}.descriptions.flow_default_tab`],
        [storageKeys.TRIGGERS_DEFAULT_TAB]: [`${CONFIG}.fields.triggers_default_tab`, `${CONFIG}.descriptions.triggers_default_tab`],
        [storageKeys.AUTO_REFRESH_INTERVAL]: [`${CONFIG}.fields.auto_refresh_interval`, `${CONFIG}.descriptions.auto_refresh_interval`],
        [storageKeys.EDITOR_PLAYGROUND]: [`${CONFIG}.fields.playground`, `${CONFIG}.descriptions.playground`],
        [storageKeys.EDITOR_OPEN_DOCS_TAB]: [`${CONFIG}.fields.open_docs_tab`, `${CONFIG}.descriptions.open_docs_tab`],
        [storageKeys.FLOW_TEMPLATE]: [`${CONFIG}.fields.flow_template`, `${CONFIG}.descriptions.flow_template`],
        [APP_FONT_SIZE_KEY]: [`${THEME}.fields.app_font_size`, `${THEME}.descriptions.app_font_size`],
        [storageKeys.LOGS_FONT_SIZE]: [`${THEME}.fields.logs_font_size`, `${THEME}.descriptions.logs_font_size`],
        [storageKeys.EDITOR_FONT_FAMILY]: [`${THEME}.fields.editor_font_family`, `${THEME}.descriptions.editor_font_family`],
        [storageKeys.EDITOR_FONT_SIZE]: [`${THEME}.fields.editor_font_size`, `${THEME}.descriptions.editor_font_size`],
        [storageKeys.EDITOR_DARK_THEME]: [`${THEME}.fields.editor_dark_theme`, `${THEME}.descriptions.editor_dark_theme`],
        [storageKeys.EDITOR_LIGHT_THEME]: [`${THEME}.fields.editor_light_theme`, `${THEME}.descriptions.editor_light_theme`],
        [storageKeys.AUTOFOLD_TEXT_EDITOR]: [`${THEME}.fields.editor_folding_stratgy`, `${THEME}.descriptions.editor_folding_stratgy`],
        [storageKeys.HOVER_TEXT_EDITOR]: [`${THEME}.fields.editor_hover_description`, `${THEME}.descriptions.editor_hover_description`],
        [storageKeys.PEBBLE_HOVER]: [`${THEME}.fields.editor_pebble_hover`, `${THEME}.descriptions.editor_pebble_hover`],
        [storageKeys.TIMEZONE_STORAGE_KEY]: [`${LOCALE}.fields.time_zone`, `${LOCALE}.descriptions.time_zone`],
        [storageKeys.DATE_FORMAT_STORAGE_KEY]: [`${LOCALE}.fields.date_format`, `${LOCALE}.descriptions.date_format`],
    }

    withDefaults(defineProps<{allowDefaultNamespace?: boolean}>(), {allowDefaultNamespace: true})

    const {t} = useI18n()
    const toast = useToast()
    const miscStore = useMiscStore()
    const layoutStore = useLayoutStore()
    const {menu} = useLeftMenu()
    const showSidebarCustomize = ref(false)
    const editorBindings = useEditorBindings()
    const flowTemplateError = ref<FlowTemplateValidation | undefined>()

    const routeInfo = computed(() => ({title: t("settings.label")}))
    useRouteContext(routeInfo)

    const settings = reactive({
        defaultNamespace: defaultNamespace(),
        defaultLogLevel: localStorage.getItem(storageKeys.DEFAULT_LOG_LEVEL) || "INFO",
        logDisplay: localStorage.getItem(storageKeys.LOG_DISPLAY) || logDisplayTypes.DEFAULT,
        editorType: localStorage.getItem(storageKeys.EDITOR_VIEW_TYPE) || "YAML",
        topologyOrientation: localStorage.getItem(storageKeys.DEFAULT_TOPOLOGY_ORIENTATION) || topologyOrientations.VERTICAL,
        taskEditDefaultMode: localStorage.getItem(storageKeys.TASK_EDIT_DEFAULT_MODE) || taskEditDefaultModes.MODAL,
        executeFlowBehaviour: localStorage.getItem(storageKeys.EXECUTE_FLOW_BEHAVIOUR) || executeFlowBehaviours.SAME_TAB,
        executeDefaultTab: localStorage.getItem(storageKeys.EXECUTION_DEFAULT_TAB) || DEFAULT_EXECUTION_TAB,
        flowDefaultTab: localStorage.getItem(storageKeys.FLOW_DEFAULT_TAB) || "edit",
        triggersDefaultTab: localStorage.getItem(storageKeys.TRIGGERS_DEFAULT_TAB) || "add",
        autoRefreshInterval: parseInt(localStorage.getItem(storageKeys.AUTO_REFRESH_INTERVAL) ?? "") || 10,
        theme: Utils.getSelectedTheme(),
        appFontSize: appFontSizeMode.value,
        editorFontFamily: editorFontFamily(),
        autofoldTextEditor: localStorage.getItem(storageKeys.AUTOFOLD_TEXT_EDITOR) === "true",
        hoverTextEditor: localStorage.getItem(storageKeys.HOVER_TEXT_EDITOR) === "true",
        pebbleHover: localStorage.getItem(storageKeys.PEBBLE_HOVER) !== "false",
        lang: Utils.getLang(),
        timezone: dateUtils.currentTimezone(),
        dateFormat: localStorage.getItem(storageKeys.DATE_FORMAT_STORAGE_KEY) || "llll",
        editorPlayground: localStorage.getItem(storageKeys.EDITOR_PLAYGROUND) !== "false",
        editorOpenDocsTab: localStorage.getItem(storageKeys.EDITOR_OPEN_DOCS_TAB) !== "false",
        envName: layoutStore.envName || miscStore.configs?.environment?.name,
        envColor: layoutStore.envColor || miscStore.configs?.environment?.color,
        flowTemplate: localStorage.getItem(storageKeys.FLOW_TEMPLATE) ?? "",
    })

    const isEnvNameFromConfig = computed(() =>
        !layoutStore.envName && !!miscStore.configs?.environment?.name,
    )

    const zonesWithOffset = dateUtils.timezonesWithOffset(settings.timezone)

    const now = dayjs()
    const localeKey = dateUtils.currentLocale()

    const formatDate = (format: string) => dateFilter(now.toISOString(), format)

    const editorTypeOptions = computed(() => [
        {label: t("no_code.labels.yaml"), value: "YAML"},
        {label: t("no_code.labels.no_code"), value: "NO_CODE"},
    ])

    const topologyOrientationOptions = computed(() => [
        {label: t("settings.blocks.configuration.topology_orientation_options.vertical"), value: topologyOrientations.VERTICAL},
        {label: t("settings.blocks.configuration.topology_orientation_options.horizontal"), value: topologyOrientations.HORIZONTAL},
    ])

    const taskEditDefaultModeOptions = computed(() => [
        {label: t("settings.blocks.configuration.task_edit_default_mode_options.modal"), value: taskEditDefaultModes.MODAL},
        {label: t("settings.blocks.configuration.task_edit_default_mode_options.tab"), value: taskEditDefaultModes.TAB},
    ])

    const executeFlowOptions = computed(() => Object.values(executeFlowBehaviours).map((item) => ({
        value: item,
        label: t(`open in ${item}`),
    })))

    const logDisplayOptions = computed(() => [
        {value: logDisplayTypes.ERROR, text: t("expand error")},
        {value: logDisplayTypes.ALL, text: t("expand all")},
        {value: logDisplayTypes.HIDDEN, text: t("collapse all")},
    ])

    const fontSizeOptions = computed(() => FONT_SIZES.map((size) => ({value: size, label: `${size}px`})))

    const appFontSizeOptions = computed<{value: AppFontSizeMode; label: string}[]>(() => [
        {value: "small", label: t("settings.blocks.theme.app_font_size_options.small")},
        {value: "medium", label: t("settings.blocks.theme.app_font_size_options.medium")},
        {value: "large", label: t("settings.blocks.theme.app_font_size_options.large")},
    ])

    function editorThemeOptions(kind: ThemeKind) {
        return [
            {value: MATCH_APP_THEME, label: t(`${THEME}.editor_theme_options.match_app`)},
            ...themes.filter((theme) => theme.kind === kind).map((theme) => ({value: theme.name, label: theme.displayName})),
        ]
    }

    const autoRefreshOptions = computed(() => AUTO_REFRESH_INTERVALS.map((seconds) => ({value: seconds, label: `${seconds}`})))

    const fontFamilyOptions = computed(() => [
        {value: "'JetBrains Mono', monospace", text: "JetBrains Mono"},
        {value: "'Source Code Pro', monospace", text: "Source Code Pro"},
        {value: "'Courier New', monospace", text: "Courier"},
        {value: "'Times New Roman', serif", text: "Times New Roman"},
        {value: "'Book Antiqua', serif", text: "Book Antiqua"},
        {value: "'Times New Roman Arabic', serif", text: "Times New Roman Arabic"},
        {value: "'SimSun', sans-serif", text: "SimSun"},
    ])

    const langOptions = computed(() => [
        {value: "en", text: "English"},
        {value: "fr", text: "French"},
        {value: "de", text: "German"},
        {value: "pl", text: "Polish"},
        {value: "it", text: "Italian"},
        {value: "es", text: "Spanish"},
        {value: "pt", text: "Portuguese"},
        {value: "pt_BR", text: "Portuguese (Brazil)"},
        {value: "ru", text: "Russian"},
        {value: "zh_CN", text: "Chinese"},
        {value: "ja", text: "Japanese"},
        {value: "ko", text: "Korean"},
        {value: "hi", text: "Hindi"},
        {value: "tr", text: "Turkish"},
        {value: "sv", text: "Swedish"},
    ])

    const themeOptions = computed<ThemeOption[]>(() => [
        {value: "dark-2", label: t("settings.blocks.theme.color_modes.dark_2"), preview: "dark-2"},
        {value: "dark", label: t("settings.blocks.theme.color_modes.dark_1"), preview: "dark"},
        {value: "light", label: t("settings.blocks.theme.color_modes.light"), preview: "light"},
        {value: "syncWithSystem", label: t("settings.blocks.theme.color_modes.sync"), preview: "sync"},
    ])

    const executeDefaultTabOptions = computed(() => [
        {value: "overview", label: t("overview")},
        {value: "gantt", label: t("gantt")},
        {value: "logs", label: t("logs")},
        {value: "outputs", label: t("outputs")},
        {value: "metrics", label: t("metrics")},
    ])

    const flowDefaultTabOptions = computed(() => [
        {value: "overview", label: t("overview")},
        {value: "executions", label: t("executions")},
        {value: "edit", label: t("edit")},
        {value: "revisions", label: t("revisions")},
        {value: "triggers", label: t("triggers")},
        {value: "logs", label: t("logs")},
        {value: "metrics", label: t("metrics")},
        {value: "dependencies", label: t("dependencies")},
        {value: "concurrency", label: t("concurrency")},
        {value: "audit-logs", label: t("auditlogs")},
    ])

    const triggersDefaultTabOptions = computed(() => [
        {value: "add", label: t("triggers_tabs_add")},
        {value: "manage", label: t("triggers_tabs_manage")},
    ])

    const dateFormats = [
        {value: "YYYY-MM-DDTHH:mm:ssZ"},
        {value: "YYYY-MM-DD hh:mm:ss A"},
        {value: "DD/MM/YYYY HH:mm:ss"},
        {value: "MM/DD/YYYY HH:mm:ss"},
        {value: "YYYY.MM.DD HH:mm:ss"},
        {value: "DD.MM.YYYY HH:mm:ss"},
        {value: "YYYY-MM-DD HH:mm:ss.SSS"},
        {value: "HH:mm:ss DD/MM/YYYY"},
        {value: "HH:mm:ss MM/DD/YYYY"},
        {value: "ddd, DD MMM YYYY HH:mm:ss"},
        {value: "dddd, MMMM Do YYYY, h:mm:ss a"},
        {value: "lll"},
        {value: "llll"},
        {value: "LLL"},
        {value: "LLLL"},
    ]

    function persist(key: string, value: string | number | boolean | null | undefined) {
        if (value === undefined || value === null || value === "") {
            localStorage.removeItem(key)
        } else {
            localStorage.setItem(key, String(value))
        }
        const meta = SETTING_TOASTS[key as keyof typeof SETTING_TOASTS]
        notifySaved(meta?.[0], meta?.[1])
    }

    function notifySaved(labelKey?: string, descriptionKey?: string, bodyOverride?: string) {
        const title = labelKey
            ? t("settings.updated", {name: t(labelKey)})
            : t("saved")
        const body = bodyOverride ?? (descriptionKey ? t(descriptionKey) : t("settings.label"))
        toast.success(body, title)
    }

    function clearNamespaceFilters() {
        Object.keys(sessionStorage)
            .filter((key) => key.includes("_restore_url"))
            .forEach((key) => {
                const value = sessionStorage.getItem(key)
                if (!value) return

                const filters = JSON.parse(value)
                const updated = Object.fromEntries(
                    Object.entries(filters).filter(([k]) => k !== "namespace" && !k.startsWith("filters[namespace]")),
                )

                if (Object.keys(updated).length) {
                    sessionStorage.setItem(key, JSON.stringify(updated))
                } else {
                    sessionStorage.removeItem(key)
                }
            })
    }

    function onNamespace(value: string | string[] | undefined) {
        const namespace = (Array.isArray(value) ? value[0] : value) ?? ""
        const previous = localStorage.getItem(storageKeys.DEFAULT_NAMESPACE) || ""
        settings.defaultNamespace = namespace
        persist(storageKeys.DEFAULT_NAMESPACE, namespace)

        if (previous !== namespace) {
            clearNamespaceFilters()
        }
    }

    function onLogLevel(value: string) {
        settings.defaultLogLevel = value
        persist(storageKeys.DEFAULT_LOG_LEVEL, value)
    }

    function onLogDisplay(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.logDisplay = value
        persist(storageKeys.LOG_DISPLAY, value)
    }

    function onEditorType(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.editorType = value
        persist(storageKeys.EDITOR_VIEW_TYPE, value)
    }

    function onTopologyOrientation(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.topologyOrientation = value
        persist(storageKeys.DEFAULT_TOPOLOGY_ORIENTATION, value)
    }

    function onTaskEditDefaultMode(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.taskEditDefaultMode = value
        persist(storageKeys.TASK_EDIT_DEFAULT_MODE, value)
    }

    function onExecuteFlowBehaviour(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.executeFlowBehaviour = value
        persist(storageKeys.EXECUTE_FLOW_BEHAVIOUR, value)
    }

    function onExecuteDefaultTab(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.executeDefaultTab = value
        persist(storageKeys.EXECUTION_DEFAULT_TAB, value)
    }

    function onFlowDefaultTab(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.flowDefaultTab = value
        persist(storageKeys.FLOW_DEFAULT_TAB, value)
    }

    function onTriggersDefaultTab(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.triggersDefaultTab = value
        persist(storageKeys.TRIGGERS_DEFAULT_TAB, value)
    }

    function onFlowTemplate(value?: string) {
        const template = value ?? settings.flowTemplate
        if (template === (localStorage.getItem(storageKeys.FLOW_TEMPLATE) ?? "")) {
            return
        }

        settings.flowTemplate = template
        const validation = validateFlowTemplate(template)
        flowTemplateError.value = validation.errorCode ? validation : undefined
        persist(storageKeys.FLOW_TEMPLATE, template)
    }

    function onFlowTemplateReset() {
        settings.flowTemplate = ""
        flowTemplateError.value = undefined
        persist(storageKeys.FLOW_TEMPLATE, "")
    }

    function onAutoRefreshInterval(value: number | undefined) {
        if (value === undefined) {
            return
        }
        settings.autoRefreshInterval = value
        persist(storageKeys.AUTO_REFRESH_INTERVAL, value)
    }

    function onTheme(value: string) {
        settings.theme = value as SelectedTheme
        Utils.switchTheme(miscStore, value as SelectedTheme)
        const mode = themeOptions.value.find((option) => option.value === value)?.label ?? value
        notifySaved(`${THEME}.fields.color_mode`, undefined, t(`${THEME}.confirmations.color_mode`, {mode}))
    }

    function onAppFontSize(value: AppFontSizeMode | undefined) {
        if (value === undefined) {
            return
        }
        settings.appFontSize = value
        appFontSizeMode.value = value
        applyFontScale(value)
        const meta = SETTING_TOASTS[APP_FONT_SIZE_KEY]
        notifySaved(meta?.[0], meta?.[1])
    }

    function onLogsFontSize(value: number | undefined) {
        if (value === undefined) {
            return
        }
        logsFontSizeOverride.value = value
        persist(storageKeys.LOGS_FONT_SIZE, value)
    }

    function onFontFamily(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.editorFontFamily = value
        persist(storageKeys.EDITOR_FONT_FAMILY, value)
    }

    function onEditorDarkTheme(value: string | undefined) {
        editorDarkTheme.value = value && value !== MATCH_APP_THEME ? value : null
        const meta = SETTING_TOASTS[storageKeys.EDITOR_DARK_THEME]
        notifySaved(meta?.[0], meta?.[1])
    }

    function onEditorLightTheme(value: string | undefined) {
        editorLightTheme.value = value && value !== MATCH_APP_THEME ? value : null
        const meta = SETTING_TOASTS[storageKeys.EDITOR_LIGHT_THEME]
        notifySaved(meta?.[0], meta?.[1])
    }

    function onFontSize(value: number | undefined) {
        if (value === undefined) {
            return
        }
        editorFontSizeOverride.value = value
        persist(storageKeys.EDITOR_FONT_SIZE, value)
    }

    function onAutofold(value: boolean | string | number) {
        settings.autofoldTextEditor = Boolean(value)
        persist(storageKeys.AUTOFOLD_TEXT_EDITOR, settings.autofoldTextEditor)
    }

    function onHover(value: boolean | string | number) {
        settings.hoverTextEditor = Boolean(value)
        persist(storageKeys.HOVER_TEXT_EDITOR, settings.hoverTextEditor)
    }

    function onPebbleHover(value: boolean | string | number) {
        settings.pebbleHover = Boolean(value)
        persist(storageKeys.PEBBLE_HOVER, settings.pebbleHover)
    }

    function onEditorPlayground(value: boolean | string | number) {
        settings.editorPlayground = Boolean(value)
        persist(storageKeys.EDITOR_PLAYGROUND, settings.editorPlayground)
    }

    function onEditorOpenDocsTab(value: boolean | string | number) {
        settings.editorOpenDocsTab = Boolean(value)
        persist(storageKeys.EDITOR_OPEN_DOCS_TAB, settings.editorOpenDocsTab)
    }

    function onEnvName() {
        layoutStore.setEnvName(settings.envName)
        notifySaved(`${THEME}.fields.environment_name`)
    }

    function onEnvColor(value: string | null) {
        settings.envColor = value ?? undefined
        layoutStore.setEnvColor(settings.envColor)
        notifySaved(`${THEME}.fields.environment_color`)
    }

    function onLang(value: string | undefined) {
        if (value === undefined) {
            return
        }
        const previous = settings.lang
        settings.lang = value
        persist(storageKeys.LANG, value)

        if (value !== previous) {
            document.location.assign(document.location.href)
        }
    }

    function onTimezone(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.timezone = value
        persist(storageKeys.TIMEZONE_STORAGE_KEY, value)
    }

    function onDateFormat(value: string | undefined) {
        if (value === undefined) {
            return
        }
        settings.dateFormat = value
        persist(storageKeys.DATE_FORMAT_STORAGE_KEY, value)
    }

    onMounted(() => {
        const validation = validateFlowTemplate(settings.flowTemplate)
        flowTemplateError.value = validation.errorCode ? validation : undefined
    })

    watch(() => miscStore.theme, () => {
        settings.theme = Utils.getSelectedTheme()
    }, {immediate: true})
</script>

<style scoped>
.flow-template {
    display: flex;
    flex-direction: column;
    gap: var(--ks-spacing-2);
    width: 100%;
}

.flow-template-editor {
    min-height: 12rem;
    border: var(--ks-border-width-thin) solid var(--ks-border-default);
    border-radius: var(--ks-radius-base);
    overflow: hidden;
}

.flow-template-footer {
    display: flex;
    align-items: flex-start;
    gap: var(--ks-spacing-2);
}

.flow-template-error {
    margin: 0;
}

.flow-template-error-detail {
    display: block;
    font-family: var(--ks-font-family-mono, monospace);
    font-size: var(--ks-font-size-sm);
    word-break: break-word;
}

.flow-template-reset {
    margin-left: auto;
}

.shortcut-key {
    display: inline-block;
    padding: 0.1em 0.4em;
    border: 1px solid var(--ks-border-default);
    border-radius: 3px;
    background: var(--ks-bg-surface);
    color: var(--ks-text-primary);
    font-family: inherit;
    font-size: var(--ks-font-size-xs);
    line-height: 1.4;
}
</style>
