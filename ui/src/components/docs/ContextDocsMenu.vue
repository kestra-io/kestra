<template>
    <div ref="menuWrapper" class="docsMenuWrapper">
        <KsButton
            data-test="context-docs-menu-open"
            @click="menuOpen = !menuOpen"
            class="menuOpener"
            :class="{'is-open': menuOpen}"
            :aria-expanded="menuOpen"
        >
            <Menu class="menuIcon" />
            {{ $t("documentationMenu") }}
        </KsButton>
        <div v-if="menuOpen" class="docsMenuContainer">
            <ul class="docsMenu">
                <template v-if="rawStructure">
                    <li
                        v-for="{section, children} in sectionsWithChildren"
                        :key="section"
                        :class="{'active-section': isCurrentSection(section)}"
                    >
                        <span>
                            {{ section.toUpperCase() }}
                        </span>
                        <RecursiveToc :parent="{children: children ?? []}">
                            <template #default="{path, sidebarTitle, title, class: childClass}">
                                <ContextDocsLink
                                    data-test="context-docs-menu-active-page"
                                    :href="path"
                                    useRaw
                                    :class="[{'active-page': isCurrentPage(path)}, childClass]"
                                    @click="menuOpen = false"
                                >
                                    {{ capitalize(sidebarTitle ?? title) }}
                                </ContextDocsLink>
                            </template>
                            <template #label="{title, class: childClass}">
                                <span :class="childClass">{{ capitalize(title) }}</span>
                            </template>
                        </RecursiveToc>
                    </li>
                </template>
                <li v-else>
                    {{ $t("loading") }}
                </li>
            </ul>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, watch, useTemplateRef} from "vue"
    import {onClickOutside, onKeyStroke} from "@vueuse/core"
    import {useDocStore, type DocMetadata} from "../../stores/doc"
    import {buildDocsSections, buildDocsToc} from "./docsUtils"
    import {capitalize} from "../../utils/global"

    import Menu from "vue-material-design-icons/Menu.vue"

    import RecursiveToc from "./RecursiveToc.vue"
    import ContextDocsLink from "./ContextDocsLink.vue"

    const docStore = useDocStore()

    const menuOpen = ref(false)
    const menuWrapper = useTemplateRef<HTMLElement>("menuWrapper")

    onClickOutside(menuWrapper, () => {
        menuOpen.value = false
    })

    onKeyStroke("Escape", (event) => {
        if (!menuOpen.value || event.defaultPrevented) return
        const focusWasInMenu = menuWrapper.value?.contains(document.activeElement)
        menuOpen.value = false
        if (focusWasInMenu) menuWrapper.value?.querySelector("button")?.focus()
    })

    const rawStructure = ref<Record<string, DocMetadata> | undefined>()
    const currentDocPath = computed(() => docStore.docPath)

    const normalizePath = (path: string) => {
        if (!path) return ""
        return path.replace(/^docs\//, "").replace(/^\/+|\/+$/g, "")
    }

    const isCurrentPage = (path: string) => {
        if (!currentDocPath.value || !path) return false
        const normalizedCurrent = normalizePath(currentDocPath.value)
        const normalizedPath = normalizePath(path)

        if (normalizedCurrent === normalizedPath) return true

        if (normalizedCurrent.startsWith(normalizedPath + "/")) return true

        return false
    }

    const isCurrentSection = (sectionName: string) => {
        if (!currentDocPath.value) return false
        const sectionChildren = sectionsWithChildren.value?.find(({section}) => section === sectionName)?.children || []
        return sectionChildren.some(child => isCurrentPage(child.path))
    }

    watch(menuOpen, async (val) => {
        if(!val || rawStructure.value !== undefined) return
        rawStructure.value = await docStore.children()
    })

    const sectionsWithChildren = computed(() => buildDocsSections(buildDocsToc(rawStructure.value)))
</script>

<style scoped>
    ul > li > span:first-child {
        font-size: var(--ks-font-size-xs);
    }

    .docsMenuWrapper {
        display: flex;
        flex-shrink: 0;
        z-index: 3;
    }

    .menuOpener {
        height: 32px;
        margin: 0;
        gap: var(--ks-spacing-1);
        padding: var(--ks-spacing-1) var(--ks-spacing-2);
        white-space: nowrap;
        border-radius: var(--ks-radius-base);
        border: 0.5px solid var(--ks-btn-secondary-border-default);
        background: var(--ks-btn-secondary-bg-default);
        box-shadow: 0px 1px 4px 0px var(--ks-shadow-element);
        font-weight: 600;
        transition: background-color var(--ks-duration-fast) var(--ks-ease-standard), border-color var(--ks-duration-fast) var(--ks-ease-standard), color var(--ks-duration-fast) var(--ks-ease-standard);

        &.is-open {
            position: relative;
            z-index: calc(var(--ks-z-dropdown) + 1);
        }
    }

    .menuIcon {
        display: inline-flex;
        margin-right: var(--ks-spacing-1);
        color: var(--ks-icon-muted);
        font-size: var(--ks-font-size-sm);
    }

    .docsMenuContainer {
        position: absolute;
        z-index: var(--ks-z-dropdown);
        padding: 1rem 0.25rem 1rem 0.5rem;
        left: 28px;
        right: 28px;
        top: 100%;
        background-color: var(--ks-bg-surface);
        border-radius: var(--ks-radius-base);
        border: 1px solid var(--ks-border-default);
        box-shadow: 0 10px 30px var(--ks-shadow-elevated);
        margin-top: var(--ks-spacing-1);
    }

    .docsMenu {
        --docs-menu-scrollbar-width: 6px;
        --docs-menu-link-radius: 6px;

        display: flex;
        flex-direction: column;
        margin: 0;
        list-style: none;
        padding-left: 0;
        max-height: calc(100vh - 210px);
        overflow-y: auto;
        padding-right: 0.25rem;

        &::-webkit-scrollbar {
            width: var(--docs-menu-scrollbar-width);
        }
        &::-webkit-scrollbar-track {
            background: transparent;
            border-radius: var(--docs-menu-link-radius);
        }
        &::-webkit-scrollbar-thumb {
            background-color: transparent;
            border-radius: var(--docs-menu-link-radius);
        }
        &:hover::-webkit-scrollbar-thumb {
            background-color: var(--ks-border-default);
        }

        a, & span[class*="depth-"] {
            color: var(--ks-text-primary);
            text-decoration: none;
            display: block;
            padding: 0.25rem 0.5rem;
            border-radius: var(--docs-menu-link-radius);
            transition: background-color var(--ks-duration-fast) var(--ks-ease-standard), color var(--ks-duration-fast) var(--ks-ease-standard);
            margin-bottom: 0.125rem;
            cursor: pointer;
            width: 100%;
        }

        a.depth-0, & span[class*="depth-"].depth-0 {
            padding-left: 0.5rem;
            font-weight: 500;
        }

        a.active-page.depth-0, & span[class*="depth-"].active-page.depth-0 {
            padding-left: calc(0.5rem - 0.1875rem);
        }

        a.depth-1, & span[class*="depth-"].depth-1 {
            padding-left: 1.5rem;
            font-size: var(--ks-font-size-base);
            color: var(--ks-text-secondary);
        }

        a.active-page.depth-1, & span[class*="depth-"].active-page.depth-1 {
            padding-left: calc(1.5rem - 0.1875rem);
        }

        a.depth-2, & span[class*="depth-"].depth-2 {
            padding-left: 2.5rem;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            opacity: 0.9;
        }

        a.active-page.depth-2, & span[class*="depth-"].active-page.depth-2 {
            padding-left: calc(2.5rem - 0.1875rem);
        }

        a.depth-3, & span[class*="depth-"].depth-3 {
            padding-left: 3.5rem;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            opacity: 0.8;
        }

        a.active-page.depth-3, & span[class*="depth-"].active-page.depth-3 {
            padding-left: calc(3.5rem - 0.1875rem);
        }

        a.depth-4, & span[class*="depth-"].depth-4 {
            padding-left: 4.5rem;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            opacity: 0.7;
        }

        a.active-page.depth-4, & span[class*="depth-"].active-page.depth-4 {
            padding-left: calc(4.5rem - 0.1875rem);
        }

        a.depth-5, & span[class*="depth-"].depth-5 {
            padding-left: 5.5rem;
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            opacity: 0.6;
        }

        a.active-page.depth-5, & span[class*="depth-"].active-page.depth-5 {
            padding-left: calc(5.5rem - 0.1875rem);
        }

        & a:hover, & span[class*="depth-"]:hover {
            color: var(--ks-text-link);
            background-color: var(--ks-btn-secondary-bg-hover);
        }

        a.active-page, & span[class*="depth-"].active-page {
            color: var(--ks-text-link) !important;
            font-weight: var(--ks-font-weight-semibold);
            opacity: 1 !important;
            background-color: var(--ks-btn-secondary-bg-hover);
        }

        li {
            margin-bottom: 0.5rem;

            &:last-child {
                margin-bottom: 0;
            }

            & > span {
                display: block;
                padding: 0.25rem 0.5rem;
                margin-bottom: 0.15rem;
                font-size: var(--ks-font-size-xs);
                font-weight: var(--ks-font-weight-regular);
                letter-spacing: 0.05em;
                color: var(--ks-text-secondary);
                text-transform: uppercase;
                border-radius: var(--docs-menu-link-radius);
            }

            &.active-section {
                & > span {
                    color: var(--ks-text-link);
                }
            }
        }
    }
</style>
