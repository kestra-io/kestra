import type {CaptureResult} from "posthog-js"
import {useApiStore} from "../stores/api"
import {useMiscStore} from "override/stores/misc"
import {ensureUid, getUid} from "../utils/uid"

export interface SetupEventData {
    type: string
    instance_id?: string
    user_id?: string
    [key: string]: unknown
}

interface UserFormData {
    firstName?: string
    lastName?: string
    username?: string
}

interface Config {
    isAnonymousUsageEnabled?: boolean
    isUiAnonymousUsageEnabled?: boolean
    uuid?: string
    version?: string
    edition?: string
}

function statsGlobalData(config: Config, uid: string) {
    return {
        from: "APP",
        iid: config.uuid,
        uid: uid,
        app: {
            version: config.version,
            type: config.edition,
        },
    }
}

// Generic browser messages for a request that never got a response (backend unreachable, offline, proxy, ad blocker).
const NETWORK_FAILURE_MESSAGES = new Set([
    "failed to fetch",
    "load failed",
    "networkerror when attempting to fetch resource.",
])

// posthog-js names a bare DOM event (`Event`, `CustomEvent`, `ErrorEvent`, `ProgressEvent`) thrown or rejected like this,
// for example a failed resource, stream or socket. It carries no stack and no message, so there is nothing to act on.
const SYNTHETIC_EVENT_MESSAGE = /^[a-z]*event captured as exception with keys: istrusted$/

function isNoiseMessage(value: unknown): boolean {
    if (typeof value !== "string") return false

    const message = value.trim().toLowerCase()
    return NETWORK_FAILURE_MESSAGES.has(message) || SYNTHETIC_EVENT_MESSAGE.test(message)
}

export function dropNoiseExceptions(event: CaptureResult | null): CaptureResult | null {
    if (event?.event !== "$exception") return event

    const values = event.properties?.$exception_values
    if (!Array.isArray(values) || values.length === 0) return event

    return values.every(isNoiseMessage) ? null : event
}

const SURVEY_HOOKS_FLAG = "__kestra_posthog_survey_hooks_installed"

declare global {
    interface Window {
        [SURVEY_HOOKS_FLAG]?: boolean
    }
}

function installSurveyHooksOnce() {
    if (window[SURVEY_HOOKS_FLAG]) return
    window[SURVEY_HOOKS_FLAG] = true

    let surveyVisible = false
    window.addEventListener("PHSurveyShown", () => {
        surveyVisible = true
    })

    window.addEventListener("PHSurveyClosed", () => {
        surveyVisible = false
    })

    window.addEventListener("KestraRouterAfterEach", () => {
        if (surveyVisible) {
            window.dispatchEvent(new Event("PHSurveyClosed"))
            surveyVisible = false
        }
    })
}

export async function initPostHogForSetup(config: Config): Promise<void> {
    try {
        const uid = ensureUid()

        const {default: posthog} = await import("posthog-js")

        // PostHog can already be initialized (e.g. user logs out then logs back in without a full page refresh).
        // In that case we don't need to init again.
        if (posthog.__loaded) {
            installSurveyHooksOnce()
            return
        }

        const apiStore = useApiStore()
        const apiConfig = await apiStore.loadConfig()

        if (!apiConfig?.posthog?.token) return

        posthog.init(apiConfig.posthog.token, {
            api_host: apiConfig.posthog.apiHost,
            ui_host: "https://eu.posthog.com",
            capture_pageview: false,
            capture_pageleave: true,
            autocapture: {
                dom_event_allowlist: ["click"],
                element_allowlist: ["a", "button"],
            },
            mask_all_text: true,
            capture_exceptions: true,
            before_send: dropNoiseExceptions,
            capture_dead_clicks: true,
            rageclick: true,
            capture_performance: {web_vitals: true},
        })

        posthog.register_for_session(statsGlobalData(config, uid))

        if (!posthog.get_property("__alias")) {
            posthog.alias(apiConfig.id)
        }

        installSurveyHooksOnce()
    } catch (error) {
        console.error("Failed to initialize PostHog:", error)
    }
}

export function trackSetupEvent(
    eventName: string,
    additionalData: Record<string, unknown>,
    userFormData: UserFormData,
): void {
    const miscStore = useMiscStore()
    const uid = getUid()

    if (!miscStore.configs?.isAnonymousUsageEnabled || !uid) return

    const userInfo = userFormData.firstName ? {
        user_firstname: userFormData.firstName,
        user_lastname: userFormData.lastName,
        user_email: userFormData.username,
    } : {}

    const eventData: SetupEventData = {
        type: eventName,
        instance_id: miscStore.configs?.uuid,
        user_id: uid,
        ...userInfo,
        ...additionalData,
    }

    useApiStore().posthogEvents(eventData)
}
