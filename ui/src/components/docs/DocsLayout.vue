<template>
    <div class="docs-layout-container" :class="hasMenu ? 'full-height' : 'embedded'">
        <div
            data-test="docs-layout-mobile-menu-open"
            v-if="mobileMenuOpen && $slots.menu"
            class="mobile-backdrop"
            @click="mobileMenuOpen = false"
        />

        <div v-if="$slots.menu" :style="{flex: collapsed ? '0 1 0px' : '0 0 306px'}" :class="[{collapsed}, {'mobile-open': mobileMenuOpen}]" class="sidebar">
            <KsButton
                data-test="docs-layout-docs-page-close-menu"
                v-if="isPluginsRoute"
                :class="['mobile-close-toggle']"
                @click="mobileMenuOpen = false"
                :aria-label="$t('docsPage.close_menu')"
                link
            >
                <template #icon>
                    <Close />
                </template>
            </KsButton>
            <div v-if="!collapsed" class="menu-slot-wrapper">
                <slot name="menu" />
            </div>
        </div>
        <div ref="mainContent" class="main-content-wrapper">
            <div v-if="$slots['secondary-header']" class="secondary-header">
                <KsButton
                    data-test="docs-layout-docs-page-open-menu"
                    v-if="$slots.menu && isPluginsRoute"
                    :class="['mobile-menu-toggle']"
                    @click="mobileMenuOpen = !mobileMenuOpen"
                    :aria-label="$t('docsPage.open_menu')"
                    link
                >
                    <template #icon>
                        <Menu />
                    </template>
                </KsButton>
                <slot name="secondary-header" />
            </div>
            <div class="main-container">
                <div class="content">
                    <slot name="content" />
                </div>
            </div>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, watch, useSlots} from "vue"
    import {useRoute} from "vue-router"

    const slots = useSlots()
    const hasMenu = computed(() => !!slots.menu)
    import {useScrollMemory} from "../../composables/useScrollMemory"
    import Menu from "vue-material-design-icons/Menu.vue"
    import Close from "vue-material-design-icons/Close.vue"

    const collapsed = ref(false)
    const mobileMenuOpen = ref(false)
    const route = useRoute()
    const scrollKey = computed(() => `docs:${route.fullPath}`)

    const isPluginsRoute = computed(() => {
        return route.path.startsWith("/main/plugins") ||
            (typeof route.name === "string" && route.name.startsWith("plugins/"))
    })

    const mainContent = ref<HTMLElement | null>(null)

    useScrollMemory(scrollKey, mainContent, !hasMenu.value)

    watch(() => route.fullPath, () => {
        mobileMenuOpen.value = false
    })

</script>

<style scoped>
    .docs-layout-container {
        display: flex;
    }

    .docs-layout-container.full-height {
        min-height: 0;
    }

    .sidebar {
        display: flex;
        flex-direction: column;
        gap: var(--ks-spacing-4);
        background: var(--ks-bg-surface);
        padding: 2rem;
        height: 100%;
        position: relative;
        overflow-y: auto;

        &.collapsed {
            padding: 2rem .5rem;
            background: transparent;
        }

        .toggle-btn {
            white-space:nowrap;
            font-size: var(--ks-font-size-xs);
        }

        & > div > ul > li > span:first-child {
            font-size: var(--ks-font-size-xs);
        }
    }

    .menu-slot-wrapper {
            display: flex;
            flex-direction: column;
            gap: 1rem;
            flex: 1;
            min-height: 0;
            overflow: hidden;
    }

    .main-content-wrapper {
        flex: 1;
        display: flex;
        flex-direction: column;
        min-height: 0;
        min-width: 0;
        height: 100%;
        overflow-y: auto;
    }

    .secondary-header {
        background-color: var(--ks-bg-surface);
        display: flex;
        align-items: center;
        min-height: 64px;
        flex-shrink: 0;
        position: sticky;
        top: 0;
        z-index: var(--ks-z-sticky);

        .mobile-menu-toggle {
            display: none;
        }
    }

    .main-container {
        flex: 1;
        background-color: var(--ks-bg-surface);
        position: relative;
        min-height: 0;
        overflow-y: auto;
    }

    .embedded {
        height: auto;

        .main-content-wrapper,
        .main-container {
            height: auto;
            min-height: 0;
            overflow: visible;
        }
    }

    .content {
        margin: 0;
        padding: 1rem;
        background-color: var(--ks-bg-surface);

        h1 {
            margin-bottom: 0.5rem;
        }
    }

    .mobile-menu-toggle {
        display: none;
    }

    .mobile-close-toggle {
        display: none;
    }

    .mobile-backdrop {
        display: none;
    }


    @media (max-width: 991px) {
        .secondary-header {
            border-bottom: 1px solid var(--ks-border-default);

            .mobile-menu-toggle {
                display: flex;
                align-items: center;
                justify-content: center;
                width: 44px;
                height: 44px;
                padding: 0;
                padding-left: 1rem;
                flex-shrink: 0;
                transition: transform 0.2s ease;

                &:hover {
                    transform: scale(1.1);
                }

                &:active {
                    transform: scale(0.95);
                }

                & .material-design-icon {
                    width: 24px;
                    height: 24px;
                }
            }
        }

        .mobile-close-toggle {
            display: flex;
            align-items: center;
            justify-content: center;
            position: absolute;
            top: 1rem;
            right: 1rem;
            z-index: calc(var(--ks-z-overlay) + 2);
            width: 44px;
            height: 44px;
            padding: 0;
            transition: transform 0.2s ease;

            &:hover {
                transform: scale(1.1);
            }

            &:active {
                transform: scale(0.95);
            }

            & .material-design-icon {
                width: 24px;
                height: 24px;
            }
        }

        .mobile-backdrop {
            display: block;
            position: fixed;
            top: 0;
            left: 0;
            right: 0;
            bottom: 0;
            background: var(--ks-bg-scrim);
            z-index: var(--ks-z-overlay);
            animation: fadeIn 0.3s ease;
        }

        @keyframes fadeIn {
            from { opacity: 0; }
            to { opacity: 1; }
        }

        .sidebar {
            position: fixed;
            left: 0;
            top: 0;
            height: 100vh;
            width: calc(100vw - 44px);
            max-width: 100vw;
            z-index: calc(var(--ks-z-overlay) + 1);
            transform: translateX(-100%);
            transition: transform var(--ks-duration-slow) var(--ks-ease-out);
            padding: 1rem;
            padding-top: 3.5rem;
            padding-right: 0.5rem;
            display: flex;
            flex-direction: column;
            overflow: hidden;

            &.mobile-open {
                transform: translateX(0);
                box-shadow: 2px 0 8px var(--ks-shadow-elevated);
            }

            @media (prefers-reduced-motion: reduce) {
                transition: none;
            }

            & > div {
                flex: 1;
                overflow: hidden;
                display: flex;
                flex-direction: column;
            }
        }

        .main-container {
            width: 100%;
            padding: 0;
            overflow-y: auto;
        }

        .content {
            margin: 0;
            padding: 0.75rem;
            background-color: var(--ks-bg-surface);
        }
    }

    @media (min-width: 576px) and (max-width: 991px) {
        .sidebar {
            width: 90vw;
            max-width: 450px;
            top: 65px;
        }
    }

    @media only screen and (min-width: 992px) {
        .mobile-menu-toggle {
            display: none;
        }

        .mobile-close-toggle {
            display: none;
        }

        .mobile-backdrop {
            display: none;
        }

        .sidebar {
            position: sticky;
            left: auto;
            top: 0;
            height: 100vh;
            width: auto;
            box-shadow: none;
            padding: 2rem;

            &.mobile-open {
                left: auto;
            }
        }

        .full-height .sidebar {
            height: 100%;
            padding-bottom: 0;
        }

        .main-content-wrapper {
            overflow-y: auto;
        }

        .secondary-header {
            border-bottom: none;
        }

        .content {
            padding: 1rem;

            h1 {
                margin-bottom: 0.75rem;
            }
        }
    }

    @media only screen and (min-width: 1200px) {
        .content {
            padding: 2rem;
            padding-top: 1rem;

            h1 {
                margin-bottom: 1rem;
            }
        }
    }
</style>