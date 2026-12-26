<template>
    <KsRow class="setup-container" :gutter="30" justify="center" align="middle">
        <KsCol :xs="24" :md="8" class="setup-sidebar">
            <div class="logo-container">
                <Logo class="setup-logo" />
            </div>
            <KsSteps :space="60" direction="vertical" :active="activeStep" finishStatus="success">
                <KsStep :icon="activeStep > 0 ? CheckBold : AccountOutline" :title="$t('setup.steps.user')" />
                <KsStep
                    :icon="activeStep > 1 ? CheckBold : MessageOutline"
                    :title="$t('setup.steps.survey')"
                />
                <KsStep :icon="LightningBolt" :title="$t('setup.steps.complete')" />
            </KsSteps>
        </KsCol>
        <KsCol :xs="24" :md="16" class="setup-main">
            <KsCard data-test="basic-auth-setup-titles-user-card" class="setup-card">
                <template #header v-if="activeStep !== 2">
                    <div class="card-header">
                        <KsText size="large" class="header-title" v-if="activeStep === 0">
                            {{ $t('setup.titles.user') }}
                        </KsText>
                        <KsText size="large" class="header-title" v-else-if="activeStep === 1">
                            {{ $t('setup.titles.survey') }}
                        </KsText>
                        <KsText v-if="activeStep === 0" class="header-subtitle">
                            {{ $t('setup.subtitles.user') }}
                        </KsText>
                        <KsButton data-test="basic-auth-setup-survey-skip" v-if="activeStep === 1" class="skip-button" @click="handleSurveySkip()">
                            {{ $t('setup.survey.skip') }}
                        </KsButton>
                    </div>
                </template>

                <div class="setup-card-body">
                    <div v-if="activeStep === 0">
                        <KsForm ref="userForm" class="user-form" labelPosition="top" :rules="userRules" :model="formData" :showMessage="false" @submit.prevent="handleUserFormSubmit()">
                            <div class="user-field">
                                <KsFormItem data-test="basic-auth-setup-username-field" :label="$t('setup.form.username')" prop="username" class="field">
                                    <KsInput data-test="basic-auth-setup-username-input" v-model="userFormData.username" placeholder="admin@company.com" type="email">
                                        <template #suffix v-if="getFieldError('username')">
                                            <KsTooltip placement="top" :content="getFieldError('username')">
                                                <KsIcon class="validation-icon error"><InformationOutline /></KsIcon>
                                            </KsTooltip>
                                        </template>
                                    </KsInput>
                                </KsFormItem>
                                <div class="username-requirements">
                                    <KsText class="username-hint">
                                        {{ $t('setup.form.username_hint') }}
                                    </KsText>
                                </div>
                            </div>
                            <div class="user-field">
                                <KsFormItem data-test="basic-auth-setup-password-field" :label="$t('setup.form.password')" prop="password" class="field">
                                    <KsInput
                                        data-test="basic-auth-setup-password-input"
                                        type="password"
                                        showPassword
                                        v-model="userFormData.password"
                                        placeholder="StrongPass1"
                                    />
                                </KsFormItem>
                                <KsPasswordRequirements
                                    :password="userFormData.password"
                                    @update:valid="isPasswordValid = $event"
                                />
                            </div>
                            <div class="user-field">
                                <KsFormItem data-test="basic-auth-setup-confirm-password-field" :label="$t('confirm password')" class="field">
                                    <KsInput
                                        data-test="basic-auth-setup-confirm-password-input"
                                        type="password"
                                        showPassword
                                        v-model="confirmPassword"
                                        :placeholder="$t('confirm password')"
                                    />
                                </KsFormItem>
                                <KsCheckItem data-test="basic-auth-setup-match-check-item" :met="passwordsMatch">
                                    {{ $t('password_requirements.match') }}
                                </KsCheckItem>
                            </div>
                        </KsForm>
                        <div class="setup-actions user-actions">
                            <KsButton data-test="basic-auth-setup-user-form-submit" type="primary" class="action" @click="handleUserFormSubmit()" :disabled="!isUserStepValid">
                                {{ $t("setup.confirm.confirm") }}
                            </KsButton>
                        </div>
                    </div>

                    <div v-else-if="activeStep === 1">
                        <KsForm ref="surveyForm" class="survey-form" labelPosition="top" :model="surveyData" :showMessage="false">
                            <KsFormItem data-test="basic-auth-setup-survey-company-size-field" :label="$t('setup.survey.company_size')" class="field">
                                <KsSelect
                                    data-test="basic-auth-setup-main-goal-select"
                                    v-model="surveyData.mainGoal"
                                    :placeholder="$t('select')"
                                    class="survey-select"
                                >
                                    <KsOption
                                        v-for="option in intentOptions"
                                        :key="option.value"
                                        :label="option.label"
                                        :value="option.value"
                                    />
                                </KsSelect>
                            </KsFormItem>

                            <KsFormItem data-test="basic-auth-setup-survey-use-case-field" :label="$t('setup.survey.use_case')" class="field">
                                <div class="use-case-checkboxes">
                                    <KsCheckboxGroup data-test="basic-auth-setup-use-cases-checkbox-group" v-model="surveyData.useCases" class="use-case-group">
                                        <KsCheckbox
                                            data-test="basic-auth-setup-survey-checkbox"
                                            v-for="option in useCaseOptions"
                                            :key="option.value"
                                            :value="option.value"
                                            class="survey-checkbox"
                                        >
                                            {{ option.label }}
                                        </KsCheckbox>
                                    </KsCheckboxGroup>
                                </div>
                            </KsFormItem>

                            <KsFormItem data-test="basic-auth-setup-survey-newsletter-heading-field" :label="$t('setup.survey.newsletter_heading')" class="field newsletter-form-item">
                                <KsCheckbox data-test="basic-auth-setup-newsletter-checkbox" v-model="surveyData.newsletter" class="newsletter-checkbox">
                                    {{ $t('setup.survey.newsletter') }}
                                </KsCheckbox>
                            </KsFormItem>
                        </KsForm>

                        <div class="setup-actions">
                            <KsButton data-test="basic-auth-setup-survey-continue" type="primary" class="action" @click="handleSurveyContinue()">
                                {{ $t("setup.survey.continue") }}
                            </KsButton>
                        </div>
                    </div>

                    <div v-else-if="activeStep === 2" class="success-step">
                        <KsLogoBadge />
                        <div class="success-content">
                            <h1 class="success-title">
                                {{ $t('setup.success.title') }}
                            </h1>
                            <p class="success-subtitle">
                                {{ $t('setup.success.subtitle') }}
                            </p>
                        </div>
                        <KsButton data-test="basic-auth-setup-complete-setup" @click="completeSetup()" type="primary" class="action success-button">
                            {{ $t('setup.steps.complete') }}
                        </KsButton>
                    </div>
                </div>
            </KsCard>
        </KsCol>
    </KsRow>
</template>

<script setup lang="ts">
    import {ref, computed, watch, onUnmounted, type Ref} from "vue"
    import type {FormInstance} from "@kestra-io/design-system"
    import {useRouter} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {useMiscStore} from "override/stores/misc"
    import {useSurveySkip} from "../../composables/useSurveyData"
    import {useDisposableEmailGuard} from "./disposableEmailGuard"
    import {trackSetupEvent} from "../../composables/usePosthog"
    import {identifyPosthogUser} from "../../utils/posthog"

    import AccountOutline from "vue-material-design-icons/AccountOutline.vue"
    import LightningBolt from "vue-material-design-icons/LightningBolt.vue"
    import MessageOutline from "vue-material-design-icons/MessageOutline.vue"
    import Logo from "../home/Logo.vue"
    import CheckBold from "vue-material-design-icons/CheckBold.vue"
    import InformationOutline from "vue-material-design-icons/InformationOutline.vue"
    import {storageKeys} from "../../utils/constants"

    interface UserFormData {
        username: string
        password: string
    }

    interface SurveyData {
        mainGoal: string
        useCases: string[]
        newsletter: boolean
    }

    interface CompanySizeOption {
        value: string
        label: string
    }

    const {t} = useI18n()
    const router = useRouter()
    const miscStore = useMiscStore()

    const {storeSurveySkipData} = useSurveySkip()

    const activeStep = ref(0)
    const userForm: Ref<FormInstance | null> = ref(null)

    const userFormData = ref<UserFormData>({
        username: "",
        password: "",
    })

    const confirmPassword = ref("")

    const surveyData = ref<SurveyData>({
        mainGoal: "",
        useCases: [],
        newsletter: false,
    })

    const formData = computed(() => userFormData.value)

    const initializeSetup = async () => {
        try {
            // Public, unauthenticated endpoint: only isBasicAuthInitialized is available at this stage.
            const loginConfig = await miscStore.loadLoginConfig()

            if (loginConfig?.isBasicAuthInitialized) {
                localStorage.removeItem(storageKeys.BASIC_AUTH_SETUP_IN_PROGRESS)
                localStorage.removeItem(storageKeys.SETUP_START_TIME)
                router.push({name: "login"})
                return
            }

            // The full configuration (needed for posthog init and setup-flow tracking) requires
            // authentication and is not available until the account below has been created;
            // trackSetupEvent/initPosthogIfEnabled no-op gracefully without it.

            localStorage.setItem(storageKeys.BASIC_AUTH_SETUP_IN_PROGRESS, "true")
            localStorage.setItem(storageKeys.SETUP_START_TIME, Date.now().toString())
        } catch {
            /* Silently handle config loading errors */
        }
    }

    initializeSetup()

    onUnmounted(() => {
        if (localStorage.getItem(storageKeys.BASIC_AUTH_SETUP_COMPLETED) !== "true") {
            localStorage.removeItem(storageKeys.BASIC_AUTH_SETUP_IN_PROGRESS)
        }
    })

    const intentOptions = computed<CompanySizeOption[]>(() => [
        {value: "learning_exploring", label: t("setup.survey.company_1_10")},
        {value: "personal_project", label: t("setup.survey.company_11_50")},
        {value: "evaluating_team_company", label: t("setup.survey.company_50_250")},
        {value: "production_use", label: t("setup.survey.company_250_plus")},
    ])

    const useCaseOptions = computed<CompanySizeOption[]>(() => [
        {value: "infrastructure", label: t("setup.survey.use_case_infrastructure")},
        {value: "data", label: t("setup.survey.use_case_data")},
        {value: "ml", label: t("setup.survey.use_case_ml")},
        {value: "business", label: t("setup.survey.use_case_business")},
        {value: "scheduling", label: t("setup.survey.use_case_scheduling")},
        {value: "other", label: t("setup.survey.use_case_other")},
    ])

    const EMAIL_REGEX = /^[a-zA-Z0-9_!#$%&'*+/=?`{|}~^.-]+@[a-zA-Z0-9.-]+$/

    const disposableEmail = useDisposableEmailGuard(async () => (await import("mailchecker")).default)

    const isEmailAllowed = computed(() => disposableEmail.isAllowed(userFormData.value.username))

    watch(() => userFormData.value.username, (email) => {
        if (email) void disposableEmail.ensureLoaded()
    }, {immediate: true})

    const validateEmail = async (_rule: unknown, value: string, callback: (error?: Error) => void) => {
        if (!value) {
            callback(new Error(t("setup.validation.email_required")))
            return
        }

        if (!EMAIL_REGEX.test(value)) {
            callback(new Error(t("setup.validation.email_invalid")))
            return
        }

        const checker = await disposableEmail.ensureLoaded()
        if (checker && !checker.isValid(value)) {
            callback(new Error(t("setup.validation.email_temporary_not_allowed")))
            return
        }

        callback()
    }

    const isPasswordValid = ref(false)

    const passwordsMatch = computed(() =>
        userFormData.value.password.length > 0 &&
        userFormData.value.password === confirmPassword.value,
    )

    const userRules = computed(() => ({
        username: [{required: true, validator: validateEmail, trigger: "blur"}],
    }))

    const isUserStepValid = computed(() => {
        const data = userFormData.value
        return Boolean(data.username) &&
            EMAIL_REGEX.test(data.username) &&
            isEmailAllowed.value &&
            isPasswordValid.value &&
            passwordsMatch.value
    })

    const getFieldError = (fieldName: string) => {
        if (!userForm.value) return undefined
        const field = userForm.value.fields?.find((f) => f.prop === fieldName)
        return field?.validateState === "error" ? field.validateMessage : undefined
    }

    const handleUserFormSubmit = async () => {
        try {
            const normalizedEmail = userFormData.value.username.trim()

            await miscStore.addBasicAuth({
                username: normalizedEmail,
                password: userFormData.value.password,
            })

            localStorage.setItem(storageKeys.BASIC_AUTH_USERNAME, normalizedEmail)

            await identifyPosthogUser(miscStore.configs, {email: normalizedEmail})

            trackSetupEvent("setup_flow:account_created", {
                user_email: normalizedEmail,
            }, userFormData.value)


            localStorage.setItem(storageKeys.BASIC_AUTH_USER_CREATED, "true")

            activeStep.value = 1
        } catch (error: unknown) {
            trackSetupEvent("setup_flow:account_creation_failed", {
                error_message: error instanceof Error ? error.message : "Unknown error",
            }, userFormData.value)
            console.error("Failed to create basic auth account:", error)
        }
    }

    const handleSurveyContinue = () => {
        localStorage.setItem(storageKeys.BASIC_AUTH_SURVEY_DATA, JSON.stringify(surveyData.value))

        const surveySelections: Record<string, unknown> = {
            main_goal: surveyData.value.mainGoal,
            use_cases: surveyData.value.useCases,
            use_cases_count: surveyData.value.useCases.length,
            newsletter_opted_in: surveyData.value.newsletter,
            survey_action: "submitted",
        }

        if (surveyData.value.useCases.length > 0) {
            surveyData.value.useCases.forEach(useCase => {
                surveySelections[`use_case_${useCase}`] = true
            })
        }

        trackSetupEvent("setup_flow:marketing_survey_submitted", {
            ...surveySelections,
        }, userFormData.value)

        activeStep.value = 2
    }

    const handleSurveySkip = () => {
        const surveySelections: Record<string, unknown> = {
            main_goal: surveyData.value.mainGoal,
            newsletter_opted_in: surveyData.value.newsletter,
            survey_action: "skipped",
        }

        if (surveyData.value.useCases.length > 0) {
            surveyData.value.useCases.forEach(useCase => {
                surveySelections[`use_case_${useCase}`] = true
            })
        }

        storeSurveySkipData({
            ...surveySelections,
        })

        trackSetupEvent("setup_flow:marketing_survey_skipped", {
            ...surveySelections,
        }, userFormData.value)

        activeStep.value = 2
    }

    const completeSetup = () => {
        const savedSurveyData = localStorage.getItem(storageKeys.BASIC_AUTH_SURVEY_DATA)
        const surveySelections = savedSurveyData ? JSON.parse(savedSurveyData) : {}
        const normalizedEmail = userFormData.value.username.trim()

        const completeEventPayload: Record<string, unknown> = {
            user_email: normalizedEmail,
            newsletter_opted_in: surveyData.value.newsletter,
            ...surveySelections,
        }

        trackSetupEvent("setup_flow:completed", completeEventPayload, userFormData.value)

        localStorage.setItem(storageKeys.BASIC_AUTH_SETUP_COMPLETED, "true")
        localStorage.removeItem(storageKeys.BASIC_AUTH_SETUP_IN_PROGRESS)
        localStorage.removeItem(storageKeys.SETUP_START_TIME)
        localStorage.removeItem(storageKeys.BASIC_AUTH_SURVEY_DATA)
        localStorage.removeItem(storageKeys.BASIC_AUTH_USER_CREATED)
        localStorage.setItem(storageKeys.BASIC_AUTH_SETUP_COMPLETED_AT, new Date().toISOString())

        router.push({name: "ai"})
    }
</script>

<style src="./setup.css" scoped />

<style scoped>
    .setup-actions {
        display: flex;
        justify-content: flex-end;
    }

    .user-actions {
        gap: var(--ks-spacing-1);
    }
</style>
