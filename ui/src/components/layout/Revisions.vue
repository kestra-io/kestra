<template>
    <div class="revision" v-if="revisions && revisions.length > 1">
        <div class="revision-actions">
            <div class="summary">
                <span class="title">{{ $t("compare revisions") }}</span>
                <span class="count">{{ $t("revisions count", revisions.length) }}</span>
                <span v-if="stats" class="stats">
                    <span class="added">+{{ stats.added }}</span>
                    <span class="removed">&minus;{{ stats.removed }}</span>
                </span>
            </div>
            <KsSegmented v-model="sideBySide" :options="displayTypes" variant="neutral" size="small" data-test="revision-display" />
        </div>
        <div class="revision-grid">
            <div class="revision-grid-col" v-if="revisionLeft !== undefined">
                <div class="revision-select-row">
                    <div class="revision-select">
                        <KsSelect v-model="revisionLeft" @change="addQuery" data-test="revision-left">
                            <KsOption
                                v-for="item in leftOptions"
                                :key="item.value"
                                :label="$t('revision') + ' '+ item.text"
                                :value="item.value"
                                class="revision-option"
                            >
                                <div class="revision-label">
                                    <span> {{ $t("revision") + " " + item.text }}</span>
                                    <KsTag v-if="item.isDraft" size="small">
                                        <CircleOpacity />
                                        {{ $t('draft') }}
                                    </KsTag>
                                    <span v-if="item.updatedBy" class="revision-timestamp">{{ item.updatedBy }}</span>
                                    <span class="revision-timestamp">{{ item.timestamp }}</span>
                                </div>
                                <Delete
                                    @mousedown.stop.prevent
                                    @click.stop.prevent="onDelete(item.value)"
                                    v-if="canDelete && item.value !== undefined && currentRevision !== item.value"
                                />
                            </KsOption>
                        </KsSelect>
                    </div>
                    <div class="revision-crud-info">
                        <RevisionAuthor v-if="leftAuthor" :author="leftAuthor" />
                        <slot v-else name="crud" :revision="revisionLeft" />
                    </div>
                    <span v-if="revisionLeft === currentRevision" class="running">{{ $t("running now") }}</span>
                    <KsButton
                        v-else
                        size="small"
                        :icon="Restore"
                        :disabled="isLoadingRevisions || revisionLeftText === undefined"
                        @click="restoreRevision(revisionLeft, revisionLeftText)"
                        data-testid="restore-left"
                    >
                        {{ $t("restore") }}
                    </KsButton>
                </div>
            </div>
            <ArrowRight v-if="revisionLeft !== undefined && revisionRight !== undefined" class="arrow" />
            <div class="revision-grid-col" v-if="revisionRight !== undefined">
                <div class="revision-select-row">
                    <div class="revision-select">
                        <KsSelect v-model="revisionRight" @change="addQuery" data-test="revision-right">
                            <KsOption
                                v-for="item in rightOptions"
                                :key="item.value"
                                :label="$t('revision') + ' '+ item.text"
                                :value="item.value"
                                class="revision-option"
                            >
                                <div class="revision-label">
                                    <span> {{ $t("revision") + " " + item.text }}</span>
                                    <KsTag v-if="item.isDraft" size="small">
                                        <CircleOpacity />
                                        {{ $t('draft') }}
                                    </KsTag>
                                    <span v-if="item.updatedBy" class="revision-timestamp">{{ item.updatedBy }}</span>
                                    <span class="revision-timestamp">{{ item.timestamp }}</span>
                                </div>
                                <Delete
                                    @mousedown.stop.prevent
                                    @click.stop.prevent="onDelete(item.value)"
                                    v-if="canDelete && item.value !== undefined && currentRevision !== item.value"
                                />
                            </KsOption>
                        </KsSelect>
                    </div>
                    <div class="revision-crud-info">
                        <RevisionAuthor v-if="rightAuthor" :author="rightAuthor" />
                        <slot v-else name="crud" :revision="revisionRight" />
                    </div>
                    <span v-if="revisionRight === currentRevision" class="running">{{ $t("running now") }}</span>
                    <KsButton
                        v-else
                        size="small"
                        :icon="Restore"
                        :disabled="isLoadingRevisions || revisionRightText === undefined"
                        @click="restoreRevision(revisionRight, revisionRightText)"
                        data-testid="restore-right"
                    >
                        {{ $t("restore") }}
                    </KsButton>
                </div>
            </div>
        </div>

        <KsEditor
            data-test="revision-diff"
            v-bind="editorBindings"
            v-if="revisionLeftText !== undefined && revisionRightText !== undefined && !isLoadingRevisions"
            :options="{diffSideBySide: sideBySide}"
            @editorMounted="revealHighlight"
            :modelValue="revisionRightText"
            :original="revisionLeftText"
            readOnly
            :lang
        />

        <div v-if="isLoadingRevisions" class="revision-loading">
            <span>{{ $t("loading") }}</span>
        </div>
    </div>
    <KsNoData
        v-else
        :icon="History"
        :title="$t('no revisions')"
        :description="$t('no revisions found')"
    />
</template>

<script setup lang="ts">
    import {computed, ref, watch} from "vue"
    import {useI18n} from "vue-i18n"
    import {useRoute, useRouter} from "vue-router"
    import {asProblem} from "@kestra-io/kestra-sdk"
    import * as monaco from "monaco-editor/editor/editor.api"
    import History from "vue-material-design-icons/History.vue"
    import ArrowRight from "vue-material-design-icons/ArrowRight.vue"
    import Restore from "vue-material-design-icons/Restore.vue"
    import Delete from "vue-material-design-icons/Delete.vue"
    import CircleOpacity from "vue-material-design-icons/CircleOpacity.vue"
    import {KsEditor} from "@kestra-io/design-system"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {date as dateFilter} from "../../utils/filters"

    import {useToast} from "../../utils/toast"
    import {useFlowStore} from "../../stores/flow"
    import RevisionAuthor from "./RevisionAuthor.vue"

    const flowStore = useFlowStore()

    const editorBindings = useEditorBindings()

    export interface Revision {
        revision: number;
        updated?: string;  // ISO datetime string
        source?: string;
        draft?: boolean;
        updatedBy?: string;
        git?: {author?: string | null, commitSha?: string | null, commitUrl?: string | null, message?: string | null} | null;
    }

    const {t} = useI18n()
    const route = useRoute()
    const router = useRouter()
    const toast = useToast()

    const revisionLeft = ref<number>()
    const revisionRight = ref<number>()
    const revisionLeftText = ref<string>()
    const revisionRightText = ref<string>()
    const sideBySide = ref(true)
    const isLoadingRevisions = ref(false)
    const displayTypes = [
        {value: true, label: t("side by side")},
        {value: false, label: t("inline")},
    ]

    const emit = defineEmits<{
        restore: [source: string],
        deleted: [revision: number]
    }>()

    const props = withDefaults(defineProps<{
        lang: string,
        revisions: Revision[],
        revisionSource: (revisionNumber: number) => Promise<string | undefined>,
        deleteRevision?: (revision: number) => Promise<unknown>,
        editRouteQuery?: boolean,
        canDelete?: boolean,
        highlight?: string
    }>(), {editRouteQuery: true, canDelete: true, deleteRevision: undefined})

    const revealHighlight = (editor: monaco.editor.IStandaloneCodeEditor | monaco.editor.IStandaloneDiffEditor | undefined) => {
        if (!props.highlight) return

        const modified = editor && "getModifiedEditor" in editor ? editor.getModifiedEditor() : editor
        const lines = modified?.getModel()?.getLinesContent()
        if (!lines) return

        const index = lines.findIndex(line => line.includes(props.highlight!))
        if (index >= 0) modified?.revealLineNearTop(index + 1)
    }

    const sortedRevisions = computed(() => {
        return props.revisions.toSorted((a, b) => a.revision - b.revision)
    })

    const currentRevisionWithSource = computed(() => {
        return sortedRevisions.value[sortedRevisions.value.length - 1]
    })

    const currentRevision = computed(() => {
        return currentRevisionWithSource.value?.revision ?? 1
    })

    function revisionExists(revision: number | undefined) {
        if (revision === undefined) return false
        return sortedRevisions.value.some(rev => rev.revision === revision)
    }

    function load() {
        const current = currentRevision.value

        const queryRight = route.query.revisionRight ? parseInt(route.query.revisionRight.toString()) : undefined
        const queryLeft = route.query.revisionLeft ? parseInt(route.query.revisionLeft.toString()) : undefined

        revisionRight.value = (queryRight !== undefined && revisionExists(queryRight))
            ? queryRight
            : current
        if (queryLeft !== undefined && revisionExists(queryLeft)) {
            revisionLeft.value = queryLeft
        } else {
            const rightIdx = sortedRevisions.value.findIndex(r => r.revision === revisionRight.value)
            revisionLeft.value = rightIdx > 0 ? sortedRevisions.value[rightIdx - 1].revision : undefined
        }

        addQuery()
    }

    function formatTimestamp(updatedDate?: string): string {
        if (!updatedDate) return ""

        return dateFilter(updatedDate)
    }

    function formatRevisionText(revision: number): string {
        let text = revision.toString()

        if (currentRevisionWithSource.value.revision === revision) {
            text += ` (${t("current")})`
        }

        return text
    }

    function restoreRevision(revision: number | undefined, revisionSource: string | undefined) {
        if (revision === undefined || revisionSource === undefined) return

        toast.confirm(t("restore confirm", {revision}), () => {
            emit("restore", revisionSource)
            return Promise.resolve()
        })
    }

    function addQuery() {
        if (props.editRouteQuery) {
            router.push({
                query: {
                    ...route.query,
                    revisionLeft: revisionLeft.value,
                    revisionRight: revisionRight.value,
                },
            })
        }
    }

    function options(excludeRevision: number | undefined) {
        return sortedRevisions.value
            .filter(rev => rev.revision !== excludeRevision)
            .map(({revision, updated, draft, updatedBy}) => {
                const isCurrent = currentRevisionWithSource.value.revision === revision
                return {
                    value: revision,
                    revision: revision,
                    timestamp: formatTimestamp(updated),
                    isCurrent: isCurrent,
                    isDraft: draft === true,
                    updatedBy,
                    text: formatRevisionText(revision),
                }
            })
    }

    function author(revision: number | undefined) {
        const found = sortedRevisions.value.find(item => item.revision === revision)
        const name = found?.git?.author ?? found?.updatedBy
        return name ? {
            name,
            updated: found?.updated,
            commit: found?.git?.commitSha?.slice(0, 7),
            commitUrl: found?.git?.commitUrl ?? undefined,
            message: found?.git?.message ?? undefined,
        } : undefined
    }

    const leftAuthor = computed(() => author(revisionLeft.value))
    const rightAuthor = computed(() => author(revisionRight.value))

    const stats = computed(() => {
        if (revisionLeftText.value === undefined || revisionRightText.value === undefined) return undefined

        const counts = new Map<string, number>()
        revisionLeftText.value.split("\n").forEach(line => counts.set(line, (counts.get(line) ?? 0) + 1))
        let added = 0
        revisionRightText.value.split("\n").forEach(line => {
            const count = counts.get(line) ?? 0
            if (count > 0) counts.set(line, count - 1)
            else added++
        })
        let removed = 0
        counts.forEach(count => removed += count)
        return {added, removed}
    })

    const leftOptions = computed(() => {
        return options(revisionRight.value)
    })

    const rightOptions = computed(() => {
        return options(revisionLeft.value)
    })

    async function loadRevisionContent(revision: number | undefined) {
        if (revision === undefined) {
            return undefined
        }

        const revisionObject = sortedRevisions.value.find(r => r.revision === revision)
        if (!revisionObject) {
            return undefined
        }

        let source = revisionObject.source

        if (!source) {
            source = await props.revisionSource(revisionObject.revision)
            revisionObject.source = source
        }

        return source
    }

    async function onDelete(revision: number | undefined) {
        if (revision === undefined) return

        toast.confirm(t("delete revision confirm", {revision}), async () => {
            try {
                if (props.deleteRevision) {
                    await props.deleteRevision(revision)
                } else {
                    await flowStore.deleteRevision({
                        namespace: route.params.namespace?.toString() || "",
                        id: route.params.id?.toString() || "",
                        revision: revision.toString(),
                    })
                }
                toast.success(t("revision deleted", {revision: revision.toString()}), t("deleted"))
                emit("deleted", revision)
            } catch (error: unknown) {
                const message = error instanceof Error && error.message ? error.message : String(error)
                toast.error(t("delete revision error", {revision, error: message}))
            }
        })
    }

    watch([revisionLeft, revisionRight, sortedRevisions], async ([left, right], _previous, onCleanup) => {
        let cancelled = false
        onCleanup(() => {cancelled = true})
        isLoadingRevisions.value = true
        try {
            const [leftText, rightText] = await Promise.all([
                loadRevisionContent(left),
                loadRevisionContent(right),
            ])
            if (cancelled) return

            revisionLeftText.value = leftText
            revisionRightText.value = rightText
        } catch (error: unknown) {
            if (!cancelled) {
                revisionLeftText.value = undefined
                revisionRightText.value = undefined
                toast.requestError(error, asProblem(error)?.detail ?? t("error"))
            }
        } finally {
            if (!cancelled) isLoadingRevisions.value = false
        }
    })

    watch(() => route.query.revisionLeft, async (newValue) => {
        if (newValue) {
            const rev = parseInt(newValue.toString())
            if (revisionExists(rev) && rev !== revisionLeft.value) {
                revisionLeft.value = rev
            }
        }
    })

    watch(() => route.query.revisionRight, async (newValue) => {
        if (newValue) {
            const rev = parseInt(newValue.toString())
            if (revisionExists(rev) && rev !== revisionRight.value) {
                revisionRight.value = rev
            }
        }
    })

    watch(
        () => sortedRevisions.value.map(r => r.revision).join(","),
        (newKey, oldKey) => {
            if (newKey === oldKey) return

            const previousLeft = revisionLeft.value
            const previousRight = revisionRight.value

            if (!revisionExists(revisionLeft.value)) {
                const rightIdx = sortedRevisions.value.findIndex(r => r.revision === revisionRight.value)
                if (rightIdx > 0) {
                    revisionLeft.value = sortedRevisions.value[rightIdx - 1].revision
                } else if (sortedRevisions.value.length > 1) {
                    revisionLeft.value = sortedRevisions.value[0].revision
                } else {
                    revisionLeft.value = undefined
                }
            }

            if (!revisionExists(revisionRight.value)) {
                revisionRight.value = currentRevisionWithSource.value?.revision
            }

            if (previousLeft !== revisionLeft.value || previousRight !== revisionRight.value) addQuery()
        },
    )


    load()
</script>

<style scoped lang="scss">
    .revision {
        display: flex;
        flex-direction: column;
        height: 100%;
    }

    .revision-actions {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: var(--ks-spacing-4);
        margin-bottom: var(--ks-spacing-4);
    }

    .summary {
        display: flex;
        align-items: baseline;
        gap: var(--ks-spacing-3);
    }

    .title {
        font-weight: var(--ks-font-weight-semibold);
        color: var(--ks-text-primary);
    }

    .count {
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }

    .running {
        flex-shrink: 0;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }

    .stats {
        display: flex;
        gap: var(--ks-spacing-2);
        font-family: var(--ks-font-family-mono);
        font-size: var(--ks-font-size-sm);
        font-weight: var(--ks-font-weight-medium);
    }

    .added {
        color: var(--ks-text-success);
    }

    .removed {
        color: var(--ks-text-error);
    }

    .revision-grid {
        display: grid;
        grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
        align-items: center;
        gap: var(--ks-spacing-3);
        margin-bottom: var(--ks-spacing-4);

        @media (max-width: 768px) {
            grid-template-columns: minmax(0, 1fr);
        }
    }

    .arrow {
        color: var(--ks-icon-muted);

        @media (max-width: 768px) {
            display: none;
        }
    }

    .revision-grid-col {
        min-width: 0;
        padding: var(--ks-spacing-3) var(--ks-spacing-4);
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
    }

    .revision-select-row {
        display: flex;
        align-items: center;
        gap: var(--ks-spacing-4);
        min-height: 2.75rem;
    }

    .revision-select {
        flex-shrink: 0;
        min-width: 11rem;
    }

    .revision-crud-info {
        flex: 1;
        min-width: 0;
        font-size: var(--ks-font-size-sm);
        color: var(--ks-text-secondary);
    }

    .ks-editor {
        flex: 1;
        border: 1px solid var(--ks-border-default);
        border-radius: var(--ks-radius-base);
        overflow: hidden;
    }

    .revision-option {
        min-width: 350px;
        display: flex;
        align-items: center;
        justify-content: space-between;

        .revision-label {
            display: flex;
            align-items: center;
            gap: var(--ks-spacing-2);
        }
    }

    .revision-loading {
        text-align: center;
        padding: var(--ks-spacing-5);
    }

    .revision-timestamp {
        color: var(--ks-text-muted);
        font-size: var(--ks-font-size-sm);
        text-align: right;
        flex-shrink: 0;
    }
</style>
