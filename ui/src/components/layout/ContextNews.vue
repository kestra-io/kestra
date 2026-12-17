<template>
    <ContextInfoContent ref="contextInfoRef">
        <header class="newsHeader">
            <h4>{{ $t("feeds.heading") }}</h4>
            <p>{{ $t("feeds.subheading") }}</p>
        </header>
        <a
            data-test="context-news-open-in-new-link"
            class="post"
            :class="{
                topPost: index === 0,
                bottomPost: index === feeds.length - 1
            }"
            v-for="(feed, index) in feeds"
            :key="feed.id"
            :href="feed.href ?? feed.link"
            target="_blank"
            rel="noopener noreferrer"
        >
            <img v-if="feed.image" :src="feed.image" alt="">
            <div class="metaBlock">
                <KsDateAgo className="news-date" :inverted="true" :date="feed.publicationDate" format="LL" :showTooltip="false" />
                <h5>
                    {{ feed.title }}
                </h5>
            </div>
            <OpenInNew class="openInNewIcon" />
        </a>
    </ContextInfoContent>
</template>

<script setup lang="ts">
    import {computed, onActivated, onDeactivated, onMounted, ref, watch} from "vue"
    import {useStorage} from "@vueuse/core"
    import {useScrollMemory} from "../../composables/useScrollMemory"

    import OpenInNew from "vue-material-design-icons/OpenInNew.vue"

    import ContextInfoContent from "../ContextInfoContent.vue"

    import {useApiStore} from "../../stores/api"
    import {storageKeys} from "../../utils/constants"

    const apiStore = useApiStore()

    const contextInfoRef = ref<InstanceType<typeof ContextInfoContent> | null>(null)
    const feeds = computed(() => apiStore.feeds ?? [])

    const lastNewsReadDate = useStorage<string | null>(storageKeys.LAST_NEWS_READ_DATE, null)
    const isActive = ref(false)

    function markLatestAsRead() {
        const latestPublicationDate = feeds.value[0]?.publicationDate
        if (!isActive.value || !latestPublicationDate) {
            return
        }

        const lastReadMs = lastNewsReadDate.value ? Date.parse(lastNewsReadDate.value) : Number.NaN
        const latestMs = Date.parse(latestPublicationDate)

        if (Number.isNaN(lastReadMs) || (!Number.isNaN(latestMs) && lastReadMs < latestMs)) {
            lastNewsReadDate.value = latestPublicationDate
        }
    }

    onMounted(() => {
        isActive.value = true
        markLatestAsRead()
    })

    onActivated(() => {
        isActive.value = true
        markLatestAsRead()
    })

    onDeactivated(() => {
        isActive.value = false
    })

    watch(() => feeds.value[0]?.publicationDate, () => {
        markLatestAsRead()
    })

    const scrollableElement = computed<HTMLElement | null>(() => contextInfoRef.value?.contentRef ?? null)
    useScrollMemory(ref("context-panel-news"), scrollableElement)
</script>

<style scoped>
    .newsHeader {
        padding: 2rem 2rem 0;

        h4 {
            font-size: var(--ks-font-size-md);
            font-weight: 600;
            margin: 0 0 0.25rem;
            color: var(--ks-text-primary);
        }

        p {
            font-size: var(--ks-font-size-sm);
            color: var(--ks-text-secondary);
            margin: 0;
        }
    }

    .post {
        position: relative;
        display: flex;
        flex-wrap: wrap;
        gap: 0.75rem;
        align-items: flex-start;
        margin: 0 1rem;
        padding: 0.75rem;
        border: 1px solid transparent;
        border-radius: var(--ks-radius-base);
        color: inherit;
        text-decoration: none;
        transition: background-color 0.15s ease, border-color 0.15s ease;

        & + & {
            margin-top: 0.25rem;
        }

        &:hover,
        &:focus-visible {
            background: var(--ks-bg-hover-elevated);
            border-color: var(--ks-border-focus);

            .openInNewIcon {
                opacity: 1;
            }
        }

        h5 {
            margin: 0;
            font-size: var(--ks-font-size-md);
            font-weight: 600;
            color: var(--ks-text-primary);
        }

        img {
            display: block;
            width: 100px;
            aspect-ratio: 16 / 9;
            border: 1px solid var(--ks-border-default);
            border-radius: var(--ks-radius-xs);
            object-fit: cover;
            flex-shrink: 0;
        }

        .metaBlock {
            display: flex;
            flex-direction: column;
            flex: 1 1 12rem;
            gap: 0.25rem;
            min-width: 0;
        }
    }

    .topPost {
        flex-direction: column;
        gap: 0.5rem;

        img {
            width: 100%;
            aspect-ratio: auto;
            border: none;
            border-radius: var(--kel-border-radius-round);
        }

        .metaBlock {
            flex: none;
        }
    }

    .bottomPost {
        margin-bottom: 2rem;
    }

    .openInNewIcon {
        position: absolute;
        top: 1rem;
        right: 1rem;
        color: var(--ks-text-primary);
        opacity: 0;
        transition: opacity 0.15s ease;
    }

    .news-date {
        font-size: var(--ks-font-size-2xs);
        font-weight: 400;
        color: var(--ks-text-secondary);
    }
</style>
