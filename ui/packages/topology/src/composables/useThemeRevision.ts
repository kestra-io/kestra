import {onBeforeUnmount, onMounted, ref} from "vue"

export function useThemeRevision() {
    const revision = ref(0)
    let observer: MutationObserver | undefined

    onMounted(() => {
        observer = new MutationObserver(() => revision.value++)
        observer.observe(document.documentElement, {attributes: true, attributeFilter: ["class"]})
    })

    onBeforeUnmount(() => observer?.disconnect())

    return revision
}
