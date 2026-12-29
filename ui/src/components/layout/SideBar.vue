<template>
    <KsSideBar id="side-menu" v-bind="$attrs" :class="{'is-collapsed': collapsed, 'is-overlay': isOverlay}" :inert="isOverlay && collapsed ? true : undefined" @contextmenu="onContextMenu">
        <template #header>
            <KsIconButton
                data-test="side-bar-collapse"
                class="header-toggle"
                :aria-label="$t('toggle menu')"
                @click="onCollapse(true)"
            >
                <DockLeft />
            </KsIconButton>
            <div
                ref="dragHandle"
                class="menu-drag-handle"
                :class="{'is-swiping': isSwiping}"
                aria-hidden="true"
            />
        </template>

        <KsSideBarSection
            v-if="bookmarksStore.pages?.length"
            :title="$t('favourites')"
            :value="FAVOURITES_SECTION_ID"
            collapsible
            :collapsed="getCollapsedById(FAVOURITES_SECTION_ID, false)"
            @update:collapsed="(value: boolean) => layoutStore.setMenuSectionCollapsed(FAVOURITES_SECTION_ID, value)"
        >
            <BookmarkLinkList :pages="bookmarksStore.pages" />
        </KsSideBarSection>

        <template v-for="(section, sIdx) in menu" :key="section.id ?? `s-${sIdx}`">
            <div v-if="!section.child" class="top-level-link">
                <MenuLink
                    :item="section"
                    :active="isItemActive(section)"
                />
            </div>
            <KsSideBarSection
                v-else-if="getDisplayedItems(section).length > 0"
                :title="section.title"
                :value="menuSectionId(section)"
                collapsible
                :collapsed="getSectionCollapsed(section)"
                @update:collapsed="(value: boolean) => onSectionCollapseChange(section, value)"
            >
                <template v-if="getSectionCollapsed(section) && sectionHasNewChild(section)" #suffix>
                    <KsNewBadge>{{ $t("new") }}</KsNewBadge>
                </template>
                <MenuLink
                    v-for="item in getDisplayedItems(section)"
                    :key="item.id"
                    :item="item"
                    :active="isItemActive(item)"
                    :isNew="isItemNew(item)"
                />
            </KsSideBarSection>
        </template>

        <template #footer>
            <slot name="footer" />
        </template>
    </KsSideBar>

    <div
        v-if="isOverlay && !collapsed"
        class="sidebar-scrim"
        data-test="sidebar-scrim"
        aria-hidden="true"
        @click="onCollapse(true)"
    />

    <SidebarCustomizeModal v-if="customizeModalLoaded" v-model="showCustomizeModal" :menu="menu" />

    <Teleport to="body">
        <div
            v-if="contextMenu.visible"
            class="sidebar-context-menu"
            role="menu"
            :style="{left: `${contextMenu.x}px`, top: `${contextMenu.y}px`}"
        >
            <button data-test="side-bar-open-customize-from-context-menu" ref="contextMenuItem" type="button" role="menuitem" class="sidebar-context-menu__item" @click="openCustomizeFromContextMenu">
                <SquareEditOutline :size="16" />
                {{ $t("customize sidebar") }}
            </button>
        </div>
    </Teleport>
</template>

<script setup lang="ts">
    import {computed, h, ref, defineAsyncComponent, defineComponent, onUnmounted, nextTick, watch} from "vue"

    defineOptions({inheritAttrs: false})
    import type {PropType} from "vue"
    import {useRoute, RouterLink} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {onKeyStroke, usePointerSwipe} from "@vueuse/core"
    import {useIsMobile} from "../../composables/useIsMobile"
    import {KsSideBar, KsSideBarSection, KsSideBarItem, KsIconButton, KsBadge, KsNewBadge} from "@kestra-io/design-system"
    import DockLeft from "vue-material-design-icons/DockLeft.vue"
    import SquareEditOutline from "vue-material-design-icons/SquareEditOutline.vue"

    import BookmarkLinkList from "./BookmarkLinkList.vue"
    import {useBookmarksStore} from "../../stores/bookmarks"
    import {useLayoutStore} from "../../stores/layout"
    import {useFeatureSpotlightStore} from "../../stores/featureSpotlight"
    import {
        menuSectionId,
        resolveSectionItemIds,
        pickItemsByIds,
        isMenuItemVisible,
    } from "../../utils/menuCustomization"
    import type {MenuItem} from "override/components/useLeftMenu"

    const props = withDefaults(defineProps<{
        menu: MenuItem[],
        showLink?: boolean,
        logoTo?: object,
        collapsed?: boolean,
    }>(), {
        showLink: true,
        logoTo: () => ({name: "ai"}),
        collapsed: false,
    })

    const emit = defineEmits<{
        (e: "menu-collapse", folded: boolean): void
    }>()

    const $route = useRoute()
    const {t} = useI18n({useScope: "global"})
    const layoutStore = useLayoutStore()
    const bookmarksStore = useBookmarksStore()
    const featureSpotlightStore = useFeatureSpotlightStore()
    const SidebarCustomizeModal = defineAsyncComponent(() => import("./SidebarCustomizeModal.vue"))
    const showCustomizeModal = ref(false)
    const customizeModalLoaded = ref(false)
    const contextMenu = ref<{visible: boolean; x: number; y: number}>({visible: false, x: 0, y: 0})
    const contextMenuItem = ref<HTMLButtonElement | null>(null)

    const CONTEXT_MENU_WIDTH = 200
    const CONTEXT_MENU_HEIGHT = 60

    function onContextMenu(event: MouseEvent) {
        if (!props.menu.some((section) => section.child?.length) || (event.target as HTMLElement).closest("a[href]")) {
            // contextmenu doesn't trigger the click listener that closes our menu, so close it explicitly here.
            hideContextMenu()
            return
        }
        event.preventDefault()
        const x = Math.max(0, Math.min(event.clientX, window.innerWidth - CONTEXT_MENU_WIDTH))
        const y = Math.max(0, Math.min(event.clientY, window.innerHeight - CONTEXT_MENU_HEIGHT))
        contextMenu.value = {visible: true, x, y}
        document.addEventListener("click", hideContextMenu)
        document.addEventListener("keydown", onContextMenuKeydown)
        nextTick(() => contextMenuItem.value?.focus())
    }

    function hideContextMenu() {
        contextMenu.value.visible = false
        document.removeEventListener("click", hideContextMenu)
        document.removeEventListener("keydown", onContextMenuKeydown)
    }

    function onContextMenuKeydown(event: KeyboardEvent) {
        if (event.key === "Escape") hideContextMenu()
    }

    function openCustomizeFromContextMenu() {
        hideContextMenu()
        customizeModalLoaded.value = true
        showCustomizeModal.value = true
    }

    onUnmounted(hideContextMenu)

    function onCollapse(folded: boolean) {
        layoutStore.setSideMenuCollapsed(folded)
        emit("menu-collapse", folded)
    }

    const isOverlay = useIsMobile()

    onKeyStroke("Escape", () => {
        if (isOverlay.value && !props.collapsed) onCollapse(true)
    })

    watch(() => $route.fullPath, () => {
        if (isOverlay.value && !props.collapsed) onCollapse(true)
    })

    const BEHIND_DRAWER = "#app-body > :not(#side-menu):not(.sidebar-scrim), #bottom-actions-slot"

    const setBehindDrawerInert = (inert: boolean) => {
        document.querySelectorAll(BEHIND_DRAWER).forEach((element) => element.toggleAttribute("inert", inert))
    }

    let breakpointCrossing = false

    watch(isOverlay, (overlay) => {
        breakpointCrossing = true
        if (overlay && !props.collapsed) onCollapse(true)
        if (!overlay) emit("menu-collapse", layoutStore.restoreSideMenuCollapsed())
        setTimeout(() => { breakpointCrossing = false })
    })

    watch(() => isOverlay.value && !props.collapsed, async (open) => {
        setBehindDrawerInert(open)
        if (breakpointCrossing) return
        await nextTick()
        const target = open ? "#side-menu a[href]" : "[data-testid=topnav-sidebar-toggle]"
        document.querySelector<HTMLElement>(target)?.focus()
    }, {flush: "post"})

    onUnmounted(() => setBehindDrawerInert(false))

    const DRAG_CLOSE_THRESHOLD = 60
    const dragHandle = ref<HTMLElement>()
    const {direction, isSwiping} = usePointerSwipe(dragHandle, {
        threshold: DRAG_CLOSE_THRESHOLD,
        disableTextSelect: true,
        onSwipeEnd: () => {
            if (direction.value === "left") onCollapse(true)
        },
    })

    function isItemActive(item: MenuItem): boolean {
        if (item.routes?.includes($route.name)) {
            const type = $route.params.type
            if (typeof type === "string" && type && typeof item.href === "string") {
                return item.href.split("?")[0].endsWith(`/${type}`)
            }
            return true
        }
        if (item.routes?.length) return false
        if (typeof item.href !== "string" || item.href === "/") return false
        return $route.path.startsWith(item.href)
    }

    function sectionHasActiveChild(section: MenuItem): boolean {
        return Boolean(section.child?.some((child) => !child.hidden && isItemActive(child)))
    }

    watch(() => props.menu.filter(sectionHasActiveChild).map(menuSectionId), (activeSectionIds) => {
        for (const id of activeSectionIds) layoutStore.revealMenuSection(id)
    }, {immediate: true})

    watch(() => $route.name, () => {
        for (const item of props.menu.flatMap((section) => section.child ?? [section])) {
            if (item.id && isItemActive(item)) featureSpotlightStore.markSeenById(item.id)
        }
    }, {immediate: true})

    function isItemNew(item: MenuItem): boolean {
        return featureSpotlightStore.hasUnseenForId(item.id)
    }

    function sectionHasNewChild(section: MenuItem): boolean {
        return getDisplayedItems(section).some((item) => isItemNew(item))
    }

    const FAVOURITES_SECTION_ID = "favourites"

    function getCollapsedById(id: string, fallback: boolean): boolean {
        const stored = layoutStore.menuSectionsCollapsed[id]
        return stored !== undefined ? stored : fallback
    }

    function getSectionCollapsed(section: MenuItem): boolean {
        const id = menuSectionId(section)
        if (id === revealedSectionId.value) return false
        return getCollapsedById(id, !layoutStore.revealedMenuSectionIds.has(id) && (section.defaultCollapsed ?? true))
    }

    const activeSectionId = computed(() => {
        const section = props.menu.find((candidate) => sectionHasActiveChild(candidate))
        return section && menuSectionId(section)
    })

    let lastActiveSectionId = activeSectionId.value
    // Shown open while the user is in it, without touching the state they saved for it.
    const revealedSectionId = ref<string>()

    watch(() => $route.path, () => {
        const id = activeSectionId.value
        if (id !== revealedSectionId.value) revealedSectionId.value = undefined
        if (!id || id === lastActiveSectionId) return
        lastActiveSectionId = id
        revealedSectionId.value = id
    })

    function onSectionCollapseChange(section: MenuItem, collapsed: boolean) {
        const id = menuSectionId(section)
        if (id === revealedSectionId.value) revealedSectionId.value = undefined
        layoutStore.setMenuSectionCollapsed(id, collapsed)
    }

    function getDisplayedItems(section: MenuItem): MenuItem[] {
        const ids = resolveSectionItemIds(props.menu, layoutStore.menuItemOrder, menuSectionId(section))
        return pickItemsByIds(props.menu, ids)
            .filter((item) => isMenuItemVisible(layoutStore.menuItemVisibility, item))
    }

    // Inline adapter: maps a MenuItem to <KsSideBarItem>, wiring vue-router navigation
    // via <RouterLink custom> when the item has a resolved href.
    const MenuLink = defineComponent({
        name: "SideBarMenuLink",
        props: {
            item: {type: Object as PropType<MenuItem>, required: true},
            active: {type: Boolean, default: false},
            isNew: {type: Boolean, default: false},
        },
        setup(itemProps) {
            const hrefString = computed(() => (typeof itemProps.item.href === "string" ? itemProps.item.href : ""))
            const locked = computed(() => Boolean(itemProps.item.attributes?.locked))

            return () => {
                const itemNode = (extraProps: Record<string, unknown> = {}) => h(KsSideBarItem, {
                    title: itemProps.item.title,
                    icon: itemProps.item.icon?.element,
                    active: itemProps.active,
                    locked: locked.value,
                    ...extraProps,
                }, itemProps.isNew ? {
                    suffix: () => h(KsNewBadge, null, {default: () => t("new")}),
                } : itemProps.item.count ? {
                    suffix: () => h(KsBadge, {value: itemProps.item.count, max: 99, type: "primary", inline: true, size: "small"}),
                } : undefined)

                if (!hrefString.value) return itemNode()

                return h(RouterLink, {to: hrefString.value, custom: true}, {
                    default: ({href, navigate}: {href: string; navigate: (e: MouseEvent) => void}) =>
                        itemNode({href, onClick: navigate}),
                })
            }
        },
    })
</script>

<style scoped>
#side-menu {
    position: relative;
    isolation: isolate;
    width: 215px;
    flex-shrink: 0;
    box-sizing: border-box;
    overflow: hidden;
    transition: width 0.32s cubic-bezier(0.22, 1, 0.36, 1), border-right-width 0.32s ease;

    &.is-collapsed {
        width: 0;
        border-right-width: 0;
    }

    &.is-overlay {
        position: absolute;
        inset-block: 0;
        inset-inline-start: 0;
        z-index: var(--ks-z-overlay);
        width: min(80vw, 20rem);

        &.is-collapsed {
            width: 0;
        }
    }
}

.sidebar-scrim {
    position: absolute;
    inset: 0;
    z-index: calc(var(--ks-z-overlay) - 1);
    background: var(--ks-bg-scrim);
}

.top-level-link {
    padding: 0 var(--ks-spacing-2);
}

.header-toggle {
    position: absolute;
    top: var(--ks-spacing-4);
    right: var(--ks-spacing-4);
    z-index: 2;
    color: var(--ks-icon-muted);
}

.menu-drag-handle {
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    width: var(--ks-spacing-2);
    z-index: 1;
    /* Drag-to-collapse, not drag-to-resize: the handle is wired to a swipe gesture and the
       menu width is fixed, so a resize cursor promised something that never happened. */
    cursor: grab;
    touch-action: pan-y;

    /* Driven by the composable rather than :active, which depends on the UA keeping the state
       on an 8px div through a pointer capture. */
    &.is-swiping {
        cursor: grabbing;
    }
}

.menu-drag-handle::after {
    content: "";
    position: absolute;
    top: 0;
    bottom: 0;
    right: 0;
    width: var(--ks-border-width-thin);
    background: var(--ks-border-focus);
    opacity: 0;
    transition: opacity 0.2s ease;
}

.menu-drag-handle:hover::after {
    opacity: 1;
}

.sidebar-context-menu {
    position: fixed;
    z-index: var(--ks-z-top);
    min-width: 12rem;
    padding: var(--ks-spacing-1);
    background: var(--ks-bg-elevated);
    border: var(--ks-border-width-thin) solid var(--ks-border-strong);
    border-radius: var(--ks-radius-base);
    box-shadow: 0 8px 24px 0 var(--ks-shadow-elevated);
}

.sidebar-context-menu__item {
    display: flex;
    align-items: center;
    gap: var(--ks-spacing-2);
    width: 100%;
    padding: var(--ks-spacing-2);
    border: 0;
    border-radius: var(--ks-radius-xs);
    background: transparent;
    color: var(--ks-text-primary);
    font: inherit;
    font-size: var(--ks-font-size-xs);
    text-align: left;
    cursor: pointer;

    &:hover,
        &:focus-visible {
        background: var(--ks-bg-hover-elevated);
        outline: none;
    }
}
</style>
