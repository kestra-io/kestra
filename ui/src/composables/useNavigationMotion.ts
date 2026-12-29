import {nextTick, watch, type Ref} from "vue"
import {useRouter} from "vue-router"
import {routeFamily} from "../utils/routeFamily"

const timing = {duration: 150, easing: "cubic-bezier(0.2, 0, 0, 1)"}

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
    watch(() => routeFamily(route.value.name), async (current, previous, onCleanup) => {
        if (!previous || !current || !content.value?.animate ||
            window.matchMedia("(prefers-reduced-motion: reduce)").matches) return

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
                position: "absolute", zIndex: "-1", pointerEvents: "none", background: "var(--ks-bg-active)",
                borderRadius: "var(--ks-radius-base)", width: rect.width + "px", height: rect.height + "px",
                left: rect.left - bounds.left + "px", top: rect.top - bounds.top + "px",
            })
            sidebar.prepend(indicator)
            play(indicator, [{transform: `translateY(${oldRect.top - rect.top}px)`}, {transform: "none"}], true)
            play(link, [{backgroundColor: "transparent"}, {backgroundColor: "transparent"}])
        }
    }, {flush: "sync"})
}
