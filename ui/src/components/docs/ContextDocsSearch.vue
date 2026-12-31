<template>
    <div class="search-container" ref="searchContainer">
        <KsSearch
            data-test="context-docs-search-query-search"
            v-model="searchQuery"
            :placeholder="$t('search_docs')"
            class="search-input"
            @input="handleSearch"
            @keydown.enter.prevent="handleEnterKey"
            @keydown.up.prevent="handleKeyUp"
            @keydown.down.prevent="handleKeyDown"
        />
        <div v-if="loading" class="loading-indicator">
            {{ $t('searching') }}
        </div>
        <div v-if="showResults" class="search-results">
            <template v-if="searchResults.length > 0">
                <ContextDocsLink
                    data-test="context-docs-search-reset-search"
                    v-for="(result, index) in searchResults"
                    :key="result.parsedUrl"
                    class="search-result"
                    :class="{'selected': index === selectedIndex}"
                    :href="result.parsedUrl"
                    useRaw
                    :data-index="index"
                    @click="resetSearch"
                >
                    <h4 class="result-title">
                        {{ result.title }}
                    </h4>
                    <p class="result-preview">
                        {{ result.preview }}
                    </p>
                </ContextDocsLink>
            </template>
            <div v-else class="no-results">
                {{ $t("no_results_found") }}
            </div>
        </div>
    </div>
</template>

<script setup lang="ts">
    import {ref, computed, onMounted, onUnmounted} from "vue"
    import {useDocStore} from "../../stores/doc"
    import ContextDocsLink from "./ContextDocsLink.vue"
    import {debounce} from "@kestra-io/design-system"

    const docStore = useDocStore()

    const searchQuery = ref("")
    const searchResults = ref<Array<{ title: string; preview: string; parsedUrl: string }>>([])
    const loading = ref(false)
    const selectedIndex = ref(0)
    const searchContainer = ref<HTMLDivElement | null>(null)

    const showResults = computed(() => {
        return searchQuery.value.trim().length > 0
    })

    const handleKeyUp = (e: KeyboardEvent) => {
        e.preventDefault()
        if (searchResults.value.length > 0) {
            selectedIndex.value = Math.max(0, selectedIndex.value - 1)
        }
    }

    const handleKeyDown = (e: KeyboardEvent) => {
        e.preventDefault()
        if (searchResults.value.length > 0) {
            selectedIndex.value = Math.min(searchResults.value.length - 1, selectedIndex.value + 1)
        }
    }

    const handleEnterKey = (e: KeyboardEvent) => {
        e.preventDefault()
        if (searchResults.value.length > 0) {
            const selectedResult = document.querySelector(`.search-result[data-index="${selectedIndex.value}"]`) as HTMLElement
            if (selectedResult) {
                selectedResult.click()
            }
        }
    }

    const resetSearch = () => {
        searchQuery.value = ""
        searchResults.value = []
    }

    const performSearch = async (query: string) => {
        if (!query) {
            searchResults.value = []
            selectedIndex.value = 0
            return
        }

        try {
            loading.value = true
            const results = await docStore.search({q: query, scoredSearch: true})

            const processedResults = (results || []).slice(0, 10)
            searchResults.value = processedResults
            selectedIndex.value = 0
        } catch (error) {
            console.error("Error searching docs:", error)
            searchResults.value = []
            selectedIndex.value = 0
        } finally {
            loading.value = false
        }
    }

    const debouncedSearch = debounce(performSearch, 500)

    const handleSearch = () => {
        debouncedSearch(searchQuery.value.trim())
    }

    const handleClickOutside = (event: MouseEvent) => {
        if (searchContainer.value && !searchContainer.value.contains(event.target as Node)) {
            resetSearch()
        }
    }

    onMounted(() => {
        document.addEventListener("click", handleClickOutside)
    })

    onUnmounted(() => {
        document.removeEventListener("click", handleClickOutside)
        debouncedSearch.cancel()
    })
</script>

<style scoped>
    .search-container {
        position: relative;
        flex: 1;
        min-width: 0;
        margin-bottom: 0;
        z-index: calc(var(--ks-z-dropdown) + 1);
    }

    .search-input {
        width: 100%;
    }

    .loading-indicator {
        position: absolute;
        right: 2rem;
        top: 60%;
        transform: translateY(-50%);
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-sm);
    }

    .search-results {
        position: absolute;
        top: 100%;
        left: 0;
        right: 0;
        background-color: var(--ks-bg-surface);
        border-radius: var(--ks-radius-sm);
        margin-top: var(--ks-spacing-1);
        max-height: 400px;
        overflow-y: auto;
        z-index: calc(var(--ks-z-dropdown) + 1);
        box-shadow: 0 4px 12px var(--ks-shadow-elevated);
        padding: var(--ks-spacing-1) 0;
    }

    .search-result {
        padding: 0.375rem var(--ks-spacing-3);
        cursor: pointer;
        display: block;
        text-decoration: none;
        color: inherit;
        background: var(--ks-bg-surface);
        transition: background-color 0.2s;

        &:hover {
            background: var(--ks-bg-hover);
            text-decoration: none;
            color: inherit;
        }

        &.selected {
            background: var(--ks-bg-active);
            border-left: 3px solid var(--ks-border-focus);
        }

        .result-title {
            font-weight: 400;
            color: var(--ks-text-primary);
            margin-bottom: 0.125rem;
            font-size: var(--ks-font-size-sm);
        }

        .result-preview {
            font-size: var(--ks-font-size-xs);
            color: var(--ks-text-secondary);
            margin: 0;
            opacity: 0.8;
        }
    }

    .no-results {
        color: var(--ks-text-secondary);
        text-align: center;
        cursor: default;
        padding: 0.375rem var(--ks-spacing-3);
        font-size: var(--ks-font-size-sm);

        &:hover {
            background: none;
        }
    }
</style>