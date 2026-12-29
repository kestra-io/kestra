<template>
    <ElTabPane
        ref="pane"
        v-bind="({...filteredProps(), ...paneAttrs} as TabPaneProps)"
    >
        <template v-if="$slots.default" #default>
            <slot />
        </template>
        <template v-if="$slots.label" #label>
            <slot name="label" />
        </template>
    </ElTabPane>
</template>

<script setup lang="ts">
    import {ElTabPane, type TabPaneProps} from "element-plus"
    import {computed, nextTick, onMounted, useAttrs, useTemplateRef, watch, type ComponentPublicInstance, type HTMLAttributes} from "vue"
    import {usePassedProps} from "../../../utils/filteredProps"
    import type {NativeAttributes} from "../../../utils/nativeAttributes"

    defineOptions({inheritAttrs: false})

    const props = defineProps<TabPaneProps & /* @vue-ignore */ Omit<NativeAttributes<HTMLAttributes>, keyof TabPaneProps>>()

    const filteredProps = usePassedProps(props)

    const attrs = useAttrs()
    const pane = useTemplateRef<ComponentPublicInstance>("pane")
    const dataTest = computed(() => attrs["data-test"] as string | undefined)
    const paneAttrs = computed(() => ({...attrs, "data-test": undefined}))

    /**
     * Element Plus renders the clickable tab in the tab list and gives it none of the pane's attributes, so
     * `data-test` would end up on the content panel. A test needs it, and the tab's value, on the element it clicks.
     */
    async function nameTab() {
        await nextTick()
        // A lazy pane that was never opened is a comment node, so start from its parent.
        const tabs = (pane.value?.$el as Node | undefined)?.parentElement?.closest(".kel-tabs")
        const tab = Array.from(tabs?.querySelectorAll("[role='tab']") ?? [])
            .find(element => element.id === `tab-${props.name}` && element.closest(".kel-tabs") === tabs)
        if (dataTest.value) {
            tab?.setAttribute("data-test", dataTest.value)
            // Tabs made in a loop share one data-test, so each also carries its own value.
            tab?.setAttribute("data-value", String(props.name))
        } else {
            tab?.removeAttribute("data-test")
            tab?.removeAttribute("data-value")
        }
    }

    onMounted(() => {
        if (dataTest.value) void nameTab()
    })
    watch([dataTest, () => props.name], nameTab, {flush: "post"})

    defineSlots<{
        default?(): unknown
        label?(): unknown
    }>()
</script>

<style lang="scss">
    @use '../../../assets/styles/el-ns';
    @use 'element-plus/theme-chalk/src/tab-pane';
</style>

<style>
</style>
