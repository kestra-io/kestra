<template>
    <template v-if="initialInputs">
        <div v-if="isWizard && current?.kind === 'form' && (current.displayName || current.description)" class="wizard-step-header">
            <h5 v-if="current.displayName" class="wizard-step-title">
                {{ current.displayName }}
                <KsTooltip v-if="stepDescriptionAsTooltip" placement="right" enterable>
                    <template #content>
                        <KsMarkdown class="description-tooltip" :content="current.description!" />
                    </template>
                    <KsButton data-test="inputs-form-description" :icon="InformationIcon" :aria-label="$t('description')" link />
                </KsTooltip>
            </h5>
            <KsMarkdown v-if="current.description && !stepDescriptionAsTooltip" :content="current.description" class="text-description" />
        </div>

        <template v-for="input in visibleInputs" :key="input.id">
            <template v-for="section in sectionStarts.get(input.id)" :key="section.kind">
                <KsDivider v-if="section.kind === 'plain' || !(section.displayName || section.description)" data-test="inputs-section-end" />
                <div v-else class="wizard-step-header" data-test="inputs-section">
                    <h5 v-if="section.displayName" class="wizard-step-title">
                        {{ section.displayName }}
                        <KsTooltip v-if="section.description && section.descriptionDisplayMode === 'TOOLTIP'" placement="right" enterable>
                            <template #content>
                                <KsMarkdown class="description-tooltip" :content="section.description" />
                            </template>
                            <KsButton :icon="InformationIcon" :aria-label="$t('description')" link />
                        </KsTooltip>
                    </h5>
                    <KsMarkdown v-if="section.description && !(section.displayName && section.descriptionDisplayMode === 'TOOLTIP')" :content="section.description" class="text-description" />
                </div>
            </template>
            <KsFormItem v-if="isLocked(input)" :class="{centered}" :error="inputError(input.id)" :inlineMessage="true" data-testid="locked-input">
                <template #label>
                    <KsMarkdown :content="inputLabel(input)" class="md-label" />
                </template>
                <KsMarkdown v-if="input.description" class="text-description" :content="input.description" />
                <KsInput
                    :data-testid="`input-form-${input.id}`"
                    :modelValue="lockedValue(input)"
                    disabled
                />
            </KsFormItem>
            <KsFormItem
                data-test="inputs-form-no-file-choosen-field"
                v-else
                class="input-form-item"
                :ref="(el) => setFormItem(input.id, el)"
                :required="input.required !== false"
                :rules="requiredRules(input)"
                :prop="input.id.includes('.') ? [input.id] : input.id"
                :error="customInputs[input.id] ? undefined : inputError(input.id)"
                :inlineMessage="true"
                :class="{centered}"
            >
                <template #label>
                    <span
                        data-test="inputs-form-label"
                        :data-value="input.id"
                        class="input-label-row"
                        :draggable="references ? 'true' : undefined"
                        @dragstart="references && onInputDragStart($event, input.id)"
                    >
                        <KsMarkdown :content="inputLabel(input)" class="md-label" />
                        <KsButton
                            v-if="references"
                            data-test="inputs-form-copy-input-ref"
                            :icon="ContentCopyIcon"
                            :tooltip="`${$t('copy_to_clipboard')}: ${inputRefExpression(input.id)}`"
                            tooltipPlacement="right"
                            link
                            @click.prevent="copyInputRef(input.id)"
                        />
                        <KsTooltip v-if="input.description && input.descriptionDisplayMode === 'TOOLTIP'" placement="right" enterable>
                            <template #content>
                                <KsMarkdown :data-testid="`input-description-${input.id}`" class="description-tooltip" :content="input.description" />
                            </template>
                            <KsButton
                                data-test="inputs-form-information-icon"
                                :icon="InformationIcon"
                                :aria-label="$t('description')"
                                link
                                @click.prevent
                            />
                        </KsTooltip>
                    </span>
                </template>
                <KsMarkdown v-if="input.description && input.descriptionDisplayMode !== 'TOOLTIP'" :data-testid="`input-description-${input.id}`" class="text-description" :content="input.description" />
                <KsEditor
                    v-bind="editorBindings"
                    class="editor"
                    :options="{fullHeight: false}"
                    :inline="true"
                    :navbar="false"
                    v-if="input.type === 'STRING' || input.type === 'URI' || input.type === 'EMAIL'"
                    :data-testid="`input-form-${input.id}`"
                    :modelValue="inputsValues[input.id] as string | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                    @confirm="onSubmit"
                />
                <KsSelect
                    v-if="input.type === 'SELECT' && !input.isRadio"
                    :data-testid="`input-form-${input.id}`"
                    v-model="inputsValues[input.id]"
                    @update:model-value="onChange(input)"
                    :allowCreate="input.allowCustomValue"
                    :disabled="isComputingInput(input.id)"
                    :placeholder="isComputingInput(input.id) ? $t('loading') : undefined"
                    :loading="isLoadingInput(input.id)"
                    filterable
                    clearable
                >
                    <KsOption
                        v-for="item in (input.values ?? []).map(toOption)"
                        :key="item.value"
                        :label="item.label"
                        :value="item.value"
                    >
                        <KsMarkdown :content="item.label" />
                    </KsOption>
                </KsSelect>
                <KsRadioGroup
                    v-if="input.type === 'SELECT' && input.isRadio"
                    :data-testid="`input-form-${input.id}`"
                    :modelValue="inputsValues[input.id] as string | number | boolean | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                >
                    <KsRadio data-test="inputs-form-radio" v-for="item in (input.values ?? []).map(toOption)" :key="item.value" :label="item.label" :value="item.value" />
                    <KsInput
                        data-test="inputs-form-custom-value-input"
                        v-if="input.allowCustomValue"
                        :modelValue="inputsValues[input.id] as string | number | undefined"
                        @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                        :placeholder="$t('custom value')"
                    />
                </KsRadioGroup>
                <KsSelect
                    v-if="input.type === 'MULTISELECT'"
                    :data-testid="`input-form-${input.id}`"
                    v-model="multiSelectInputs[input.id]"
                    @update:model-value="onMultiSelectChange(input, $event ?? [])"
                    multiple
                    filterable
                    clearable
                    selectAll
                    :allowCreate="input.allowCustomValue"
                    :disabled="isComputingInput(input.id)"
                    :placeholder="isComputingInput(input.id) ? $t('loading') : undefined"
                    :loading="isLoadingInput(input.id)"
                >
                    <KsOption
                        v-for="item in ((input.values ?? input.options) ?? []).map(toOption)"
                        :key="item.value"
                        :label="item.label"
                        :value="item.value"
                    >
                        <KsMarkdown :content="item.label" />
                    </KsOption>
                </KsSelect>
                <KsInput
                    type="password"
                    v-if="input.type === 'SECRET'"
                    :data-testid="`input-form-${input.id}`"
                    :modelValue="inputsValues[input.id] as string | number | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                    showPassword
                />
                <span v-if="input.type === 'INT'">
                    <KsInputNumber
                        :data-testid="`input-form-${input.id}`"
                        :modelValue="inputsValues[input.id] as number | undefined"
                        @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                        :min="numberMin(input)"
                        :max="numberMax(input)"
                        :step="1"
                    />
                    <div v-if="hasLimit(input.min) || hasLimit(input.max)" class="hint">{{ numberHint(input) }}</div>
                </span>
                <span v-if="input.type === 'FLOAT'">
                    <KsInputNumber
                        :data-testid="`input-form-${input.id}`"
                        :modelValue="inputsValues[input.id] as number | undefined"
                        @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                        :min="numberMin(input)"
                        :max="numberMax(input)"
                        :step="0.001"
                    />
                    <div v-if="hasLimit(input.min) || hasLimit(input.max)" class="hint">{{ numberHint(input) }}</div>
                </span>
                <KsSwitch
                    :data-testid="`input-form-${input.id}`"
                    v-if="input.type === 'BOOL'"
                    :modelValue="inputsValues[input.id] as boolean | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChangeBool(input); }"
                    class="boolean-inputs"
                />
                <KsDatePicker
                    :data-testid="`input-form-${input.id}`"
                    v-if="input.type === 'DATETIME'"
                    v-model="inputsValues[input.id]"
                    @update:model-value="onChange(input)"
                    type="datetime"
                    :timezone="dateUtils.currentTimezone()"
                    :disabledDate="(date: Date) => isOutsideDateRange(input, date)"
                />
                <div v-if="input.type === 'DATETIME' && dateHint(input)" class="hint">{{ dateHint(input) }}</div>
                <KsDatePicker
                    :data-testid="`input-form-${input.id}`"
                    v-if="input.type === 'DATE'"
                    v-model="inputsValues[input.id]"
                    @update:model-value="onChange(input)"
                    type="date"
                    :disabledDate="(date: Date) => isOutsideDateRange(input, date)"
                />
                <div v-if="input.type === 'DATE' && dateHint(input)" class="hint">{{ dateHint(input) }}</div>
                <KsTimePicker
                    :data-testid="`input-form-${input.id}`"
                    v-if="input.type === 'TIME'"
                    :modelValue="inputsValues[input.id] as string | Date | null | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                    type="time"
                />
                <div class="kel-input kel-input-file" v-if="input.type === 'FILE'">
                    <div class="kel-input__wrapper">
                        <input
                            :data-testid="`input-form-${input.id}`"
                            :id="input.id+'-file'"
                            class="kel-input__inner custom-file-input"
                            type="file"
                            :accept="getAcceptedFileTypes(input)"
                            @change="onFileChange(input, $event)"
                            autocomplete="off"
                        >
                        <span class="file-placeholder">
                            <i18n-t v-if="namespaceFileName(inputsValues[input.id])" keypath="defaultsToNamespaceFile" tag="span" scope="global">
                                <template #name><code>{{ namespaceFileName(inputsValues[input.id]) }}</code></template>
                            </i18n-t>
                            <template v-else>{{ chosenFileName(inputsValues[input.id]) ?? $t("no_file_choosen") }}</template>
                        </span>
                    </div>
                </div>
                <div
                    v-if="input.type === 'ARRAY'"
                    :data-testid="`input-form-${input.id}`"
                    class="array-input"
                >
                    <div v-if="editingArrayId !== input.id" class="preview">
                        <div class="tags">
                            <KsTag
                                v-for="(item, index) in parseArrayValue(input.id)"
                                :key="index"
                                class="tag"
                            >
                                {{ item }}
                            </KsTag>
                        </div>
                        <KsButton
                            data-test="inputs-form-toggle-array-edit"
                            class="array-edit-button"
                            @click="toggleArrayEdit(input.id)"
                            :icon="Pencil"
                        >
                            {{ $t('edit') }}
                        </KsButton>
                    </div>

                    <div v-else class="edit_input">
                        <div>
                            <div
                                v-for="(_item, index) in editableItems[input.id]"
                                :key="index"
                                :data-testid="`array-item-${input.id}-${index}`"
                                class="list-row"
                            >
                                <div
                                    :data-testid="`array-item-field-${input.id}-${index}`"
                                    class="array-cell-wrapper"
                                >
                                    <KsInput
                                        data-test="inputs-form-array-cell-input"
                                        v-model="editableItems[input.id][index]"
                                        class="array-cell"
                                    />
                                    <div class="controls-input">
                                        <ChevronUp data-test="inputs-form-move-array-item-up" @click="moveArrayItem(input, 'up', index)" />
                                        <ChevronDown data-test="inputs-form-move-array-item-down" @click="moveArrayItem(input, 'down', index)" />
                                    </div>
                                </div>
                                <KsIconButton
                                    :tooltip="$t('remove this item')"
                                    :data-testid="`array-item-remove-${input.id}-${index}`"
                                    @click="removeArrayItem(input, index)"
                                >
                                    <Delete />
                                </KsIconButton>
                            </div>
                        </div>
                        <KsButton
                            data-test="inputs-form-add-new-array-item"
                            class="add-new"
                            @click="addNewArrayItem(input)"
                            :icon="Plus"
                        >
                            {{ $t('add_new_item') }}
                        </KsButton>
                        <div class="array-edit-actions">
                            <KsButton
                                data-test="inputs-form-save"
                                @click="toggleArrayEdit(input.id)"
                                type="primary"
                                :icon="ContentSave"
                            >
                                {{ $t('save') }}
                            </KsButton>
                        </div>
                    </div>
                </div>
                <component
                    :is="customInputs[input.id]"
                    v-if="customInputs[input.id]"
                    :input="input"
                    :errors="valueErrors(input.id)"
                    :submitAttempted="submitAttempted"
                    :data-testid="`input-form-${input.id}`"
                    v-model="inputsValues[input.id]"
                    @update:model-value="onChange(input)"
                />
                <KsEditor
                    v-bind="editorBindings"
                    class="editor"
                    :options="{fullHeight: false, showScroll: ((inputsValues[input.id] as string)?.length ?? 0) > 530}"
                    :inline="true"
                    :navbar="false"
                    v-if="(input.type === 'JSON' || input.type === 'ION') && !customInputs[input.id]"
                    :data-testid="`input-form-${input.id}`"
                    lang="json"
                    :modelValue="inputsValues[input.id] as string | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                />
                <KsEditor
                    v-bind="editorBindings"
                    class="editor"
                    :options="{fullHeight: false}"
                    :inline="true"
                    :navbar="false"
                    v-if="input.type === 'YAML'"
                    :data-testid="`input-form-${input.id}`"
                    lang="yaml"
                    :modelValue="inputsValues[input.id] as string | undefined"
                    @update:modelValue="(value) => { inputsValues[input.id] = value; onChange(input); }"
                />
                <KsDurationPicker
                    data-test="inputs-form-duration-picker"
                    v-if="input.type === 'DURATION'"
                    :modelValue="inputsValues[input.id] as string | null | undefined"
                    @update:model-value="(val) => { inputsValues[input.id] = val; onChange(input); }"
                />
            </KsFormItem>
        </template>

        <div v-if="isOnRecap" class="wizard-recap" data-testid="inputs-wizard-recap">
            <h5 class="wizard-step-title">{{ $t('review your inputs') }}</h5>
            <div v-for="section in recapSections" :key="section.index" class="wizard-recap-section">
                <div class="wizard-recap-section-header">
                    <span class="wizard-recap-section-title">{{ section.title }}</span>
                    <KsButton :icon="Pencil" @click="editStep(section.index)" :data-testid="`recap-edit-${section.index}`">
                        {{ $t('edit') }}
                    </KsButton>
                </div>
                <div v-for="field in section.fields" :key="field.id" class="wizard-recap-field">
                    <span class="wizard-recap-field-label">{{ inputLabel(field) }}</span>
                    <span class="wizard-recap-field-value">{{ recapDisplayValue(field) }}</span>
                </div>
            </div>
        </div>

        <div class="input-errors">
            <ValidationError v-if="inputErrors" :errors="inputErrors" />
        </div>

        <div v-if="isWizard && !(isOnRecap && hideRecapNavigation)" class="wizard-nav">
            <KsButton v-if="currentStep > 0" :icon="ChevronLeft" @click="goBack" data-testid="wizard-back">
                {{ $t('back') }}
            </KsButton>
            <span class="wizard-nav-spacer" />
            <KsButton
                v-if="current?.kind !== 'recap'"
                type="primary"
                :icon="returnToRecap ? Check : ChevronRight"
                :loading="navLoading"
                @click="goNext"
                data-testid="wizard-next"
            >
                {{ showComputingLabel ? $t('loading') : $t(returnToRecap ? 'done' : 'next') }}
            </KsButton>
        </div>

        <div class="inputs-form-footer">
            <slot name="footer" />
            <div v-if="isWizard && !isOnRecap" class="wizard-progress">
                <KsSteps variant="bar" :active="currentStep" data-testid="wizard-progress">
                    <KsStep
                        v-for="section in recapSections"
                        :key="section.index"
                        :title="section.title"
                        :status="stepStatus(section.index)"
                    />
                </KsSteps>
            </div>
        </div>
    </template>

    <KsAlert data-test="inputs-form-no-inputs-alert" type="info" :closable="false" class="no-inputs-alert" v-else>
        {{ $t("no inputs") }}
    </KsAlert>
</template>

<script setup lang="ts">
    import {KsMessage, KsEditor, State, debounce, dateUtils, dayjs} from "@kestra-io/design-system"
    import type {FormItemRule} from "@kestra-io/design-system"
    import ValidationError from "../flows/ValidationError.vue"
    import {ref, reactive, computed, watch, onMounted, onBeforeUnmount, toRaw, markRaw, type Component, type Ref, getCurrentInstance, nextTick} from "vue"
    import {type Check, Execution, useExecutionsStore, ValidationEventPayload, ValidationResponse, ValueOptionLike} from "../../stores/executions"
    import {useI18n} from "vue-i18n"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {useInputsWizard} from "../../composables/useInputsWizard"
    import {normalize, flattenInputs, type InputType} from "../../utils/inputs"
    import {inputsToFormData} from "../../utils/submitTask"
    import * as Utils from "../../utils/utils"
    import DeleteIcon from "vue-material-design-icons/Delete.vue"
    import PencilIcon from "vue-material-design-icons/Pencil.vue"
    import PlusIcon from "vue-material-design-icons/Plus.vue"
    import ContentSaveIcon from "vue-material-design-icons/ContentSave.vue"
    import ContentCopyIcon from "vue-material-design-icons/ContentCopy.vue"
    import InformationIcon from "vue-material-design-icons/Information.vue"
    import ChevronUp from "vue-material-design-icons/ChevronUp.vue"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import ChevronLeftIcon from "vue-material-design-icons/ChevronLeft.vue"
    import ChevronRightIcon from "vue-material-design-icons/ChevronRight.vue"
    import CheckIcon from "vue-material-design-icons/Check.vue"
    import {Flow} from "../../stores/flow"
    import {InputError, InputMetaData} from "../../stores/executions"
    import {useInputRendererExtension} from "override/components/inputs/inputRendererExtension"

    function toOption(item: ValueOptionLike): {label: string; value: string} {
        return typeof item === "string" ? {label: item, value: item} : item
    }

    interface SelectedTrigger {
        inputs?: Record<string, unknown>;
    }

    type PrefillInput = Pick<InputMetaData, "id"> & {type?: InputType | string}
    type FormItemHandle = {validate: (trigger: string) => Promise<unknown> | undefined; $el?: HTMLElement}

    const modelValue = defineModel<Record<string, unknown>>({default: () => ({})})

    const props = withDefaults(defineProps<{
        submitAttempted?: boolean;
        initialInputs?: InputMetaData[];
        flow?: Flow;
        execution?: Execution;
        selectedTrigger?: SelectedTrigger;
        /** "wizard" gives each FORM its own step and ends on a recap; "sections" keeps them on one page, each under its title. */
        mode?: "flat" | "wizard" | "sections";
        hideRecapNavigation?: boolean;
        formGroups?: Record<string, {displayName?: string; description?: string; descriptionDisplayMode?: "TEXT" | "TOOLTIP"}>;
        // Labels the execution will be created with, as `key:value`. Inputs are rendered against them,
        // so an expression or a default can read a label the caller already knows.
        renderLabels?: string[];
        /** Centres each label vertically against its input, for inputs taller than one line. */
        centered?: boolean;
        /** Lets each label hand out its input's expression, by a copy button and by dragging it: for someone writing a flow, not for someone filling a form. */
        references?: boolean;
        /** Validates against the caller's endpoint instead of the flow's, for a flow the caller runs through its own (a case action). */
        validate?: (formData?: FormData) => Promise<ValidationResponse>;
        /** Ids of the inputs a caller fixed: shown read-only, and never required of the user. */
        lockedInputs?: string[];
    }>(), {
        submitAttempted: false,
        initialInputs: () => [],
        flow: undefined,
        execution: undefined,
        selectedTrigger: undefined,
        mode: "flat",
        hideRecapNavigation: false,
        formGroups: undefined,
        renderLabels: undefined,
        centered: false,
        references: true,
        validate: undefined,
        lockedInputs: undefined,
    })

    const emit = defineEmits<{
        "update:modelValueNoDefault": [value: Record<string, unknown>];
        "update:checks": [checks: Check[]];
        "confirm": [];
        "validation": [payload: ValidationEventPayload];
        "update:onRecap": [value: boolean];
        "ready": [];
    }>()

    const executionsStore = useExecutionsStore()
    const {t} = useI18n()
    const instance = getCurrentInstance()
    const editorBindings = useEditorBindings()

    const inputsValues = reactive<Record<string, unknown>>({...modelValue.value})
    const previousInputsValues = ref<Record<string, unknown>>({})
    const inputsMetaData: Ref<InputMetaData[]> = ref([])
    const multiSelectInputs = reactive<Record<string, unknown[]>>({})
    const inputsValidated = ref<Set<string>>(new Set())
    // Blanking an edited input's error until the server answers lets KsFormItem show it again even when the message is unchanged.
    const revalidatingInputs = ref<Set<string>>(new Set())
    const formItems = new Map<string, FormItemHandle>()

    function setFormItem(id: string, el: unknown): void {
        if (typeof (el as Partial<FormItemHandle> | null)?.validate === "function") {
            formItems.set(id, el as FormItemHandle)
        } else {
            formItems.delete(id)
        }
    }

    /** Moves the keyboard focus to an input's control, for a caller that has just refused the form because of it. */
    function focusInput(id: string): void {
        formItems.get(id)?.$el?.querySelector<HTMLElement>("input, textarea, [tabindex]:not([tabindex='-1'])")?.focus()
    }

    const editingArrayId = ref<string | null>(null)
    const editableItems = reactive<Record<string, string[]>>({})
    const isComputingValues = ref(false)
    let inputGeneration = 0
    // Clearing a field submits nothing, so the validate round-trip legitimately answers
    // `isDefault: true` for it — the default must not be written back over an input the user edited.
    const userEditedInputs = new Set<string>()

    const Delete = markRaw(DeleteIcon) as Component
    const Pencil = markRaw(PencilIcon) as Component
    const Plus = markRaw(PlusIcon) as Component
    const ContentSave = markRaw(ContentSaveIcon) as Component
    const ChevronLeft = markRaw(ChevronLeftIcon) as Component
    const ChevronRight = markRaw(ChevronRightIcon) as Component
    const Check = markRaw(CheckIcon) as Component

    const inputErrors = computed<string[] | null>(() => {
        const keepErrors = inputsMetaData.value.filter(it => it.id === undefined)
        const errorsExist = keepErrors.filter(it => it.errors && it.errors.length > 0).length > 0

        return errorsExist
            ? keepErrors
                .filter(it => it.errors && it.errors.length > 0)
                .flatMap(it => it.errors?.flatMap(err => err.message) ?? [])
            : null
    })

    const {
        isWizard,
        current,
        currentStep,
        returnToRecap,
        navLoading,
        showComputingLabel,
        isOnRecap,
        stepStatus,
        visibleInputs,
        sectionStarts,
        inputLabel,
        recapSections,
        recapDisplayValue,
        goNext,
        goBack,
        editStep,
        restorePersistedValues,
        persistValues,
    } = useInputsWizard({
        props,
        inputsMetaData,
        inputsValues,
        multiSelectInputs,
        inputsValidated,
        validateInputs,
        onRecapChange: (val) => emit("update:onRecap", val),
    })

    const stepDescriptionAsTooltip = computed(() =>
        current.value?.descriptionDisplayMode === "TOOLTIP" && !!current.value.description && !!current.value.displayName,
    )

    const inputRendererExtension = useInputRendererExtension()

    const customInputs = computed<Record<string, Component>>(() =>
        Object.fromEntries(
            visibleInputs.value
                .map(input => [input.id, inputRendererExtension(input)])
                .filter(([, renderer]) => renderer),
        ),
    )

    const dynamicInputIds = computed(() =>
        new Set(flattenInputs(props.initialInputs ?? []).filter(it => it.expression || it.dependsOn).map(it => it.id)),
    )

    const computedDefaultIds = computed(() =>
        new Set(flattenInputs(props.initialInputs ?? [])
            .filter(it => it.dependsOn && typeof it.defaults === "string" && /\{\{|\{%/.test(it.defaults))
            .map(it => it.id)),
    )

    function isLoadingInput(id: string): boolean {
        return isComputingValues.value && dynamicInputIds.value.has(id)
    }

    function isComputingInput(id: string): boolean {
        if (!isLoadingInput(id)) {
            return false
        }
        const value = inputsValues[id] ?? multiSelectInputs[id]
        return value === undefined || value === null || value === ""
            || (Array.isArray(value) && value.length === 0)
    }

    function normalizeJSON(value: string): unknown {
        try {
            let cleaned = value.replace(/,\s*([}\]])/g, "$1")

            cleaned = cleaned.replace(/([{,]\s*)([a-zA-Z0-9_]+)\s*:/g, "$1\"$2\":")

            return JSON.parse(cleaned)
        } catch (e) {
            console.error("Failed to normalize JSON:", (e as Error).message)
            return null
        }
    }

    function inputError(id: string): string | undefined {
        if (isLoadingInput(id) || revalidatingInputs.value.has(id)) {
            return undefined
        }
        const meta = inputsMetaData.value.find((it) => it.id === id && it.errors && it.errors.length > 0)
        if (!meta) {
            return undefined
        }
        const message = meta.errors!.map(err => err.message).join("\n")

        const isRenderError = meta.errors!.some(err => err.renderError)

        if (!isRenderError && !inputsValidated.value.has(id)) {
            return undefined
        }

        return message
    }

    /** The errors `inputError` joins into one message, for a control that anchors each of them itself. */
    function valueErrors(id: string): InputError[] {
        if (!inputError(id)) {
            return []
        }
        return inputsMetaData.value.find((it) => it.id === id)?.errors ?? []
    }

    function updateDefaults(): void {
        for (const input of inputsMetaData.value) {
            const {type, id, value, defaults} = input
            // A dynamic input is still the server's to recompute, so only a static one is protected.
            if (userEditedInputs.has(id) && !dynamicInputIds.value.has(id)) {
                continue
            }
            if (value == null && typeof defaults === "string" && defaults.includes("{{")) {
                continue
            }
            const valueOrDefault = value ?? defaults
            if (inputsValues[id] === undefined || inputsValues[id] === null || input.isDefault) {
                if (type === "MULTISELECT") {
                    // Materialise a value only once there is one: writing "[]" for an untouched input
                    // would make the guard above skip the real value when the validate response lands.
                    if (valueOrDefault == null) {
                        continue
                    }
                    // `defaults` crosses the wire as a JSON string (Property serialises as one), while
                    // a rendered `value` arrives as an array; the select needs an array either way.
                    const values = multiSelectComponentValue(valueOrDefault)
                    multiSelectInputs[id] = values
                    inputsValues[id] = normalize(type as InputType, values)
                } else if (type === "JSON" && value == undefined && input.isDefault && typeof defaults === "string") {
                    inputsValues[id] = normalize(type as InputType, normalizeJSON(defaults))
                } else {
                    inputsValues[id] = normalize(type as InputType, valueOrDefault)
                }
            }
        }
    }

    function onChangeBool(input: InputMetaData): void {
        onChange(input)
    }

    function onChange(input: InputMetaData): void {
        inputGeneration++
        userEditedInputs.add(input.id)
        setTimeout(() => {
            inputsValidated.value.add(input.id)
        }, 2000)
        input.isDefault = false
        modelValue.value = {...inputsValues}
        emit("update:modelValueNoDefault", {...inputsValuesWithNoDefault.value})
        revalidatingInputs.value.add(input.id)
        // KsForm reads the value from the parent's model, which v-model only updates on the next tick.
        nextTick(() => formItems.get(input.id)?.validate("change")?.catch(() => {}))
    }

    function onSubmit(): void {
        if (isWizard.value && current.value && current.value.kind !== "recap") {
            goNext()
            return
        }
        emit("confirm")
    }

    function onMultiSelectChange(input: InputMetaData, e: unknown[]): void {
        inputsValues[input.id] = JSON.stringify(e)
        onChange(input)
    }

    function multiSelectComponentValue(value: unknown): unknown[] {
        if (Array.isArray(value)) {
            return value
        }
        if (typeof value === "string") {
            try {
                const parsed = JSON.parse(value)
                return Array.isArray(parsed) ? parsed : []
            } catch {
                return []
            }
        }
        return []
    }

    function setPrefilledValue(input: PrefillInput, value: unknown): void {
        // A replayed SECRET arrives as the serialised EncryptedString ({value, type}), never plaintext.
        // There is nothing safe to prefill: submitting it would re-encrypt "[object Object]" as the
        // new secret. Leave the field empty so the user re-enters it.
        if (input.type === "SECRET") {
            return
        }

        if (input.type === "MULTISELECT") {
            const values = multiSelectComponentValue(value)
            multiSelectInputs[input.id] = values
            inputsValues[input.id] = normalize(input.type as InputType, values)
        } else {
            inputsValues[input.id] = normalize(input.type as InputType, value)
        }

        const meta = inputsMetaData.value.find(m => m.id === input.id)
        if (meta) {
            meta.isDefault = false
        }
    }

    function prefillInputValue(input: PrefillInput, value: unknown): void {
        // Sent back as a value, it would be kept instead of computed again from the prefilled inputs.
        if (computedDefaultIds.value.has(input.id)) {
            return
        }
        setPrefilledValue(input, value)
        emit("update:modelValueNoDefault", inputsValuesWithNoDefault.value)
    }

    function onFileChange(input: InputMetaData, e: Event): void {
        const target = e.target as HTMLInputElement | null
        if (!target) {
            return
        }

        const files = target.files

        if (!files?.length) {
            return
        }

        const file = files[0]

        const sanitizedName = file.name
            .replace(/[^a-zA-Z0-9.-]/g, "_") // Replace special chars with underscore
            .replace(/\s+/g, "_")           // Replace spaces with underscore

        const sanitizedFile = new File([file], sanitizedName, {
            type: file.type,
            lastModified: file.lastModified,
        })

        const acceptedTypes = getAcceptedFileTypes(input)
        if (acceptedTypes) {
            const allowedTypes = acceptedTypes.toLowerCase().split(",")
            const fileName = sanitizedName.toLowerCase()
            const fileType = file.type.toLowerCase()

            const isAllowed = allowedTypes.some(type => {
                type = type.trim()
                if (type.startsWith(".")) {
                    return fileName.endsWith(type)
                } else {
                    return fileType === type
                }
            })

            if (!isAllowed) {
                KsMessage.error(t("fileTypeNotAllowed", {types: acceptedTypes}))
                target.value = ""
                return
            }
        }

        inputsValues[input.id] = sanitizedFile
        setTimeout(() => onChange(input), 300)
    }


    const inputsValuesWithNoDefault = computed<Record<string, unknown>>(() => {
        return inputsMetaData.value.reduce((acc: Record<string, unknown>, input) => {
            acc[input.id] = input.isDefault ? undefined : inputsValues[input.id]
            return acc
        }, {})
    })

    function hasLimit(value: unknown): value is number {
        return typeof value === "number"
    }

    function numberMin(input: InputMetaData): number {
        return hasLimit(input.min) ? input.min : -Infinity
    }

    function numberMax(input: InputMetaData): number {
        if (!hasLimit(input.max)) return Infinity
        return hasLimit(input.min) && input.min > input.max ? Infinity : input.max
    }

    function dateLimit(value: unknown) {
        const limit = dateUtils.parseIso(value)
        return limit.isValid() ? limit : undefined
    }

    // A DATETIME picker works on the wall clock of the Time Zone preference, so its limits must be read there too.
    function dateLimitForPicker(input: InputMetaData, value: unknown) {
        const limit = dateLimit(value)
        const shifted = limit !== undefined && input.type === "DATETIME" ? dateUtils.instantToPickerDate(limit.toDate()) : undefined
        return shifted ? dayjs(shifted) : limit
    }

    function isOutsideDateRange(input: InputMetaData, date: Date): boolean {
        const day = dayjs(date)
        const after = dateLimitForPicker(input, input.after)
        const before = dateLimitForPicker(input, input.before)
        return (after !== undefined && day.endOf("day").isBefore(after))
            || (before !== undefined && day.startOf("day").isAfter(before))
    }

    function dateLimitLabel(input: InputMetaData, value?: string): string | undefined {
        return input.type === "DATETIME" && value ? dateUtils.dateFilter(value) : value
    }

    function dateHint(input: InputMetaData): string | undefined {
        const after = dateLimitLabel(input, input.after)
        const before = dateLimitLabel(input, input.before)
        const hasAfter = dateLimit(input.after) !== undefined
        const hasBefore = dateLimit(input.before) !== undefined
        if (hasAfter && hasBefore) return t("inputs_date_range.between", {after, before})
        if (hasAfter) return t("inputs_date_range.after", {after})
        if (hasBefore) return t("inputs_date_range.before", {before})
        return undefined
    }

    function numberHint(input: InputMetaData): string | false {
        const {min, max} = input

        if (hasLimit(min) && hasLimit(max)) {
            if (min > max) return `Minimum value ${min} is larger than maximum value ${max}, so we've removed the upper limit.`
            return `Minimum value is ${min}, maximum value is ${max}.`
        } else if (hasLimit(min)) {
            return `Minimum value is ${min}.`
        } else if (hasLimit(max)) {
            return `Maximum value is ${max}.`
        }
        return false
    }

    let lastValidatedSignature: string | undefined
    let pendingValidation: {signature: string, promise: Promise<void>} | undefined

    function formDataSignature(formData: FormData): string {
        const parts: string[] = []
        for (const [key, value] of formData.entries()) {
            parts.push(value instanceof File
                ? `${key}=file:${value.name}:${value.size}:${value.lastModified}`
                : `${key}=${value}`)
        }
        return parts.sort().join(" ")
    }

    async function validateInputs(): Promise<void> {
        if (inputsMetaData.value === undefined || inputsMetaData.value.length === 0) {
            return
        }

        const formData = inputsToFormData(inputsMetaData.value, inputsValuesWithNoDefault.value)

        const signature = formData ? formDataSignature(formData) : ""

        if (signature === lastValidatedSignature) {
            revalidatingInputs.value.clear()
            return
        }
        if (pendingValidation?.signature === signature) {
            return pendingValidation.promise
        }

        const requestGeneration = inputGeneration

        // An edit reverted to the values in flight joins this check, which then answers for the current values.
        const isCurrentRequest = () => requestGeneration === inputGeneration || currentSignature() === signature

        const metadataCallback = async (response: ValidationResponse): Promise<void> => {
            if (!isCurrentRequest()) {
                return
            }
            emit("update:checks", response.checks || [])
            inputsMetaData.value = response.inputs.reduce((acc: InputMetaData[], it) => {
                if (it.enabled) {
                    acc.push({
                        ...it.input,
                        errors: it.errors,
                        value: it.value === "" ? it.input.prefill : (it.value ?? it.input.prefill),
                        isDefault: it.isDefault,
                    })
                }
                return acc
            }, [])
            await nextTick() // wait for the DOM to update validations before updating defaults
            updateDefaults()
            // A default the server computed has to reach the form's model too, or its field fails "required" while showing a value.
            if (Object.keys(inputsValues).some(id => inputsValues[id] !== modelValue.value[id])) {
                modelValue.value = {...inputsValues}
            }
        }

        const run = async (): Promise<void> => {
            if (props.validate !== undefined) {
                metadataCallback(await props.validate(formData))
            } else if (props.flow !== undefined) {
                const options = {namespace: props.flow.namespace, id: props.flow.id}
                const data = await executionsStore.validateExecution({...options, formData, labels: props.renderLabels})

                metadataCallback(data)
            } else if (props.execution !== undefined) {
                if (!State.isPaused(props.execution.state.current)) {
                    return
                }
                const options = {id: props.execution.id}
                const data = await executionsStore.validateResume({...options, formData})

                metadataCallback(data)
            } else {
                await new Promise<void>((resolve) => {
                    emit("validation", {
                        formData: formData,
                        inputsMetaData: inputsMetaData.value,
                        callback: (response: ValidationResponse) => {
                            metadataCallback(response)
                            resolve()
                        },
                    })
                })
            }
        }

        isComputingValues.value = true

        const promise = run()
        pendingValidation = {signature, promise}
        let validated = false
        try {
            await promise
            lastValidatedSignature = signature
            validated = true
        } finally {
            isComputingValues.value = false
            if (isCurrentRequest()) {
                revalidatingInputs.value.clear()
            }
            if (pendingValidation?.signature === signature) {
                pendingValidation = undefined
            }
        }

        if (validated) {
            if (currentSignature() !== lastValidatedSignature) {
                return validateInputs()
            }
        }
    }

    function currentSignature(): string {
        const formData = inputsToFormData(inputsMetaData.value, inputsValuesWithNoDefault.value)
        return formData ? formDataSignature(formData) : ""
    }

    function isLocked(input: InputMetaData): boolean {
        return props.lockedInputs?.includes(input.id) ?? false
    }

    function lockedValue(input: InputMetaData): string {
        const value = inputsValues[input.id] ?? input.value
        if (value === undefined || value === null) return ""
        return typeof value === "object" ? JSON.stringify(value) : String(value)
    }

    function requiredRules(input: InputMetaData): FormItemRule[] | undefined {
        if (input.required === false) {
            return undefined
        }

        if (input.type === "BOOL") {
            return [{
                validator: (_rule, val: unknown, callback: (error?: Error) => void) => {
                    if (typeof val === "undefined") {
                        return callback(new Error(t("is required", {field: inputLabel(input)})))
                    }
                    callback()
                },
            }]
        }

        if (input.type === "SELECT" || input.type === "MULTISELECT") {
            return [{
                required: true,
                validator: (_rule, _val: unknown, callback: (error?: Error) => void) => {
                    const val = input.type === "MULTISELECT"
                        ? multiSelectInputs[input.id] as unknown[] | undefined
                        : inputsValues[input.id] as unknown[] | string | undefined
                    if (!val || (Array.isArray(val) ? val.length === 0 : !val)) {
                        return callback(new Error(t("is required", {field: inputLabel(input)})))
                    }
                    callback()
                },
                trigger: "change",
            }]
        }

        return [{required: true, message: t("is required", {field: inputLabel(input)})}]
    }

    function parseArrayValue(inputId: string): unknown[] {
        const value = inputsValues[inputId]
        if (!value) return []

        if (typeof value === "string") {
            try {
                return JSON.parse(value)
            } catch {
                return []
            }
        }
        return []
    }

    function addNewArrayItem(input: InputMetaData): void {
        if (!editableItems[input.id]) {
            editableItems[input.id] = parseArrayValue(input.id).map(item =>
                item?.toString() || "",
            )
        }
        editableItems[input.id].push("")
    }

    function updateArrayValue(input: InputMetaData): void {
        const validItems = editableItems[input.id]
            .filter(item => item && item.trim() !== "")
            .map(item => item.trim())

        inputsValues[input.id] = JSON.stringify(validItems)
        onChange(input)
    }

    function removeArrayItem(input: InputMetaData, index: number): void {
        editableItems[input.id].splice(index, 1)
        updateArrayValue(input)
    }

    function toggleArrayEdit(inputId: string): void {
        const isEditing = editingArrayId.value === inputId
        if (isEditing && editableItems[inputId]) {
            const input = inputsMetaData.value.find(i => i.id === inputId)
            if (input) {
                updateArrayValue(input)
            }
        }
        editingArrayId.value = isEditing ? null : inputId
        if (!isEditing) {
            editableItems[inputId] = parseArrayValue(inputId).map(v => v?.toString() || "")
        }
    }

    function moveArrayItem(input: InputMetaData, direction: "up" | "down", index: number): void {
        const {id} = input
        const items = editableItems[id]
        const isValidMove = direction === "up" ? index > 0 : index < items.length - 1
        if (!isValidMove) return
        const targetIndex = direction === "up" ? index - 1 : index + 1;
        [items[index], items[targetIndex]] = [items[targetIndex], items[index]]

        updateArrayValue(input)
    }

    function namespaceFileName(value: unknown): string | undefined {
        return typeof value === "string" && value.startsWith("nsfile://") ? value.substring(10) : undefined
    }

    function chosenFileName(value: unknown): string | undefined {
        return value && typeof value === "object" && "name" in value && typeof (value as {name: unknown}).name === "string"
            ? (value as {name: string}).name
            : undefined
    }

    function inputRefExpression(id: string): string {
        return `{{ inputs.${id} }}`
    }

    function copyInputRef(id: string): void {
        Utils.copy(inputRefExpression(id))
        KsMessage.success(t("copied"))
    }

    function onInputDragStart(event: DragEvent, id: string): void {
        if (!event.dataTransfer) return
        event.dataTransfer.effectAllowed = "move"
        event.dataTransfer.setData("text/plain", inputRefExpression(id))
    }

    function getAcceptedFileTypes(input: Pick<InputMetaData, "allowedFileExtensions" | "accept">): string {
        if (input.allowedFileExtensions && input.allowedFileExtensions.length > 0) {
            return input.allowedFileExtensions.join(",")
        }
        return input.accept || ""
    }

    const debouncedValidation = debounce(validateInputs, 500)

    let keyListener: ((e: KeyboardEvent) => void) | null = null

    inputsMetaData.value = JSON.parse(JSON.stringify(flattenInputs(props.initialInputs)))
        .filter((input: InputMetaData) => (input.type as string) !== "REUSABLE_INPUTS")

    // Routed through setPrefilledValue rather than assigned raw: a trigger's MULTISELECT value is an
    // array, which the select needs as-is but the submission needs JSON-encoded.
    if (props.selectedTrigger?.inputs) {
        for (const [id, value] of Object.entries(toRaw(props.selectedTrigger.inputs))) {
            setPrefilledValue({id, type: inputsMetaData.value.find(m => m.id === id)?.type}, value)
        }
    }

    restorePersistedValues()

    inputsMetaData.value.forEach((input) => {
        if (inputsValues[input.id] === undefined) {
            input.isDefault = true
        }
    })
    updateDefaults()

    let stopInputsWatch: (() => void) | undefined
    let unmounted = false

    validateInputs().then(() => {
        if (unmounted) return
        stopInputsWatch = watch(
            () => ({...inputsValues}),
            (val) => {
                if (JSON.stringify(val) !== JSON.stringify(previousInputsValues.value)) {
                    debouncedValidation()
                    modelValue.value = {...inputsValues}
                    emit("update:modelValueNoDefault", inputsValuesWithNoDefault.value)
                    persistValues()
                } else {
                    revalidatingInputs.value.clear()
                }
                previousInputsValues.value = JSON.parse(JSON.stringify(val))
            },
            {deep: true},
        )

        modelValue.value = {...inputsValues}

        emit("ready")
    })

    onMounted(() => {
        setTimeout(() => {
            const el = instance?.proxy?.$el as HTMLElement | undefined
            const input = el?.querySelector?.("input")
            if (input && !input.className.includes("mx-input")) {
                input.focus()
            }
        }, 500)

        keyListener = (e: KeyboardEvent) => {
            if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
                e.preventDefault()
                onSubmit()
            }
        }

        document.addEventListener("keydown", keyListener)
    })

    onBeforeUnmount(() => {
        unmounted = true
        stopInputsWatch?.()
        debouncedValidation.cancel()
        if (keyListener) {
            document.removeEventListener("keydown", keyListener)
        }
    })

    function invalidateValidationCache(): void {
        lastValidatedSignature = undefined
        pendingValidation = undefined
        revalidatingInputs.value.clear()
        // A newly selected flow or execution brings its own inputs, which must take their defaults again.
        userEditedInputs.clear()
    }

    watch(() => props.flow, () => {
        invalidateValidationCache()
        validateInputs()
    })

    watch(() => props.execution?.id, () => {
        invalidateValidationCache()
        validateInputs()
    })

    defineExpose({
        goBack,
        focusInput,
        validateInputs,
        inputsValues,
        multiSelectInputs,
        inputsMetaData,
        inputsValidated,
        isComputingValues,
        isComputingInput,
        isLoadingInput,
        inputError,
        onChange,
        copyInputRef,
        onInputDragStart,
        prefillInputValue,
    })
</script>

<style scoped>
.centered {
    align-items: center;
}

.md-label {
    display: inline-flex;
    height: var(--ks-font-size-lg);
}

.input-label-row {
    display: inline-flex;
    align-items: center;
    gap: var(--ks-spacing-1);
}

.inputs-form-footer {
    position: sticky;
    bottom: 0;
    z-index: var(--ks-z-sticky);
    background: var(--ks-bg-surface);
}

.wizard-progress {
    margin-top: 1rem;
    padding: 0.75rem 0 0.25rem;
    border-top: 1px solid var(--ks-border-default);
}

.wizard-step-header {
    margin-bottom: 1rem;
}

.wizard-step-title {
    font-size: var(--ks-font-size-lg);
    font-weight: 600;
    margin: 0 0 0.25rem;
}

.wizard-recap {
    display: flex;
    flex-direction: column;
    gap: 0.75rem;
}

.wizard-recap-section {
    border: 1px solid var(--ks-border-default);
    border-radius: 8px;
    padding: 0.75rem 1rem;
    background: var(--ks-bg-tag);

    .wizard-recap-section-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        margin-bottom: 0.5rem;

        .wizard-recap-section-title {
            font-weight: 600;
        }
    }

    .wizard-recap-field {
        display: flex;
        justify-content: space-between;
        gap: 1rem;
        padding: 0.2rem 0;
        font-size: var(--ks-font-size-sm);

        .wizard-recap-field-label {
            color: var(--ks-text-secondary);
        }

        .wizard-recap-field-value {
            text-align: right;
            word-break: break-word;
        }
    }
}

.wizard-nav {
    display: flex;
    align-items: center;
    margin-top: 1rem;

    .wizard-nav-spacer {
        flex: 1;
    }
}

.input-errors {
    display: flex;
    justify-content: flex-end;
}

.no-inputs-alert {
    margin-bottom: var(--ks-spacing-4);
}

.hint {
    font-size: var(--ks-font-size-xs);
    color: var(--ks-text-secondary);
}

.text-description {
    width: 100%;
    font-size: var(--ks-font-size-xs);
    color: var(--ks-text-secondary);
}

.description-tooltip {
    max-width: 30rem;
    max-height: 20rem;
    overflow-y: auto;
}

.boolean-inputs {
    display: flex;
    align-items: center;
    width: 100%;
}

.kel-input-file {
    display: flex;
    align-items: center;

    .kel-input__inner {
        cursor: pointer;
    }

    .kel-input__wrapper {
        padding: 0.5rem;
    }

}

.array-input {
    width: 100%;
}

.array-edit-button {
    padding: var(--ks-spacing-4);
}

.preview {
    display: flex;
    align-items: center;
    gap: 10px;

    .tags {
        flex: 1;
        background: var(--ks-bg-input);
        border: 1px solid var(--ks-border-default);
        border-radius: 4px;
        display: flex;
        flex-wrap: wrap;
        align-items: center;
        padding: 5px;
        min-height: 32px;
        box-sizing: border-box;
        gap: 4px;

        & .tag {
            display: inline-flex;
            align-items: center;
            border-radius: 4px;
            background-color: var(--ks-bg-tag);
            color: var(--ks-text-primary);
        }
    }
}

.edit_input {
    .list-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        margin-bottom: var(--ks-spacing-2);

        .array-cell-wrapper {
            position: relative;
            flex: 1;
            min-width: 0;
        }

        .array-cell {
            --ks-input-border-color: transparent;
            --ks-input-border: 1px solid var(--ks-border-default);
            --ks-input-radius: 5px;
            --ks-input-inner-padding-end: 0.8125rem;
            --ks-input-text-color: var(--ks-text-warning);
            --ks-input-font-size: var(--ks-font-size-sm);
        }

        .controls-input {
            position: absolute;
            display: flex;
            flex-direction: column;
            right: 2px;
            top: 50%;
            transform: translateY(-50%);
            padding: 0 var(--ks-spacing-1);
            border-left: 1px solid var(--ks-border-default);
            color: var(--ks-text-secondary);
            cursor: pointer;
        }
    }

    .add-new {
        margin-top: var(--ks-spacing-1);
        padding: 5px 8px;
        border: 0;
        color: var(--ks-text-dim);
        font-size: var(--ks-font-size-sm);
        background: none;

        &:hover {
            color: var(--ks-text-secondary);
        }
    }

    .array-edit-actions {
        display: flex;
        justify-content: flex-end;
        margin-top: var(--ks-spacing-2);
    }
}

.input-form-item {
    &:has(.edit_input) {
        padding: 1rem;
        border-radius: 8px;
        border: 1px solid var(--ks-border-default);
        background-color: var(--ks-bg-active);
    }
}

.editor {
    --ks-editor-max-height: 200px;
    --ks-editor-overflow-x: hidden;
}

.custom-file-input {
  color: transparent;
  width: 120px;
}

.custom-file-input::-webkit-file-upload-text {
  visibility: hidden;
}

.kel-input-file {
  .kel-input__wrapper {
    display: flex;
    align-items: center;
    padding: 4px 0 4px 0;
    position: relative;
    max-width: 100%;

    &:focus-within {
      box-shadow: 0 0 0 1px var(--ks-border-focus) inset;
    }
  }

  .custom-file-input {
    max-width: 110px;
    min-width: 110px;
    position: relative;
    z-index: 1;
  }

  .file-placeholder {
    margin-left: 8px;
    color: var(--ks-text-secondary) !important;
    font-size: var(--ks-font-size-sm);
    flex: 1;
    max-width: calc(100% - 140px); /* 110px for button + 30px for margins/padding */
    min-width: 0;
    display: block;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    padding-right: 16px;
  }
}
</style>
