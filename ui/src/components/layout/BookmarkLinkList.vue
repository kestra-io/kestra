<template>
    <BookmarkLink v-for="p in pages" :key="p.path" :href="p.path" :title="titleOf(p)" />
</template>

<script setup lang="ts">
    import {useI18n} from "vue-i18n"
    import BookmarkLink from "./BookmarkLink.vue"
    import type {Page} from "../../stores/bookmarks"
    import {resolveBookmarkLabel} from "../../utils/bookmarkLabel"

    defineProps<{
        pages: Page[]
    }>()

    const {t} = useI18n({useScope: "global"})

    function titleOf(page: Page) {
        return page.custom !== true && page.labelParts
            ? resolveBookmarkLabel(page.labelParts, t)
            : page.label ?? page.path
    }
</script>
