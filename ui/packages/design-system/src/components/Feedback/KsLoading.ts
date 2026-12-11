import {vLoading} from "element-plus"
import type {ElementLoading, LoadingBinding as ElementLoadingValue} from "element-plus/es/components/loading/src/directive"
import type {DirectiveBinding, ObjectDirective} from "vue"

export const LOADING_MASK_DELAY_MS = 300

type LoadingDirective = ObjectDirective<ElementLoading, ElementLoadingValue>
type LoadingElement = ElementLoading
type LoadingBinding = DirectiveBinding<ElementLoadingValue>
type LoadingVNode = Parameters<NonNullable<LoadingDirective["mounted"]>>[2]

interface MaskState {
    binding: LoadingBinding
    vnode: LoadingVNode
    shown: boolean
    timer?: ReturnType<typeof setTimeout>
}

const elementLoading = vLoading as LoadingDirective
const masks = new WeakMap<LoadingElement, MaskState>()

function scheduleMask(el: LoadingElement, state: MaskState) {
    state.timer = setTimeout(() => {
        state.timer = undefined
        if (!state.binding.value) return
        state.shown = true
        elementLoading.mounted?.(el, state.binding, state.vnode, null)
    }, LOADING_MASK_DELAY_MS)
}

export const vKsLoading: LoadingDirective = {
    mounted(el, binding, vnode) {
        const state: MaskState = {binding, vnode, shown: false}
        masks.set(el, state)
        if (binding.value) scheduleMask(el, state)
    },
    updated(el, binding, vnode, prevVNode) {
        const state = masks.get(el)
        if (!state) return
        state.binding = binding
        state.vnode = vnode
        if (state.shown) {
            elementLoading.updated?.(el, binding, vnode, prevVNode)
            state.shown = Boolean(binding.value)
            return
        }
        if (!binding.value) {
            clearTimeout(state.timer)
            state.timer = undefined
        } else if (state.timer === undefined) {
            scheduleMask(el, state)
        }
    },
    unmounted(el, binding, vnode, prevVNode) {
        const state = masks.get(el)
        clearTimeout(state?.timer)
        masks.delete(el)
        elementLoading.unmounted?.(el, binding, vnode, prevVNode)
    },
}
