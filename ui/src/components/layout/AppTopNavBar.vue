<template>
    <KsTopNavBar
        v-show="store.ownerId !== null"
        :title="store.title"
        :description="store.description"
        :breadcrumb="store.breadcrumb"
        :titleSiblings="store.titleSiblings"
        :mainIcon="activeMenuIcon"
        :beta="store.beta"
        :isBookmarked="bookmarked"
        :hideBookmark
        :sidebarCollapsed="layoutStore.sideMenuCollapsed"
        :tabs="selectTabs"
        :activeTab="activeTabValue"
        :showDescription="store.hasDescriptionSlot"
        :showDockToggle="true"
        :isDockOpen="!!miscStore.contextInfoBarOpenTab"
        @sidebar-toggle="layoutStore.setSideMenuCollapsed(false)"
        @star-click="onStarClick"
        @tab-change="onTabChange"
        @dock-toggle="togglePanel"
    >
        <template #title>
            <span id="topnav-title-slot" data-test="top-nav-title">
                <template v-if="!store.hasTitleSlot">{{ store.title }}</template>
            </span>
        </template>
        <template #description>
            <div id="topnav-description-slot" />
        </template>
        <template #search>
            <GlobalSearch class="trigger-flow-guided-step" />
        </template>
        <template #actions>
            <div id="topnav-actions-slot" />
            <NavBarActionsDropdown v-if="isMobile && !actionsMenuCount && bookmarkAction" standalone />
        </template>
        <template #panel-toggle>
            <KsTooltip
                v-if="showCopilotButton"
                :content="$t('ai.copilot.title')"
                placement="bottom"
                :enterable="false"
            >
                <KsIconButton
                    class="copilot-button"
                    :class="{'is-open': isCopilotOpen}"
                    data-testid="topnav-copilot-button"
                    :ariaLabel="$t('ai.copilot.title')"
                    :aria-pressed="isCopilotOpen"
                    @click="toggleCopilot"
                >
                    <AiMenuIcon />
                </KsIconButton>
            </KsTooltip>
            <NotificationBell v-if="miscStore.configs" />
            <slot name="panel-toggle" />
        </template>
    </KsTopNavBar>
</template>

<script setup lang="ts">
    import {computed, onBeforeUnmount, ref, watch, watchEffect} from "vue"
    import {useRoute, useRouter} from "vue-router"
    import {useI18n} from "vue-i18n"
    import {KsIconButton, KsTooltip} from "@kestra-io/design-system"
    import GlobalSearch from "./GlobalSearch.vue"
    import AiMenuIcon from "../ai/AiMenuIcon.vue"
    import NotificationBell from "./NotificationBell.vue"
    import NavBarActionsDropdown from "./NavBarActionsDropdown.vue"
    import {useBookmarkAction} from "../../composables/useBookmarkAction"
    import {useIsMobile} from "../../composables/useIsMobile"
    import {useBookmarksStore} from "../../stores/bookmarks"
    import {resolveBookmarkLabel} from "../../utils/bookmarkLabel"
    import {useLayoutStore} from "../../stores/layout"
    import {useTopNavStore} from "../../stores/topNav"
    import {useRouteTabsStore} from "../../stores/routeTabs"
    import {useMiscStore} from "override/stores/misc"
    import {useLeftMenu, type MenuItem} from "override/components/useLeftMenu"

    const {t} = useI18n({useScope: "global"})
    const route = useRoute()
    const router = useRouter()
    const layoutStore = useLayoutStore()
    const bookmarksStore = useBookmarksStore()
    const store = useTopNavStore()
    const routeTabsStore = useRouteTabsStore()
    const miscStore = useMiscStore()
    const {menu} = useLeftMenu()

    function togglePanel() {
        miscStore.contextInfoBarOpenTab = miscStore.contextInfoBarOpenTab ? "" : miscStore.lastContextTab
    }

    const isCopilotOpen = computed(() => miscStore.contextInfoBarOpenTab === "ai")

    function toggleCopilot() {
        if (isCopilotOpen.value) {
            miscStore.contextInfoBarOpenTab = ""
            return
        }
        miscStore.openCopilot()
    }

    const selectTabs = computed(() =>
        routeTabsStore.displayMode === "select" ? routeTabsStore.visibleTabs : [],
    )

    const activeTabValue = computed(() => {
        const fromEmbed = routeTabsStore.embedActiveTab
        if (fromEmbed !== undefined) return fromEmbed
        const fromRoute = route?.meta?.tab ?? route?.params?.tab
        const explicit = typeof fromRoute === "string" ? fromRoute : undefined
        return explicit ?? selectTabs.value[0]?.name ?? "default"
    })

    function onTabChange(value: string) {
        const tab = routeTabsStore.tabs.find((routeTab) => (routeTab.name ?? "default") === value)
        if (!tab) return
        const base = routeTabsStore.routeName || (route?.name as string)
        // Router-driven pages (tab identity lives in a matched child route) link
        // straight to the matching child route by name; a `tab` param would be
        // silently discarded before the parent route's redirect runs.
        if (route?.meta?.tab !== undefined) {
            router.push({
                name: `${base}/${tab.name}`,
                params: {...route?.params},
                query: {...tab.query} as Record<string, string>,
            })
            return
        }
        router.push({
            name: base,
            params: {...route?.params, tab: tab.name},
            query: {...tab.query} as Record<string, string>,
        })
    }

    const flattenMenu = (items: MenuItem[]): MenuItem[] =>
        items.flatMap((item) => (item.child ? [item, ...flattenMenu(item.child)] : [item]))

    const activeMenuItem = computed<MenuItem | undefined>(() => {
        const currentName = route.name as string | undefined
        const currentPath = route.path
        return flattenMenu(menu.value).find((item) => {
            if (item.child) return false
            if (currentName && item.routes?.includes(currentName)) return true
            if (typeof item.href === "string" && item.href !== "/" && currentPath.startsWith(item.href)) return true
            return false
        })
    })

    const activeMenuIcon = computed(() => activeMenuItem.value?.icon?.element)

    // The menu resolves its hrefs to path strings, so match on where the item leads rather than
    // on the shape of its href.
    const isCopilotMenuItem = (item: MenuItem) =>
        !item.child && !!item.href && router.resolve(item.href).name === "ai"

    // The top bar entry follows the left-menu copilot item, so whatever hides that item (EE hides
    // it for users without the COPILOT permission) hides this button too, with no second copy of
    // the rule. It also stays out of the way on the full-page copilot, where the dock tab it opens
    // is hidden.
    const showCopilotButton = computed(() => {
        const item = flattenMenu(menu.value).find(isCopilotMenuItem)
        return !!item && !item.hidden && route.name !== "ai"
    })

    const hideBookmark = computed(() => {
        const href = activeMenuItem.value?.href
        return !!href && router.resolve(href).name === route.name
    })

    const currentFavURI = computed(() => {
        const fallback = route.fullPath
            .replace(/[&?]page=[^&]*/gi, "")
            .replace(/\?&/, "?")
            .replace(/\?$/, "")
        const query = Object.fromEntries(
            Object.entries(route.query).filter(([key]) => key.toLowerCase() !== "page"),
        )

        return router.resolve({
            path: route.path ?? fallback.split(/[?#]/)[0],
            query,
            hash: route.hash,
        }).fullPath ?? fallback
    })

    const bookmarked = computed(() =>
        bookmarksStore.isBookmarked(currentFavURI.value),
    )

    const bookmarkLabelParts = computed(() =>
        Array.isArray(store.bookmarkLabel) && store.bookmarkLabel.length ? store.bookmarkLabel : undefined,
    )

    const derivedBookmarkLabel = computed(() => {
        if (bookmarkLabelParts.value) return resolveBookmarkLabel(bookmarkLabelParts.value, t)

        return (typeof store.bookmarkLabel === "string" && store.bookmarkLabel) || (store.breadcrumb.length
            ? `${store.breadcrumb[store.breadcrumb.length - 1].label}: ${store.title}`
            : store.title)
    })

    const isMobile = useIsMobile()
    const {bookmarkAction, actionsMenuCount} = useBookmarkAction()

    const onStarClick = () => {
        if (bookmarked.value) {
            bookmarksStore.remove({path: currentFavURI.value})
        } else {
            bookmarksStore.add({
                path: currentFavURI.value,
                label: derivedBookmarkLabel.value,
                labelParts: bookmarkLabelParts.value,
            })
        }
    }

    watchEffect(() => {
        bookmarkAction.value = hideBookmark.value ? undefined : {bookmarked: bookmarked.value, toggle: onStarClick}
    })

    onBeforeUnmount(() => {
        bookmarkAction.value = undefined
    })

    // Which path the store's label was last written for. The store is filled by the visited page's
    // own TopNavBar, which lands a flush after the route — and on a route that mounts none, never:
    // ownership is released only on the tick after the previous bar unmounts, so a non-null owner
    // is not proof the label describes where we are now.
    const labelledPath = ref<string | null>(null)

    watch(
        [() => store.ownerId, derivedBookmarkLabel],
        ([ownerId]) => {
            labelledPath.value = ownerId === null ? null : currentFavURI.value
        },
        {immediate: true, flush: "post"},
    )

    // Bookmark labels are stored as resolved text, so one created in another language keeps it.
    // Visiting the page is the only moment a freshly translated label exists, so refresh it here;
    // the store leaves a label the user typed alone.
    watch(
        [bookmarked, derivedBookmarkLabel, bookmarkLabelParts, labelledPath],
        ([isBookmarked, label, labelParts, writtenFor]) => {
            if (!isBookmarked || !label || writtenFor !== currentFavURI.value) return
            bookmarksStore.refreshLabel({path: currentFavURI.value, label, labelParts})
        },
        {immediate: true, flush: "post"},
    )
</script>

<style scoped>
    .copilot-button {
        flex-shrink: 0;
        color: var(--ks-icon-muted);

        /* :hover is covered so this matches KsIconButton's own hover rule on specificity; without it */
        /* the open state is repainted while the pointer is on the button. */
        &.is-open,
        &.is-open:hover {
            color: var(--ks-text-link);
        }

        /* Same breakpoint as the dock toggle it sits next to: the dock it opens is desktop-only. */
        @media (max-width: 767px) {
            display: none;
        }
    }

    #topnav-actions-slot {
        display: flex;
        gap: var(--ks-spacing-2);
        align-items: center;
    }
</style>
