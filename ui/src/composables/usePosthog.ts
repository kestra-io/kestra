import {useApiStore} from "../stores/api"
import {useMiscStore} from "override/stores/misc"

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

function statsGlobalData(config: Config, uid: string): any {
    return {
        from: "APP",
        iid: config.uuid,
        uid: uid,
        app: {
            version: config.version,
            type: config.edition
        }
    }
}

export async function initPostHogForSetup(config: Config): Promise<void> {
    if (import.meta.env.MODE === "development") return
    try {
        if (!config.isUiAnonymousUsageEnabled || import.meta.env.MODE === "development") return

        const apiStore = useApiStore()
        const apiConfig = await apiStore.loadConfig()

        if (!apiConfig?.posthog?.token || (window as any).posthog?.__loaded) return

        const uid = getUID()
        if (!uid) return

        const {default: posthog} = await import("posthog-js")

        let redirectErrors = 0
        const REDIRECT_ERROR_THRESHOLD = 3

        posthog.init(apiConfig.posthog.token, {
            api_host: apiConfig.posthog.apiHost,
            ui_host: "https://eu.posthog.com",
            capture_pageview: false,
            capture_pageleave: true,
            autocapture: false,
            // Kestra does not use session replay. The recorder script is fetched unpinned from the PostHog CDN
            // and no longer matches the SDK bundled in this release, which throws "onRemoteConfig is not a function".
            disable_session_recording: true,
            on_request_error: (res) => {
                // 301/308 redirects that the browser can't follow (CORS) arrive here
                // as status 0 (network error) or the redirect status itself.
                // After a few consecutive failures, stop surveys from hammering the network.
                if (res.statusCode === 0 || res.statusCode === 301 || res.statusCode === 308) {
                    redirectErrors++
                    if (redirectErrors >= REDIRECT_ERROR_THRESHOLD) {
                        posthog.set_config({disable_surveys: true})
                    }
                } else {
                    redirectErrors = 0
                }
            },
        })

        posthog.register_for_session(statsGlobalData(config, uid));

        if (!posthog.get_property("__alias")) {
            posthog.alias(apiConfig.id)
        }

        let surveyVisible = false;
        window.addEventListener("PHSurveyShown", () => {
            surveyVisible = true;
        });

        window.addEventListener("PHSurveyClosed", () => {
            surveyVisible = false;
        })

        window.addEventListener("KestraRouterAfterEach", () => {
            if (surveyVisible) {
                window.dispatchEvent(new Event("PHSurveyClosed"))
                surveyVisible = false;
            }
        })
    } catch (error) {
        console.error("Failed to initialize PostHog:", error)
    }
}

export function trackSetupEvent(
    eventName: string,
    additionalData: Record<string, any>,
    userFormData: UserFormData
): void {
    const miscStore = useMiscStore()
    const uid = getUID()

    if (!miscStore.configs?.isAnonymousUsageEnabled || !uid) return

    const userInfo = userFormData.firstName ? {
        user_firstname: userFormData.firstName,
        user_lastname: userFormData.lastName,
        user_email: userFormData.username
    } : {}

    const eventData: SetupEventData = {
        type: eventName,
        instance_id: miscStore.configs?.uuid,
        user_id: uid,
        ...userInfo,
        ...additionalData
    }

    useApiStore().posthogEvents(eventData)
}

const getUID = (): string | null => localStorage.getItem("uid")
