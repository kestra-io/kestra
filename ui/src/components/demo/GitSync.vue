<template>
    <TopNavBar :title="routeInfo.title" v-if="!isFullScreen() && !embed" />
    <Empty
        type="gitSync"
        demoCta
        :title="$t('demos.gitSync.title')"
    >
        <template #description>
            {{ $t('demos.gitSync.message') }}
        </template>
    </Empty>
</template>

<script setup lang="ts">
    import {computed} from "vue"
    import {useI18n} from "vue-i18n"
    import Empty from "../layout/empty/Empty.vue"
    import TopNavBar from "../../components/layout/TopNavBar.vue"
    import useRouteContext from "../../composables/useRouteContext"

    const {t} = useI18n()

    defineProps({
        embed: {
            type: Boolean,
            default: false,
        },
    })

    defineOptions({
        name: "GitSyncDemo",
        inheritAttrs: false,
    })

    const routeInfo = computed(() => ({title: t("demos.gitSync.title")}))

    useRouteContext(routeInfo)

    function isFullScreen() {
        return document.getElementsByTagName("html")[0].classList.contains("full-screen")
    }
</script>
