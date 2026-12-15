import {computed, onMounted, ref, watch} from "vue"
import {useRoute} from "vue-router"

import {useProductTourStore} from "../../../stores/productTour"
import {useTourVariant} from "override/components/onboarding/tour/useTourVariant"
import {TourQueryMode} from "./tourVariant"

function useTourRoute() {
    const route = useRoute()
    const tourStore = useProductTourStore()
    const variant = useTourVariant()

    return computed(() => {
        if (tourStore.state.status === "skipped") {
            return {query: {...route.query, tour: TourQueryMode.RESUME}}
        }
        return variant.entryRoute(route.params.tenant as string | undefined)
    })
}

function useTourKey() {
    const variant = useTourVariant()

    return (suffix: string) => `${variant.i18nPrefix}.${suffix}`
}

function useEligibility() {
    const variant = useTourVariant()
    const eligible = ref(false)
    let latestCheck = 0

    // Re-checks can overlap (add then remove), so only the latest one's answer counts.
    const refresh = async () => {
        const check = ++latestCheck
        let answer: boolean
        try {
            answer = await variant.eligible()
        } catch {
            answer = false
        }
        if (check === latestCheck) eligible.value = answer
    }

    onMounted(refresh)
    if (variant.entryGate) watch(variant.entryGate.recheckOn, () => void refresh())

    return {eligible, refresh}
}

/** Whether the variant's in-app tour entries may show: always without an `entryGate`, else only while `eligible()` holds. */
export function useProductTourEntryGate() {
    if (!useTourVariant().entryGate) return {open: computed(() => true)}

    const {eligible} = useEligibility()
    return {open: computed(() => eligible.value)}
}

/** Whether the variant's tour entries show disabled; re-checked on its `entryGate` signal, and a failed check blocks nothing. */
export function useProductTourEntryBlocked() {
    const {entryBlocked, entryGate} = useTourVariant()
    const blocked = ref(false)
    if (!entryBlocked) return blocked

    let latestCheck = 0
    const refresh = async () => {
        const check = ++latestCheck
        const answer = await entryBlocked().catch(() => false)
        if (check === latestCheck) blocked.value = answer
    }

    onMounted(refresh)
    if (entryGate) watch(entryGate.recheckOn, () => void refresh())

    return blocked
}

function useProductTourAvailability() {
    const tourStore = useProductTourStore()
    const variant = useTourVariant()

    const {eligible: isNewInstance, refresh} = useEligibility()

    const wasSkipped = computed(() => tourStore.state.status === "skipped")

    const available = computed(
        () => (isNewInstance.value || (wasSkipped.value && !variant.entryGate))
            && tourStore.state.status !== "completed"
            && !tourStore.isGuidedActive,
    )

    watch(() => tourStore.state.status, () => void refresh())

    return {
        available,
        wasSkipped,
        tourStore,
        tourRoute: useTourRoute(),
        translationKey: useTourKey(),
    }
}

export function useProductTourMenuEntry() {
    const {available, wasSkipped, tourStore, tourRoute, translationKey} = useProductTourAvailability()

    const visible = computed(() => available.value && !tourStore.state.tour.menuDismissed)

    return {
        visible,
        blocked: useProductTourEntryBlocked(),
        menuKey: computed(() => (wasSkipped.value ? "menu_resume" : "menu")),
        tourRoute,
        translationKey,
        dismiss: () => tourStore.dismissMenuEntry(),
    }
}

export function useProductTourNudge() {
    const {available, tourStore, tourRoute, translationKey} = useProductTourAvailability()

    const visible = computed(() => available.value && !tourStore.state.tour.blueprintsNudgeDismissed)

    return {
        visible,
        blocked: useProductTourEntryBlocked(),
        tourRoute,
        translationKey,
        dismiss: () => tourStore.dismissBlueprintsNudge(),
    }
}
