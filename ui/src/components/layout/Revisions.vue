<template>
    <div class="revision" v-if="revisions && revisions.length > 1">
        <div class="revision-actions">
            <KsSelect data-test="revisions-side-by-side-select" v-model="sideBySide" class="display-select">
                <KsOption
                    v-for="item in displayTypes"
                    :key="String(item.value)"
                    :label="item.text"
                    :value="item.value"
                />
            </KsSelect>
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
                                    <span v-if="item.message" class="revision-option-message" :title="item.message">{{ item.message }}</span>
                                    <span v-if="item.updatedBy" class="revision-timestamp">{{ item.updatedBy }}</span>
                                    <span class="revision-timestamp">{{ item.timestamp }}</span>
                                </div>
                                <Delete
                                    data-test="revisions-delete-left"
                                    @mousedown.stop.prevent
                                    @click.stop.prevent="onDelete(item.value)"
                                    v-if="canDelete && item.value !== undefined && currentRevision !== item.value"
                                />
                            </KsOption>
                        </KsSelect>
                        <KsButtonGroup>
                            <KsButton
                                :icon="Restore"
                                :disabled="revisionLeft === currentRevision || isLoadingRevisions || revisionLeftText === undefined"
                                @click="restoreRevision(revisionLeft, revisionLeftText)"
                                data-testid="restore-left"
                            >
                                <span class="revision-restore-label">&nbsp;{{ $t("restore") }}</span>
                            </KsButton>
                        </KsButtonGroup>
                    </div>
                    <div class="revision-crud-info">
                        <slot name="crud" :revision="revisionLeft" />
                    </div>
                </div>
                <p v-if="revisionMessage(revisionLeft)" class="revision-message" data-testid="revision-message-left">
                    {{ revisionMessage(revisionLeft) }}
                </p>
            </div>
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
                                    <span v-if="item.message" class="revision-option-message" :title="item.message">{{ item.message }}</span>
                                    <span v-if="item.updatedBy" class="revision-timestamp">{{ item.updatedBy }}</span>
                                    <span class="revision-timestamp">{{ item.timestamp }}</span>
                                </div>
                                <Delete
                                    data-test="revisions-delete-right"
                                    @mousedown.stop.prevent
                                    @click.stop.prevent="onDelete(item.value)"
                                    v-if="canDelete && item.value !== undefined && currentRevision !== item.value"
                                />
                            </KsOption>
                        </KsSelect>
                        <KsButtonGroup>
                            <KsButton
                                :icon="Restore"
                                :disabled="revisionRight === currentRevision || isLoadingRevisions || revisionRightText === undefined"
                                @click="restoreRevision(revisionRight, revisionRightText)"
                                data-testid="restore-right"
                            >
                                <span class="revision-restore-label">&nbsp;{{ $t("restore") }}</span>
                            </KsButton>
                        </KsButtonGroup>
                    </div>
                    <div class="revision-crud-info">
                        <slot name="crud" :revision="revisionRight" />
                    </div>
                </div>
                <p v-if="revisionMessage(revisionRight)" class="revision-message" data-testid="revision-message-right">
                    {{ revisionMessage(revisionRight) }}
                </p>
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
    import Restore from "vue-material-design-icons/Restore.vue"
    import Delete from "vue-material-design-icons/Delete.vue"
    import CircleOpacity from "vue-material-design-icons/CircleOpacity.vue"
    import {KsEditor} from "@kestra-io/design-system"
    import {useEditorBindings} from "../../composables/useEditorBindings"
    import {date as dateFilter} from "../../utils/filters"

    import {useToast} from "../../utils/toast"
    import {useFlowStore} from "../../stores/flow"

    const flowStore = useFlowStore()

    const editorBindings = useEditorBindings()

    export interface Revision {
        revision: number;
        updated?: string;  // ISO datetime string
        source?: string;
        draft?: boolean;
        updatedBy?: string;
        message?: string;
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
        {value: true, text: t("side-by-side")},
        {value: false, text: t("line-by-line")},
    ]

    const emit = defineEmits<{
        restore: [source: string, revision: number],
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

    function revisionMessage(revision: number | undefined) {
        return sortedRevisions.value.find(rev => rev.revision === revision)?.message
    }

    function restoreRevision(revision: number | undefined, revisionSource: string | undefined) {
        if (revision === undefined || revisionSource === undefined) return

        toast.confirm(t("restore confirm", {revision}), () => {
            emit("restore", revisionSource, revision)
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
            .map(({revision, updated, draft, updatedBy, message}) => {
                const isCurrent = currentRevisionWithSource.value.revision === revision
                return {
                    value: revision,
                    revision: revision,
                    timestamp: formatTimestamp(updated),
                    isCurrent: isCurrent,
                    isDraft: draft === true,
                    updatedBy,
                    message,
                    text: formatRevisionText(revision),
                }
            })
    }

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
    .revision-actions {
        display: flex;
        justify-content: flex-end;
    }

    .revision {
        display: flex;
        flex-direction: column;
        height: 100%;
    }

    .ks-editor {
        flex: 1;
        margin-top: var(--ks-spacing-1);
        padding-bottom: 1rem;

    }

    .revision-grid {
        display: grid;
        grid-template-columns: repeat(2, minmax(0, 1fr));
        margin-right: var(--ks-spacing-6);
        margin-bottom: var(--ks-spacing-2);
    }
    .revision-grid-col {
        min-width: 0;
    }

    .revision-select-row {
        display: flex;
        align-items: center;
        flex-wrap: wrap;
        gap: 0.25rem 0.5rem;
    }

    .revision-select {
        display: flex;
        gap: 0.5rem;
        align-items: center;
        flex-shrink: 0;

        & > div {
            &:first-child {
                min-width: 150px;
                width: 100%;
            }
        }
    }

    .revision-crud-info {
        width: calc(100% - var(--ks-spacing-4));
        margin-right: var(--ks-spacing-4);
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

    .revision-number {
        font-weight: 500;
    }

    .display-select {
        width: 10%;
        margin-bottom: var(--ks-spacing-4);
    }
    .revision-restore-label {
        display: none;
        @media (min-width: 992px) {
            display: inline-block;
        }
    }
    .revision-loading {
        text-align: center;
        padding: var(--ks-spacing-5);
    }
    .revision-option-message {
        max-width: 320px;
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
        color: var(--ks-text-secondary);
    }

    .revision-message {
        margin: var(--ks-spacing-1) var(--ks-spacing-4) 0 0;
        color: var(--ks-text-secondary);
        font-size: var(--ks-font-size-sm);
        white-space: pre-line;
        overflow-wrap: anywhere;
    }

    .revision-timestamp {
        color: var(--ks-text-muted);
        font-size: var(--ks-font-size-sm);
        text-align: right;
        flex-shrink: 0;
    }
</style>
