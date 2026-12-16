<template>
    <KsDropdownItem
        v-if="asItem"
        :icon="icon"
        :disabled="disabled"
        :divided="divided"
        :danger="danger"
        v-bind="$attrs"
        @click="onClick"
    >
        <RouterLink
            data-test="nav-bar-action-link"
            v-if="props.to"
            class="nav-bar-action-link"
            :to="props.to"
            @auxclick="closeDropdown?.()"
            @contextmenu="closeDropdown?.()"
        >
            <slot>{{ label }}</slot>
        </RouterLink>
        <a
            data-test="nav-bar-action-link"
            v-else-if="props.href"
            class="nav-bar-action-link"
            :href="props.href"
            :download="props.download"
            @auxclick="closeDropdown?.()"
            @contextmenu="closeDropdown?.()"
        >
            <slot>{{ label }}</slot>
        </a>
        <slot v-else>{{ label }}</slot>
    </KsDropdownItem>
    <KsButton
        v-else
        :type="type ?? 'default'"
        :icon="icon"
        :disabled="disabled"
        v-bind="{...$attrs, ...linkAttrs}"
        :tag="tag"
        :to="props.to"
        :square="iconOnly"
        :aria-label="iconOnly ? label : undefined"
        @click="onClick"
    >
        <template v-if="!iconOnly" #default>
            <slot>{{ label }}</slot>
        </template>
    </KsButton>
</template>

<script setup lang="ts">
    import {computed, inject, type Component, type HTMLAttributes} from "vue"
    import type {KsButtonProps, NativeAttributes} from "@kestra-io/design-system"
    import {useIsMobile} from "../../composables/useIsMobile"
    import {useRouter, type RouteLocationRaw, RouterLink} from "vue-router"
    import {asItemKey, closeDropdownKey} from "./navBarActionsContext"

    defineOptions({inheritAttrs: false})

    interface NavBarActionProps {
        icon?: Component;
        type?: "default" | "primary" | "success" | "warning" | "info" | "danger" | "text" | "";
        label?: string;
        to?: RouteLocationRaw;
        href?: string;
        download?: string;
        disabled?: boolean;
        divided?: boolean;
        danger?: boolean;
    }

    const props = defineProps<NavBarActionProps & /* @vue-ignore */ Omit<Pick<KsButtonProps, "loading" | "tooltip" | "highlight"> & NativeAttributes<HTMLAttributes>, keyof NavBarActionProps>>()

    const emit = defineEmits<{(e: "click"): void}>()

    const asItem = inject(asItemKey, false)
    const closeDropdown = inject(closeDropdownKey, undefined)

    const router = useRouter()
    const isMobile = useIsMobile()

    const iconOnly = computed(() => isMobile.value && !!props.icon && !!props.label)

    const tag = computed(() => props.to ? RouterLink : props.href ? "a" : "button")

    // An `href: undefined` falling through onto RouterLink overrides the href it computes itself.
    const linkAttrs = computed(() => props.to || !props.href ? {} : {href: props.href, download: props.download})

    // Mirrors vue-router's guardEvent: the clicks RouterLink handles come back preventDefault-ed,
    // and it leaves a modifier click alone so the browser can open its new tab.
    const isLinkOwnedClick = (event?: MouseEvent) =>
        !!event && (event.defaultPrevented || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0)

    const onClick = (event?: MouseEvent) => {
        if (props.to && !isLinkOwnedClick(event)) {
            router.push(props.to)
        }
        closeDropdown?.()
        emit("click")
    }
</script>

<style scoped>
    /* The link fills the dropdown row so a modifier click anywhere on it reaches the anchor. */
    .nav-bar-action-link {
        flex: 1;
    }
</style>
