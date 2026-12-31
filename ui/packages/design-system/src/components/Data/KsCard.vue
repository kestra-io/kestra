<template>
    <ElCard v-bind="({...filteredProps(), ...$attrs} as CardProps)" :class="{'is-collapsible': collapsible, 'is-collapsed': collapsible && collapsed, 'is-footer-sticky': stickyFooter}" :style="stickyFooter ? {'--ks-card-footer-height': `${footerHeight}px`} : undefined">
        <template v-if="$slots.default" #default>
            <slot />
        </template>
        <template v-if="$slots.header" #header>
            <div v-if="collapsible || $slots.headerActions" class="ks-card-header-row" @click="toggle">
                <div :id="`${id}-title`" class="ks-card-header-title">
                    <slot name="header" />
                </div>
                <div v-if="$slots.headerActions" class="ks-card-header-actions" @click.stop>
                    <slot name="headerActions" />
                </div>
                <KsIconButton
                    v-if="collapsible"
                    :id="`${id}-toggle`"
                    :aria-labelledby="`${id}-toggle ${id}-title`"
                    :ariaLabel="$t(collapsed ? 'expand' : 'collapse')"
                    :aria-expanded="!collapsed"
                    data-test="card-collapse-toggle"
                    @click.stop="toggle"
                >
                    <KsIcon>
                        <ChevronDown v-if="collapsed" />
                        <ChevronUp v-else />
                    </KsIcon>
                </KsIconButton>
            </div>
            <slot v-else name="header" />
        </template>
        <template v-if="$slots.footer" #footer>
            <div v-if="stickyFooter" ref="stickyContent">
                <slot name="footer" />
            </div>
            <slot v-else name="footer" />
        </template>
    </ElCard>
</template>

<script setup lang="ts">
    import type {NativeAttributes} from "../../utils/nativeAttributes"
    import {useId, useTemplateRef, type HTMLAttributes} from "vue"
    import {useElementSize} from "@vueuse/core"
    import {ElCard, type CardProps} from "element-plus"
    import ChevronDown from "vue-material-design-icons/ChevronDown.vue"
    import ChevronUp from "vue-material-design-icons/ChevronUp.vue"

    import KsIcon from "../Basic/KsIcon.vue"
    import KsIconButton from "../Basic/KsIconButton/KsIconButton.vue"
    import {usePassedProps} from "../../utils/filteredProps"

    defineOptions({inheritAttrs: false})

    interface KsCardProps extends CardProps {
        /** Folds the body under the header: the whole header row toggles it, and a chevron button does the same for the keyboard. */
        collapsible?: boolean
        /** Keeps the footer at the bottom of the screen while a taller card scrolls, until the end of the card is reached. */
        stickyFooter?: boolean
    }

    const props = defineProps<KsCardProps & /* @vue-ignore */ Omit<NativeAttributes<HTMLAttributes>, keyof KsCardProps>>()

    const collapsed = defineModel<boolean>("collapsed", {default: false})

    const filteredProps = usePassedProps(props, ["collapsible", "stickyFooter", "collapsed" as keyof typeof props])

    const id = useId()

    const stickyContent = useTemplateRef("stickyContent")
    const {height: footerHeight} = useElementSize(() => stickyContent.value?.parentElement, undefined, {box: "border-box"})

    const toggle = () => {
        if (props.collapsible) collapsed.value = !collapsed.value
    }

    defineSlots<{
        default?(): unknown
        header?(): unknown
        /** Buttons on the right of the header; a click on them does not fold the card. */
        headerActions?(): unknown
        footer?(): unknown
    }>()
</script>

<style lang="scss">
    @use '../../assets/styles/el-ns';
    @use 'element-plus/theme-chalk/src/card';
</style>

<style>
    .kel-card {
        border-radius: var(--kel-border-radius-round);
        --kel-card-border-color: var(--ks-border-default);
        --kel-card-border-radius: var(--kel-border-radius-round);
        --kel-card-padding: 1rem;
        color: var(--ks-text-primary);
        background-color: var(--ks-bg-surface);

        & .kel-card__header {
            padding: var(--ks-card-header-padding, var(--ks-spacing-2) var(--ks-spacing-4));
            font-weight: bold;
        }
        /* The row takes the header's padding, so that a click anywhere on it folds the card. */
        &.is-collapsible > .kel-card__header {
            padding: 0;
        }

        &.is-collapsible > .kel-card__header > .ks-card-header-row {
            padding: var(--ks-card-header-padding, var(--ks-spacing-2) var(--ks-spacing-4));
            cursor: pointer;
        }

        &.is-collapsed > .kel-card__body {
            display: none;
        }

        /* `clip` rounds the corners like `hidden`, without becoming the scroll container the footer would stick to. */
        &.is-footer-sticky {
            overflow: clip;
        }

        /* Whatever `z-index` the content uses, it stays below the footer. */
        &.is-footer-sticky > .kel-card__body {
            isolation: isolate;
        }

        /* Keyboard focus scrolls its target above the footer instead of behind it. */
        &.is-footer-sticky > .kel-card__body :focus-visible {
            scroll-margin-bottom: var(--ks-card-footer-height);
        }

        &.is-footer-sticky > .kel-card__footer {
            position: sticky;
            bottom: 0;
            z-index: var(--ks-z-sticky);
            background: var(--ks-bg-base);
        }
    }

    .ks-card-header-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
        width: 100%;
    }

    .ks-card-header-title {
        display: flex;
        align-items: baseline;
        gap: var(--ks-spacing-2);
        flex: 1;
        min-width: 0;
    }

    .ks-card-header-actions {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-2);
    }
</style>
