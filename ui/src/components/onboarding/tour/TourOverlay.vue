<template>
    <component :is="variant.finale" v-model="showFinale" @restart="restartTour" />

    <div
        v-if="tourStore.isGuidedActive && !showFinale"
        ref="areaEl"
        class="tour-overlay"
        :style="{zIndex: topLayer}"
        aria-live="polite"
    >
        <template v-if="spotlight">
            <div
                v-if="spotlight.scrim && !isMinimized"
                class="tour-scrim"
                :style="spotlight.scrim"
            />
            <div
                v-for="(ring, index) in spotlight.rings"
                :key="index"
                class="tour-ring"
                :style="ring"
            />
        </template>

        <div
            ref="cardEl"
            class="guide-float"
            :class="[isMinimized ? 'guide-pill' : 'guide-card', {'is-dragging': isDragging}]"
            :data-corner="corner"
            data-test="tour-card"
            :style="cardInlineStyle"
            @mousedown="onCardMouseDown"
        >
            <KsButton
                v-if="isMinimized"
                :icon="ArrowExpand"
                :title="$t('expand')"
                data-test="tour-expand"
                @click="toggleMinimized(false)"
            >
                {{ $t(translationKey("step_of"), {current: sceneIndex + 1, total: totalSteps}) }}
            </KsButton>

            <template v-else-if="showIntro">
                <div class="guide-top">
                    <span class="guide-step">{{ $t(translationKey("intro.kicker")) }}</span>
                    <KsButton data-test="tour-overlay-skip-tour" link class="guide-skip" @click="skipTour">
                        {{ $t(translationKey("intro.skip")) }}
                    </KsButton>
                </div>

                <h3 class="guide-title">
                    {{ $t(translationKey("intro.title")) }}
                </h3>
                <div class="guide-body">
                    {{ $t(translationKey("intro.body")) }}
                </div>

                <ul class="guide-plan">
                    <li v-for="group in stepGroups" :key="group.step">
                        {{ $t(translationKey(`steps.${group.step}`)) }}
                    </li>
                </ul>

                <p class="guide-note">
                    {{ $t(translationKey("intro.note")) }}
                </p>

                <div class="guide-actions">
                    <span class="guide-spacer" />
                    <KsButton data-test="tour-overlay-begin-tour" type="primary" @click="beginTour">
                        {{ $t(translationKey("intro.start")) }}
                    </KsButton>
                </div>
            </template>

            <template v-else>
                <div class="guide-top">
                    <span class="guide-step">
                        {{ $t(translationKey("step_of"), {current: sceneIndex + 1, total: totalSteps}) }}
                        <span class="guide-step-name">{{ $t(translationKey(`steps.${scene.step}`)) }}</span>
                    </span>
                    <KsButton link class="guide-skip" data-test="tour-skip" @click="skipTour">
                        {{ $t(translationKey("actions.skip")) }}
                    </KsButton>
                    <KsIconButton
                        :tooltip="$t('collapse')"
                        placement="top"
                        data-test="tour-collapse"
                        @click="toggleMinimized(true)"
                    >
                        <ArrowCollapse />
                    </KsIconButton>
                </div>

                <div class="guide-progress">
                    <span
                        v-for="group in stepGroups"
                        :key="group.step"
                        class="guide-progress-group"
                        :style="{flexGrow: group.scenes.length}"
                    >
                        <span
                            v-for="(id, index) in group.scenes"
                            :key="id"
                            class="guide-progress-tick"
                            :class="{filled: isTickFilled(group.step, index)}"
                        />
                    </span>
                </div>

                <KsTag
                    v-if="scene.milestone && isReady"
                    class="milestone"
                    type="success"
                    :icon="CheckCircle"
                    :label="$t(sceneKey('milestone'))"
                />

                <h3 class="guide-title">
                    {{ $t(sceneKey("title")) }}
                </h3>
                <div class="guide-body">
                    <span v-html="$t(sceneKey('body'))" />
                    <template v-if="sceneTasks.length">
                        <ol class="guide-tasks">
                            <li v-for="task in sceneTasks" :key="task">
                                <i18n-t :keypath="sceneKey(`tasks.${task}`)" tag="span" scope="global">
                                    <template #task><code>{{ task }}</code></template>
                                </i18n-t>
                            </li>
                        </ol>
                        {{ $t(sceneKey("after_tasks")) }}
                    </template>
                </div>

                <p
                    v-if="scene.callout"
                    class="guide-callout"
                    v-html="$t(sceneKey('callout'))"
                />

                <KsAlert
                    data-test="tour-overlay-notify-alert"
                    v-if="error"
                    type="error"
                    :closable="false"
                    class="guide-alert"
                >
                    <template #title>
                        <i18n-t v-if="'key' in error" :keypath="error.key" tag="span" scope="global">
                            <template v-for="(value, name) in error.params" #[name] :key="name">{{ value }}</template>
                            <template #task><code>notify</code></template>
                        </i18n-t>
                        <span v-else>{{ error.message }}</span>
                    </template>
                    <div v-if="error.recovery || error.help" class="guide-alert-actions">
                        <KsButton
                            v-if="error.recovery"
                            size="small"
                            :disabled="isWorking"
                            data-test="tour-error-recovery"
                            @click="recover(error.recovery)"
                        >
                            {{ $t(error.recovery.labelKey) }}
                        </KsButton>
                        <KsLink
                            v-if="error.help"
                            :href="error.help.href"
                            target="_blank"
                            rel="noopener"
                            type="primary"
                            data-test="tour-error-help"
                        >
                            {{ $t(error.help.labelKey) }}
                        </KsLink>
                    </div>
                </KsAlert>

                <KsAlert
                    v-if="notice"
                    type="info"
                    :closable="false"
                    class="guide-alert"
                    data-test="tour-notice"
                    :title="notice"
                />

                <div class="guide-actions">
                    <KsButton data-test="tour-overlay-back" v-if="sceneIndex > 0" :disabled="isBusy" @click="back">
                        {{ $t(translationKey("actions.back")) }}
                    </KsButton>
                    <span class="guide-spacer" />
                    <KsButton
                        data-test="tour-overlay-finish-tour"
                        v-if="scene.offersExit"
                        :disabled="isWorking"
                        @click="finishTour"
                    >
                        {{ $t(translationKey("actions.finish_now")) }}
                    </KsButton>
                    <KsButton
                        type="primary"
                        :loading="isWorking"
                        :disabled="isWorking"
                        data-test="tour-next"
                        @click="next"
                    >
                        {{ nextLabel }}
                    </KsButton>
                </div>
            </template>
        </div>

    </div>
</template>

<script setup lang="ts">
    import {computed, nextTick, onBeforeUnmount, onMounted, ref, watch} from "vue"
    import {useEventListener, useIntervalFn, useResizeObserver} from "@vueuse/core"
    import {cssVar, useTopLayer} from "@kestra-io/design-system"
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import ArrowCollapse from "vue-material-design-icons/ArrowCollapse.vue"
    import ArrowExpand from "vue-material-design-icons/ArrowExpand.vue"
    import CheckCircle from "vue-material-design-icons/CheckCircle.vue"
    import {
        TourSceneError,
        sceneIdsOf,
        sceneIndexOf,
        stepGroupsOf,
        workingLabelKey,
        type TourErrorHelp,
        type TourErrorRecovery,
    } from "./tourScenes"
    import {bestCorner, cornerOrder, cornerRect, coverScore, shiftRect, type Corner} from "./tourPlacement"
    import {scrimClipPath, type Hole} from "./tourScrim"
    import {TourQueryMode} from "./tourVariant"
    import {useTourVariant} from "override/components/onboarding/tour/useTourVariant"
    import {useProductTourStore} from "../../../stores/productTour"
    import {useMiscStore} from "override/stores/misc"
    import {useOnboardingAnalytics, type OnboardingTourEvent} from "../../../composables/useOnboardingAnalytics"
    import {useToast} from "../../../utils/toast"

    const {t, te, tm} = useI18n()
    const route = useRoute()
    const router = useRouter()
    const tourStore = useProductTourStore()
    const topLayer = useTopLayer()
    const miscStore = useMiscStore()

    // Resolved once: remount the overlay if the resolution can change under it.
    const variant = useTourVariant()
    const actions = variant.useActions()
    const scenes = variant.scenes
    const sceneIds = sceneIdsOf(scenes)
    const stepGroups = stepGroupsOf(scenes)
    const totalSteps = scenes.length

    const {trackOnboarding} = useOnboardingAnalytics({sceneIds, guideId: variant.id})
    const toast = useToast()

    const translationKey = (suffix: string) => `${variant.i18nPrefix}.${suffix}`

    const autoStartAllowedByVariant = async () => {
        try {
            return !variant.autoStartEligible || await variant.autoStartEligible()
        } catch {
            return false
        }
    }

    const consumeStartQuery = async ({isLanding = false} = {}) => {
        const mode = route.query.tour
        if (mode !== TourQueryMode.START && mode !== TourQueryMode.RESUME && mode !== TourQueryMode.AUTO) {
            return false
        }
        const query = {...route.query}
        delete query.tour
        await router.replace({name: route.name ?? undefined, params: route.params, query})
        if (mode === TourQueryMode.AUTO) {
            syncTourScope()
            if (!tourStore.canAutoStart || !(await autoStartAllowedByVariant())) {
                return false
            }
        }
        if (mode === TourQueryMode.RESUME) {
            syncTourScope()
            const resumed = tourStore.resumeGuided(variant)
            if (resumed && isLanding) {
                tourStore.setTourState({introSeen: false})
            } else if (resumed && tourStore.state.tour.introSeen) {
                await runScene()
            }
            return resumed
        }
        tourStore.startGuided(variant)
        return true
    }

    const syncTourScope = () => {
        const uuid = miscStore.configs?.uuid
        if (uuid) {
            tourStore.syncScope([uuid, route.params.tenant ?? "", variant.id].join(":"))
        }
    }

    let autoStartChecked = false

    const autoStartOnEntryRoute = async () => {
        if (autoStartChecked || route.name !== variant.autoStartRoute) {
            return false
        }
        syncTourScope()
        if (!tourStore.canAutoStart) {
            return false
        }
        try {
            const isEligible = await (variant.autoStartEligible ? variant.autoStartEligible() : variant.eligible())
            autoStartChecked = true
            if (!isEligible) {
                return false
            }
        } catch {
            return false
        }
        tourStore.startGuided(variant)
        return true
    }

    type TourError = ({key: string; params: Record<string, unknown>} | {message: string}) & {
        recovery?: TourErrorRecovery;
        help?: TourErrorHelp;
    }

    const isBusy = ref(false)
    const isReady = ref(false)
    const error = ref<TourError | null>(null)
    const notice = ref<string | null>(null)
    const showFinale = ref(false)

    const isWorking = computed(() => isBusy.value || !isReady.value || Boolean(miscStore.copilotTurnRunning))

    const sceneIndex = computed(() => sceneIndexOf(scenes, tourStore.state.currentStepId))
    const scene = computed(() => scenes[sceneIndex.value])

    let controller = new AbortController()

    const abortPendingWork = () => {
        controller.abort()
        controller = new AbortController()
        notice.value = null
    }

    const sceneContext = () => {
        const {signal} = controller
        return {
            actions,
            store: tourStore,
            signal,
            onStillRunning: () => {
                if (!signal.aborted) {
                    notice.value = t(translationKey("notices.still_running"))
                }
            },
        }
    }

    const showIntro = computed(
        () => tourStore.isGuidedActive && !tourStore.state.tour.introSeen,
    )

    const isMinimized = computed(
        () => tourStore.state.tour.minimized && !showIntro.value && !error.value,
    )

    const setMinimized = (minimized: boolean) => tourStore.setTourState({minimized})

    // The clicked button is replaced by the other one, which would drop keyboard focus to <body>.
    const toggleMinimized = async (minimized: boolean) => {
        setMinimized(minimized)
        await nextTick()
        cardEl.value
            ?.querySelector<HTMLElement>(`[data-test="${minimized ? "tour-expand" : "tour-collapse"}"]`)
            ?.focus()
    }

    const sceneKey = (suffix: string) => {
        if (scene.value.hasFallbackCopy && isReady.value && !miscStore.copilotPromptReadonly && (suffix === "body" || suffix === "next")) {
            return translationKey(`scenes.${scene.value.id}.fallback.${suffix}`)
        }
        return translationKey(`scenes.${scene.value.id}.${suffix}`)
    }
    const sceneTasks = computed(() => Object.keys(tm(sceneKey("tasks"))))

    const isTickFilled = (step: number, tickIndex: number) => {
        if (step < scene.value.step) {
            return true
        }
        if (step > scene.value.step) {
            return false
        }
        const group = stepGroups.find((candidate) => candidate.step === step)
        return tickIndex <= (group?.scenes.indexOf(scene.value.id) ?? 0)
    }
    const nextLabel = computed(() =>
        isWorking.value
            ? t(workingLabelKey(sceneKey("working"), translationKey("actions.running"), te))
            : t(sceneKey("next")),
    )

    const track = (event: OnboardingTourEvent, additional: Record<string, unknown> = {}) => {
        trackOnboarding({
            event,
            action: scene.value?.id,
            mode: tourStore.state.mode,
            additional: {
                step_group: scene.value?.step,
                step_number: sceneIndex.value + 1,
                step_total: totalSteps,
                ...additional,
            },
        })
    }

    const highlighted = ref<HTMLElement[]>([])
    const HIGHLIGHT_CLASS = "onboarding-v2-highlight-static"
    let highlightTimer: number | null = null
    let highlightAttempts = 0

    const RING_PADDING = 6

    const spotlight = ref<{
        scrim: Record<string, string> | null;
        rings: Record<string, string>[];
    } | null>(null)

    let spotlightFrame: number | null = null
    let lastSpotlightKey = ""
    let activeSelector = ""

    const px = (value: number) => `${value}px`

    const scrimRadius = () => (parseFloat(cssVar("--ks-radius-lg")) || 0)
        * parseFloat(getComputedStyle(document.documentElement).fontSize)

    const dialogOpen = () =>
        Array.from(document.querySelectorAll(".kel-overlay-dialog, .kel-overlay")).some((element) => {
            const rect = element.getBoundingClientRect()
            return rect.width > 0 && rect.height > 0
        })

    const hideSpotlight = () => {
        if (lastSpotlightKey !== "") {
            lastSpotlightKey = ""
            spotlight.value = null
        }
    }

    const trackSpotlight = () => {
        spotlightFrame = window.requestAnimationFrame(trackSpotlight)

        if (dialogOpen()) {
            hideSpotlight()
            return
        }

        const matches = activeSelector
            ? Array.from(document.querySelectorAll<HTMLElement>(activeSelector))
                .map((element) => ({element, rect: element.getBoundingClientRect()}))
                .filter(({rect}) => rect.width > 0 && rect.height > 0)
            : []

        const elements = matches.map((match) => match.element)
        if (elements.length !== highlighted.value.length
            || elements.some((element, index) => element !== highlighted.value[index])) {
            highlighted.value.forEach((element) => element.classList.remove(HIGHLIGHT_CLASS))
            elements.forEach((element) => element.classList.add(HIGHLIGHT_CLASS))
            highlighted.value = elements
        }

        const rects = matches.map((match) => match.rect)

        if (!rects.length) {
            hideSpotlight()
            return
        }

        const hole: Hole = {
            top: Math.max(0, Math.min(...rects.map((rect) => rect.top)) - RING_PADDING),
            left: Math.max(0, Math.min(...rects.map((rect) => rect.left)) - RING_PADDING),
            bottom: Math.min(window.innerHeight, Math.max(...rects.map((rect) => rect.bottom)) + RING_PADDING),
            right: Math.min(window.innerWidth, Math.max(...rects.map((rect) => rect.right)) + RING_PADDING),
        }

        const key = [hole.top, hole.left, hole.bottom, hole.right, rects.length, window.innerWidth, window.innerHeight].map(Math.round).join(":")
        if (key === lastSpotlightKey) {
            return
        }
        lastSpotlightKey = key

        spotlight.value = {
            // A ranked selector matches nested elements, so the scrim keeps one union hole:
            // overlapping holes cancel each other out and re-dim what the step points at.
            scrim: scene.value?.dim === false ? null : {clipPath: scrimClipPath(hole, scrimRadius(), {width: window.innerWidth, height: window.innerHeight})},
            rings: rects.map((rect) => ({
                top: px(rect.top - RING_PADDING),
                left: px(rect.left - RING_PADDING),
                width: px(rect.width + RING_PADDING * 2),
                height: px(rect.height + RING_PADDING * 2),
            })),
        }
    }

    const clearHighlight = () => {
        if (highlightTimer !== null) {
            window.clearTimeout(highlightTimer)
            highlightTimer = null
        }
        if (spotlightFrame !== null) {
            window.cancelAnimationFrame(spotlightFrame)
            spotlightFrame = null
        }
        lastSpotlightKey = ""
        activeSelector = ""
        spotlight.value = null
        highlighted.value.forEach((element) => element.classList.remove(HIGHLIGHT_CLASS))
        highlighted.value = []
    }

    const findTargets = (selector: string) => {
        const candidates = selector.split(",").map((value) => value.trim()).filter(Boolean)
        for (const [index, candidate] of candidates.entries()) {
            const visible = Array.from(document.querySelectorAll<HTMLElement>(candidate))
                .filter((target) => {
                    const style = window.getComputedStyle(target)
                    if (style.display === "none" || style.visibility === "hidden") {
                        return false
                    }
                    const rect = target.getBoundingClientRect()
                    return rect.width > 0 && rect.height > 0
                })
            if (visible.length) {
                return {elements: visible, rank: index, candidate}
            }
        }
        return {elements: [] as HTMLElement[], rank: -1, candidate: ""}
    }

    const applyHighlight = () => {
        clearHighlight()
        const selector = scene.value?.targetSelector
        if (!selector || !tourStore.isGuidedActive) {
            return
        }
        const {elements: targets, rank, candidate} = findTargets(selector)
        const keepLooking = rank !== 0 && highlightAttempts < 25
        if (keepLooking) {
            highlightAttempts += 1
            highlightTimer = window.setTimeout(applyHighlight, 150)
        } else {
            highlightAttempts = 0
        }
        if (!targets.length) {
            return
        }
        highlighted.value = targets
        activeSelector = candidate
        targets.forEach((target) => target.classList.add(HIGHLIGHT_CLASS))

        const rect = targets[0].getBoundingClientRect()
        if (rect.top < 0 || rect.bottom > window.innerHeight) {
            targets[0].scrollIntoView({block: "center", behavior: "smooth"})
        }

        trackSpotlight()
    }

    // Keep in sync with the `cursor: text` rule listing the same selectors in the style block.
    const SELECTABLE_TEXT = ".guide-title, .guide-body, .guide-plan, .guide-alert, .guide-callout, .milestone, code"

    const areaEl = ref<HTMLElement | null>(null)
    const cardEl = ref<HTMLElement | null>(null)
    const corner = ref<Corner>(cornerOrder()[0])
    const dragOffset = ref({x: 0, y: 0})
    const cardInlineStyle = computed(() => ({
        transform: `translate(${dragOffset.value.x}px, ${dragOffset.value.y}px)`,
    }))

    let stopDrag: (() => void) | null = null
    const isDragging = ref(false)
    let placedKey: string | null = null
    let draggedKey: string | null = null

    const placementKey = () => (showIntro.value ? "intro" : scene.value?.id ?? "")

    const visibleRects = (elements: Iterable<Element>) =>
        Array.from(elements, (element) => element.getBoundingClientRect())
            .filter((rect) => rect.width > 0 && rect.height > 0)

    const placeCard = () => {
        const card = cardEl.value?.getBoundingClientRect()
        const area = areaEl.value?.getBoundingClientRect()
        const placed = showIntro.value ? undefined : scene.value
        const key = placementKey()
        if (!card || !area || !isReady.value || isDragging.value || draggedKey === key || dialogOpen()) {
            return
        }
        const targets = visibleRects(highlighted.value)
        const avoid = visibleRects(placed?.avoid ? document.querySelectorAll(placed.avoid) : [])
        const best = bestCorner(card, area, targets, avoid, cornerOrder(placed?.placement))
        const {x, y} = dragOffset.value
        const isDragged = x !== 0 || y !== 0
        const current = shiftRect(cornerRect(corner.value, card, area), dragOffset.value)
        const staysPut = (placedKey === key || isDragged)
            && coverScore(current, targets, avoid) <= best.score
        placedKey = key
        if (staysPut) {
            return
        }
        corner.value = best.corner
        dragOffset.value = {x: 0, y: 0}
    }

    const DRAG_MARGIN = 20

    const clampDragOffset = () => {
        const rect = cardEl.value?.getBoundingClientRect()
        const {x, y} = dragOffset.value
        if (!rect || (x === 0 && y === 0)) {
            return
        }
        const anchorLeft = rect.left - x
        const anchorTop = rect.top - y
        const clampedX = Math.max(DRAG_MARGIN - anchorLeft, Math.min(x, window.innerWidth - rect.width - DRAG_MARGIN - anchorLeft))
        const clampedY = Math.max(DRAG_MARGIN - anchorTop, Math.min(y, window.innerHeight - rect.height - DRAG_MARGIN - anchorTop))
        if (clampedX !== x || clampedY !== y) {
            dragOffset.value = {x: clampedX, y: clampedY}
        }
    }

    const onCardMouseDown = (event: MouseEvent) => {
        if (event.button !== 0) {
            return
        }
        const target = event.target as HTMLElement | null
        if (target?.closest("button, a, input, textarea, select, [role='button']")) {
            return
        }
        if (target?.closest(SELECTABLE_TEXT)) {
            return
        }
        event.preventDefault()
        const start = {x: event.clientX, y: event.clientY}
        const startOffset = {...dragOffset.value}
        const startRect = cardEl.value?.getBoundingClientRect()
        const margin = DRAG_MARGIN

        const onMouseMove = (moveEvent: MouseEvent) => {
            if (!startRect) {
                return
            }
            const proposedLeft = startRect.left + (moveEvent.clientX - start.x)
            const proposedTop = startRect.top + (moveEvent.clientY - start.y)
            const clampedLeft = Math.max(margin, Math.min(proposedLeft, window.innerWidth - startRect.width - margin))
            const clampedTop = Math.max(margin, Math.min(proposedTop, window.innerHeight - startRect.height - margin))
            isDragging.value = true
            draggedKey = placementKey()
            dragOffset.value = {
                x: startOffset.x + (clampedLeft - startRect.left),
                y: startOffset.y + (clampedTop - startRect.top),
            }
        }

        const onMouseUp = () => {
            window.removeEventListener("mousemove", onMouseMove)
            window.removeEventListener("mouseup", onMouseUp)
            stopDrag = null
            isDragging.value = false
        }
        stopDrag = onMouseUp

        window.addEventListener("mousemove", onMouseMove)
        window.addEventListener("mouseup", onMouseUp)
    }

    const CONFETTI_TOKENS = [
        "--ks-btn-primary-bg-default",
        "--ks-status-success",
        "--ks-status-info",
        "--ks-status-warning",
        "--ks-status-error",
        "--ks-btn-primary-bg-hover",
    ]

    const confettiBurst = (count = 90) => {
        if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
            return
        }
        for (let index = 0; index < count; index++) {
            const piece = document.createElement("span")
            piece.className = "tour-confetti-piece"
            piece.style.left = `${20 + Math.random() * 60}vw`
            piece.style.background = `var(${CONFETTI_TOKENS[index % CONFETTI_TOKENS.length]})`
            piece.style.zIndex = String(topLayer.value + 1)
            piece.style.animationDelay = `${Math.random() * 0.3}s`
            piece.style.animationDuration = `${1.6 + Math.random() * 1.2}s`
            document.body.appendChild(piece)
            window.setTimeout(() => piece.remove(), 3200)
        }
    }

    const describeError = (e: unknown): TourError => {
        if (e instanceof TourSceneError) {
            const {recovery, help} = e.options
            return {key: e.key, params: e.params, recovery, help}
        }
        return {message: (e as {message?: string} | null)?.message ?? String(e)}
    }

    const showError = (e: unknown) => {
        error.value = describeError(e)
        if (e instanceof TourSceneError && e.options.event) {
            track(e.options.event)
        }
    }

    const runScene = async () => {
        isReady.value = false
        error.value = null
        clearHighlight()
        try {
            await scene.value?.enter?.(sceneContext())
            isReady.value = true
            applyHighlight()
            startPolling()
            if (scene.value?.confetti) {
                confettiBurst()
            }
        } catch (e) {
            showError(e)
            isReady.value = true
            startPolling()
        }
    }

    const goTo = async (index: number) => {
        const id = sceneIds[index]
        if (!id) {
            return
        }
        tourStore.setStep(id)
        setMinimized(false)
        await runScene()
    }

    const next = async () => {
        if (isBusy.value || !isReady.value) {
            return
        }
        isBusy.value = true
        error.value = null
        track("tour_continued")
        const {signal} = controller
        try {
            await scene.value?.action?.(sceneContext())
            if (signal.aborted) {
                return
            }
            if (sceneIndex.value + 1 < scenes.length) {
                await goTo(sceneIndex.value + 1)
            } else {
                finishTour()
            }
        } catch (e) {
            if (!signal.aborted) {
                showError(e)
            }
        } finally {
            isBusy.value = false
            notice.value = null
        }
    }

    const recover = async (recovery: TourErrorRecovery) => {
        if (isWorking.value) {
            return
        }
        if (recovery.event) {
            track(recovery.event)
        }
        await recovery.run({store: tourStore})
        await next()
    }

    const back = async () => {
        if (isBusy.value || sceneIndex.value === 0) {
            return
        }
        track("tour_continued", {direction: "back"})
        isBusy.value = true
        try {
            await goTo(sceneIndex.value - 1)
        } finally {
            isBusy.value = false
        }
    }

    const beginTour = async () => {
        tourStore.setTourState({introSeen: true})
        track("tour_started")
        await runScene()
    }

    const skipTour = () => {
        track("tour_closed")
        abortPendingWork()
        clearHighlight()
        stopPolling()
        variant.cleanup?.(actions)
        tourStore.skip()
        toast.success(t(translationKey("actions.skipped_hint")), t(translationKey("menu")))
    }

    const finishTour = () => {
        track("tour_completed")
        abortPendingWork()
        clearHighlight()
        stopPolling()
        variant.cleanup?.(actions)
        tourStore.complete()
        showFinale.value = true
    }

    const restartTour = async () => {
        showFinale.value = false
        tourStore.startGuided(variant)
        tourStore.setTourState({introSeen: true})
        track("tour_started", {restarted: true})
        await runScene()
    }

    watch(() => scene.value?.id, () => applyHighlight())

    useIntervalFn(placeCard, 200)

    useResizeObserver(cardEl, clampDragOffset)
    useEventListener(window, "resize", clampDragOffset)

    watch(showIntro, (visible) => {
        if (visible) {
            track("tour_offered")
        }
    })

    const followUserStep = async () => {
        if (isBusy.value || showIntro.value || !tourStore.isGuidedActive) {
            return
        }
        const current = scene.value
        if (!current?.completedByUser?.({actions, store: tourStore, route})) {
            return
        }
        if (current.verify) {
            isBusy.value = true
            error.value = null
            const {signal} = controller
            const verifiedId = route.params.id
            let isVerified = true
            try {
                await current.verify({...sceneContext(), route})
            } catch (e) {
                isVerified = false
                if (!signal.aborted) {
                    showError(e)
                }
            } finally {
                isBusy.value = false
                notice.value = null
            }
            if (!isVerified) {
                if (!signal.aborted && route.params.id !== verifiedId) {
                    await followUserStep()
                }
                return
            }
        }
        track("tour_continued", {done_by: "user"})
        await goTo(sceneIndex.value + 1)
    }

    watch(
        [() => route.fullPath, () => tourStore.state.tour, () => tourStore.state.data],
        () => void followUserStep(),
        {deep: true},
    )

    watch(
        () => miscStore.copilotTurnResult,
        (result) => {
            if (!result || !miscStore.copilotPromptReadonly || isBusy.value || showIntro.value || !tourStore.isGuidedActive) {
                return
            }
            void next()
        },
    )

    let pollTimer: number | null = null

    const stopPolling = () => {
        if (pollTimer !== null) {
            window.clearInterval(pollTimer)
            pollTimer = null
        }
    }

    const startPolling = () => {
        stopPolling()
        const poll = scene.value?.poll
        if (!poll || !tourStore.isGuidedActive) {
            return
        }
        pollTimer = window.setInterval(() => {
            if (isBusy.value || showIntro.value) {
                return
            }
            void poll(sceneContext())
        }, 2500)
    }

    watch(() => tourStore.isGuidedActive, (active) => (active ? startPolling() : stopPolling()))

    watch(() => route.query.tour, () => void consumeStartQuery())

    watch(() => route.name, () => void autoStartOnEntryRoute())

    watch(
        () => [miscStore.configs?.uuid, route.params.tenant],
        () => syncTourScope(),
        {immediate: true},
    )

    onMounted(async () => {
        const started = (await consumeStartQuery({isLanding: true})) || (await autoStartOnEntryRoute())
        if (!started && tourStore.isGuidedActive && tourStore.state.tour.introSeen) {
            await runScene()
        }
    })

    onBeforeUnmount(() => {
        abortPendingWork()
        clearHighlight()
        stopPolling()
        stopDrag?.()
    })
</script>

<style scoped>
    .tour-overlay {
        --guide-width: min(460px, calc(100vw - var(--ks-spacing-16)));
        position: fixed;
        inset: calc(var(--top-navbar-height) + var(--ks-spacing-4))
            var(--ks-spacing-8)
            var(--ks-spacing-8)
            min(calc(var(--menu-width) + var(--ks-spacing-4)), calc(100vw - var(--ks-spacing-8) - var(--guide-width)));
        pointer-events: none;
    }

    .guide-float {
        --guide-x: 0%;
        --guide-y: 0%;
        position: absolute;
        top: var(--guide-y);
        left: var(--guide-x);
        translate: calc(-1 * var(--guide-x)) calc(-1 * var(--guide-y));
        transition-property: top, left, translate, transform;
        transition-duration: var(--ks-duration-slow);
        transition-timing-function: var(--ks-ease-standard);
        pointer-events: auto;
    }

    .guide-float[data-corner^="bottom"] {
        --guide-y: 100%;
    }

    .guide-float[data-corner$="right"] {
        --guide-x: 100%;
    }

    .guide-float.is-dragging {
        transition: none;
    }

    @media (prefers-reduced-motion: reduce) {
        .guide-float {
            transition: none;
        }
    }

    .guide-pill {
        filter: drop-shadow(var(--ks-shadow-base));
    }

    .guide-card {
        width: var(--guide-width);
        max-height: 100%;
        overflow-y: auto;
        background: var(--ks-bg-surface);
        border: var(--ks-border-width-thin) solid var(--ks-border-default);
        border-top: var(--ks-border-width-thick) solid var(--ks-btn-primary-bg-default);
        box-shadow: var(--ks-shadow-lg);
        border-radius: var(--ks-radius-base);
        padding: var(--ks-spacing-4);
        cursor: move;
        user-select: none;
    }

    /* Same list as SELECTABLE_TEXT in the script above. */
    .guide-title,
    .guide-body,
    .guide-plan,
    .guide-alert,
    .guide-callout,
    .milestone {
        cursor: text;
        user-select: text;
    }

    .guide-top {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        user-select: none;
    }

    .guide-step {
        display: flex;
        align-items: baseline;
        gap: var(--ks-spacing-2);
        font-size: var(--ks-font-size-xs);
        font-weight: var(--ks-font-weight-semibold);
        letter-spacing: 0.06em;
        text-transform: uppercase;
        color: var(--ks-text-secondary);
    }

    .guide-step-name {
        color: var(--ks-text-primary);
        letter-spacing: 0.02em;
        text-transform: none;
    }

    .guide-note {
        margin: var(--ks-spacing-3) 0 var(--ks-spacing-4);
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-xs);
    }

    .guide-plan {
        margin: var(--ks-spacing-3) 0 0;
        padding-left: var(--ks-spacing-5);
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-sm);
        line-height: var(--ks-line-height-loose);
    }

    .guide-tasks {
        margin: var(--ks-spacing-1) 0;
        padding-left: var(--ks-spacing-5);
    }

    .guide-progress {
        display: flex;
        gap: var(--ks-spacing-1);
        margin-top: var(--ks-spacing-2);
    }

    .guide-progress-group {
        display: flex;
        flex: 1;
        gap: var(--ks-spacing-px);
    }

    .guide-progress-tick {
        flex: 1;
        height: 3px;
        border-radius: var(--ks-radius-xs);
        background: var(--ks-border-default);
        transition: background var(--ks-duration-base) var(--ks-ease-standard);

        &.filled {
            background: var(--ks-btn-primary-bg-default);
        }
    }

    .guide-skip {
        margin-left: auto;
    }

    .milestone {
        margin-top: var(--ks-spacing-3);
    }

    .guide-title {
        margin: var(--ks-spacing-3) 0 var(--ks-spacing-1);
        font-size: var(--ks-font-size-lg);
    }

    .guide-body {
        margin-bottom: var(--ks-spacing-3);
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-sm);
        line-height: var(--ks-line-height-base);
    }

    .guide-alert {
        margin-bottom: var(--ks-spacing-3);
    }

    .guide-alert-actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-3);
        margin-top: var(--ks-spacing-2);
    }

    .guide-callout {
        margin: 0 0 var(--ks-spacing-3);
        padding: var(--ks-spacing-2) var(--ks-spacing-3);
        border-left: var(--ks-border-width-thick) solid var(--ks-btn-primary-bg-default);
        border-radius: var(--ks-radius-sm);
        background: color-mix(in srgb, var(--ks-btn-primary-bg-default) 12%, transparent);
        color: var(--ks-text-primary);
        font-size: var(--ks-font-size-sm);
        line-height: var(--ks-line-height-base);
        cursor: text;
        user-select: text;
    }

    .guide-actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }

    .guide-spacer {
        flex: 1;
    }

    :global(.onboarding-v2-highlight-static) {
        --onboarding-static-color: var(--ks-btn-primary-bg-default);
        border-radius: var(--ks-radius-lg);
        box-shadow: 0 0 0 1px color-mix(in srgb, var(--onboarding-static-color) 45%, transparent);
        transition: box-shadow var(--ks-duration-base) var(--ks-ease-standard);
    }

    :global(html.dark .onboarding-v2-highlight-static) {
        --onboarding-static-color: color-mix(in srgb, var(--ks-btn-primary-bg-default) 70%, var(--ks-white) 30%);
    }

    /* Position is set every frame; a transition would make the ring trail behind its target. */
    .tour-scrim {
        position: fixed;
        inset: 0;
        background: var(--ks-bg-scrim);
        pointer-events: none;
    }

    .tour-ring {
        --tour-ring-color: color-mix(in srgb, var(--ks-btn-primary-bg-default) 75%, var(--ks-white) 25%);
        position: fixed;
        border: var(--ks-border-width-base) solid var(--tour-ring-color);
        border-radius: var(--ks-radius-lg);
        pointer-events: none;
        animation: tourRingPulse 1.5s var(--ks-ease-out) 3 forwards;
    }

    @keyframes tourRingPulse {
        0% {
            box-shadow:
                0 0 0 0 color-mix(in srgb, var(--tour-ring-color) 55%, transparent),
                0 0 24px 6px color-mix(in srgb, var(--tour-ring-color) 45%, transparent);
        }
        70% {
            box-shadow:
                0 0 0 12px color-mix(in srgb, var(--tour-ring-color) 0%, transparent),
                0 0 34px 12px color-mix(in srgb, var(--tour-ring-color) 30%, transparent);
        }
        100% {
            box-shadow:
                0 0 0 0 color-mix(in srgb, var(--tour-ring-color) 0%, transparent),
                0 0 26px 8px color-mix(in srgb, var(--tour-ring-color) 32%, transparent);
        }
    }

    @media (prefers-reduced-motion: reduce) {
        .tour-ring {
            animation: none;
            box-shadow: 0 0 24px 6px color-mix(in srgb, var(--tour-ring-color) 32%, transparent);
        }
    }

    :global(.tour-confetti-piece) {
        position: fixed;
        top: -12px;
        width: 8px;
        height: 14px;
        border-radius: 2px;
        pointer-events: none;
        animation-name: tourConfettiFall;
        animation-timing-function: linear;
        animation-fill-mode: forwards;
    }

    @keyframes tourConfettiFall {
        to {
            transform: translateY(105vh) rotate(540deg);
            opacity: 0;
        }
    }
</style>