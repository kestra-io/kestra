import {nextTick, watch, type Ref} from "vue"
import {useRouter, type RouteParams} from "vue-router"
import {routeFamily} from "../utils/routeFamily"

const timing = {duration: 150, easing: "cubic-bezier(0.2, 0, 0, 1)"}

function flowLabel(page: string, detail: RouteParams) {
    if (page === "flows/update") return document.querySelector<HTMLElement>("[data-flow-title]")
    return Array.from(document.querySelectorAll<HTMLElement>("main [data-flow-id]")).find(link =>
        link.dataset.flowId === detail.id && link.dataset.flowNamespace === detail.namespace,
    )
}

function visibleRect(element?: HTMLElement | null) {
    const rect = element?.getBoundingClientRect()
    if (!rect?.width || !rect.height || rect.bottom <= 0 || rect.top >= window.innerHeight) return
    return rect
}

function activeLink() {
    return document.querySelector<HTMLElement>("#side-menu:not(.is-collapsed):not(.is-overlay) .ks-sidebar-item.is-active")
}

export function useNavigationMotion(content: Readonly<Ref<HTMLElement | null>>) {
    const router = useRouter()
    const route = router.currentRoute
    watch([
        () => routeFamily(route.value.name),
        () => route.value.params.id,
        () => route.value.params.namespace,
        () => route.value.params.tenant,
    ] as const, async ([current], [previous, id, namespace], onCleanup) => {
        if (!previous || !current || previous === current || !content.value?.animate ||
            window.matchMedia("(prefers-reduced-motion: reduce)").matches) return

        const detail = previous === "flows/list" && current === "flows/update" ? route.value.params
            : previous === "flows/update" && current === "flows/list" ? {id, namespace} : undefined
        const origin = detail && visibleRect(flowLabel(previous, detail))
        const oldLink = activeLink()
        const oldRect = visibleRect(oldLink)
        const animations = new Set<Animation>()
        function play(element: HTMLElement, keyframes: Keyframe[], layer = false) {
            const animation = element.animate(keyframes, timing)
            animations.add(animation)
            animation.onfinish = () => {
                if (layer) element.remove()
                animations.delete(animation)
            }
            if (layer) animation.oncancel = () => element.remove()
        }
        let cancelled = false
        onCleanup(() => {
            cancelled = true
            animations.forEach(animation => animation.cancel())
        })

        await nextTick()
        if (cancelled || !content.value) return

        play(content.value, [{opacity: 0.55}, {opacity: 1}])

        const link = activeLink()
        const sidebar = link?.closest<HTMLElement>("#side-menu")
        const rect = visibleRect(link)
        if (sidebar && link && link !== oldLink && oldRect && rect) {
            const bounds = sidebar.getBoundingClientRect()
            const indicator = document.createElement("div")
            Object.assign(indicator.style, {
                position: "absolute", pointerEvents: "none", background: "var(--ks-bg-active)",
                borderRadius: "var(--ks-radius-base)", width: rect.width + "px", height: rect.height + "px",
                left: rect.left - bounds.left + "px", top: rect.top - bounds.top + "px",
            })
            sidebar.prepend(indicator)
            play(indicator, [{transform: `translateY(${oldRect.top - rect.top}px)`}, {transform: "none"}], true)
            play(link, [{backgroundColor: "transparent"}, {backgroundColor: "transparent"}])
        }

        if (!detail || !origin) return
        const deadline = performance.now() + 100
        let target = flowLabel(current, detail)
        while (!visibleRect(target) && performance.now() < deadline) {
            await new Promise<number>(resolve => requestAnimationFrame(resolve))
            if (cancelled) return
            target = flowLabel(current, detail)
        }
        const end = visibleRect(target)
        if (!target || !end || target.getClientRects().length > 1) return

        const style = getComputedStyle(target)
        const label = document.createElement("span")
        label.textContent = String(detail.id)
        label.setAttribute("aria-hidden", "true")
        Object.assign(label.style, {
            position: "fixed", pointerEvents: "none", zIndex: "var(--ks-z-top)",
            font: style.font, color: style.color, whiteSpace: "nowrap", transformOrigin: "left center",
            left: end.left + "px", top: end.top + "px", lineHeight: end.height + "px",
        })
        document.body.append(label)
        play(label, [
            {transform: `translate(${origin.left - end.left}px, ${origin.top - end.top}px) scale(${origin.width / end.width})`},
            {transform: "none"},
        ], true)
        play(target, [{opacity: 0}, {opacity: 0}])
    }, {flush: "sync"})
}
