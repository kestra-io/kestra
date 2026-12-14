<template>
    <KsDialog
        data-test="survey-dialog"
        v-model="isVisible"
        :title="$t('setup.titles.survey')"
        :showClose="true"
        :closeOnClickModal="false"
        :closeOnPressEscape="true"
        @close="handleClose"
        scrollable
    >
        <div class="survey-content">
            <div class="question-section">
                <h4>{{ $t('setup.survey.company_size') }}</h4>
                <div class="company-size-options">
                    <KsRadioGroup data-test="survey-dialog-company-size-radios" v-model="companySize">
                        <KsRadio
                            data-test="survey-dialog-radio"
                            v-for="option in companySizeOptions"
                            :key="option.value"
                            :value="option.value"
                        >
                            {{ $t(option.labelKey) }}
                        </KsRadio>
                    </KsRadioGroup>
                </div>
            </div>

            <KsDivider />

            <div class="question-section">
                <h4>{{ $t('setup.survey.use_case') }}</h4>
                <div class="use-case-options">
                    <KsCheckboxGroup data-test="survey-dialog-use-cases-checkbox-group" v-model="useCases">
                        <KsCheckbox
                            data-test="survey-dialog-checkbox"
                            v-for="option in useCaseOptions"
                            :key="option.value"
                            :value="option.value"
                        >
                            {{ $t(option.labelKey) }}
                        </KsCheckbox>
                    </KsCheckboxGroup>
                </div>
            </div>

            <KsDivider />


            <div class="newsletter-section">
                <KsCheckbox data-test="survey-dialog-subscribe-newsletter-checkbox" v-model="subscribeNewsletter">
                    <span>{{ $t("setup.survey.newsletter") }}</span>
                </KsCheckbox>
            </div>
        </div>

        <template #footer>
            <div class="dialog-footer">
                <KsButton data-test="survey-dialog-skip" @click="handleSkip">
                    {{ $t('setup.survey.skip') }}
                </KsButton>
                <KsButton data-test="survey-dialog-submit" type="primary" @click="handleSubmit">
                    {{ $t('setup.survey.continue') }}
                </KsButton>
            </div>
        </template>
    </KsDialog>
</template>

<script setup lang="ts">
    import {computed, ref} from "vue"
    import {useApiStore} from "../stores/api"
    import {useMiscStore} from "override/stores/misc"

    interface Props {
        visible?: boolean
    }

    interface SurveyEventData {
        company_size?: string
        use_cases?: string[]
        newsletter_subscribed?: boolean
    }

    const props = withDefaults(defineProps<Props>(), {
        visible: false,
    })

    const emit = defineEmits<{
        close: []
        skip: []
        submit: [data: {
            companySize: string
            useCases: string[]
            subscribeNewsletter: boolean
        }]
    }>()

    const apiStore = useApiStore()
    const miscStore = useMiscStore()

    const companySize = ref("")
    const useCases = ref<string[]>([])
    const subscribeNewsletter = ref(false)

    const companySizeOptions = [
        {value: "1-10", labelKey: "setup.survey.company_1_10"},
        {value: "11-50", labelKey: "setup.survey.company_11_50"},
        {value: "50-250", labelKey: "setup.survey.company_50_250"},
        {value: "250+", labelKey: "setup.survey.company_250_plus"},
        {value: "personal", labelKey: "setup.survey.company_personal"},
    ]

    const useCaseOptions = [
        {value: "infrastructure", labelKey: "setup.survey.use_case_infrastructure"},
        {value: "business", labelKey: "setup.survey.use_case_business"},
        {value: "data", labelKey: "setup.survey.use_case_data"},
        {value: "ml", labelKey: "setup.survey.use_case_ml"},
        {value: "other", labelKey: "setup.survey.use_case_other"},
    ]

    const isVisible = computed({
        get: () => props.visible,
        set: (value: boolean) => {
            if (!value) emit("close")
        },
    })

    const handleClose = () => {
        emit("close")
    }

    const handleSkip = () => {
        trackSurveyEvent("survey_skipped", {
            company_size: companySize.value || undefined,
            use_cases: useCases.value.length > 0 ? useCases.value : undefined,
            newsletter_subscribed: subscribeNewsletter.value,
        })
        emit("skip")
        emit("close")
    }

    const handleSubmit = () => {
        const surveyData = {
            companySize: companySize.value,
            useCases: useCases.value,
            subscribeNewsletter: subscribeNewsletter.value,
        }

        trackSurveyEvent("survey_submitted", {
            company_size: surveyData.companySize,
            use_cases: surveyData.useCases,
            newsletter_subscribed: surveyData.subscribeNewsletter,
        })

        emit("submit", surveyData)
        emit("close")
    }

    const trackSurveyEvent = (eventName: string, additionalData: SurveyEventData = {}) => {
        const configs = miscStore.configs

        apiStore.posthogEvents({
            type: eventName,
            instance_id: configs?.uuid,
            survey_context: "standalone_dialog",
            ...additionalData,
        })
    }
</script>

<style scoped>
.survey-content {
    padding: 1rem;

    .question-section {
        margin-bottom: var(--ks-spacing-6);

        h4 {
            color: var(--ks-text-primary);
            font-size: var(--ks-font-size-base);
            font-weight: 700;
            margin: 0 0 var(--ks-spacing-4) 0;
        }
    }

    .company-size-options {
        & :deep(.kel-radio-group) {
            display: flex;
            flex-wrap: wrap;
            gap: var(--ks-spacing-4);

            .kel-radio {
                margin-right: 0;
                margin-bottom: 0;

                .kel-radio__input {
                    .kel-radio__inner {
                        background-color: transparent;
                        border-color: var(--ks-icon-muted);
                        border-width: 2px;
                        width: 24px;
                        height: 24px;

                        &::after {
                            display: none;
                        }
                    }

                    &.is-checked .kel-radio__inner {
                        background-color: transparent;
                        border-color: var(--ks-btn-primary-bg-default);
                        border-width: 2px;

                        &::after {
                            display: block;
                            content: '';
                            background-color: var(--ks-btn-primary-bg-default);
                            width: 12px;
                            height: 12px;
                            border-radius: 50%;
                            position: absolute;
                            left: 50%;
                            top: 50%;
                            transform: translate(-50%, -50%);
                        }
                    }
                }

                .kel-radio__label {
                    color: var(--ks-text-primary);
                    padding-left: var(--ks-spacing-2);
                    font-size: var(--ks-font-size-sm);
                }
            }
        }
    }

    .use-case-options {
        & :deep(.kel-checkbox-group) {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: var(--ks-spacing-3) var(--ks-spacing-5);

            .kel-checkbox {
                margin-right: 0;
                margin-bottom: 0;

                .kel-checkbox__input {
                    .kel-checkbox__inner {
                        background-color: transparent;
                        border-color: var(--ks-icon-muted);
                        width: 18px;
                        height: 18px;
                        border-radius: 0.125rem;

                        &::after {
                            border-color: var(--ks-btn-primary-text);
                            width: 6px;
                            height: 9px;
                            left: 4px;
                            top: 1px;
                        }
                    }

                    &.is-checked .kel-checkbox__inner {
                        background-color: var(--ks-btn-primary-bg-default);
                        border-color: var(--ks-btn-primary-bg-default);
                    }
                }

                .kel-checkbox__label {
                    color: var(--ks-text-primary);
                    padding-left: 0.625rem;
                    font-size: var(--ks-font-size-sm);
                    line-height: 22px;
                }
            }
        }
    }

    .newsletter-section {
        padding-top: var(--ks-spacing-1);

        & :deep(.kel-checkbox) {
            .kel-checkbox__input {
                .kel-checkbox__inner {
                    background-color: transparent;
                    border-color: var(--ks-icon-muted);
                    width: 18px;
                    height: 18px;
                    border-radius: 0.125rem;

                    &::after {
                        border-color: var(--ks-btn-primary-text);
                        width: 6px;
                        height: 9px;
                        left: 4px;
                        top: 1px;
                    }
                }

                &.is-checked .kel-checkbox__inner {
                    background-color: var(--ks-btn-primary-bg-default);
                    border-color: var(--ks-btn-primary-bg-default);
                }
            }

            .kel-checkbox__label {
                color: var(--ks-text-secondary);
                font-size: var(--ks-font-size-sm);
                line-height: 22px;
                padding-left: 0.625rem;
            }
        }
    }
}

.dialog-footer {
    padding: 1rem;
    display: flex;
    gap: var(--ks-spacing-3);
    justify-content: flex-end;
}
</style>
