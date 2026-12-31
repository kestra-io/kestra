import {ref} from "vue"
import {apiUrl} from "override/utils/route"
import * as Utils from "../utils/utils"
import {useClient, type ApiSecretListResponseApiSecretMeta, type FileAttributes, type KvEntry, type Namespace, type PagedResultsNamespace, type QueryFilter} from "@kestra-io/kestra-sdk"
import * as NamespaceAPI from "@kestra-io/kestra-sdk/namespaces"
import * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import * as KvAPI from "@kestra-io/kestra-sdk/kv"
import * as FilesAPI from "@kestra-io/kestra-sdk/files"
import * as SecretsAPI from "@kestra-io/kestra-sdk/secrets"
import {handled, handledIf, type KestraHttpError} from "../utils/kestraHttp"
import {latestRequest} from "../utils/latestRequest"

export {PagedResultsNamespace}

type NamespaceSearchParameters = NonNullable<Parameters<typeof NamespaceAPI.searchNamespaces>[0]>
export type NamespaceSearchOptions = Omit<NamespaceSearchParameters, "sort"> & {commit?: boolean; sort?: string}
type DeleteKvsRequest = Omit<Parameters<typeof KvAPI.deleteKeyValues>[0], "namespace">

function base(namespace: string) {
    return `${apiUrl()}/namespaces/${namespace}`
}

const slashPrefix = (path: string) => (path.startsWith("/") ? path : `/${path}`)
export const safePath = (path: string) => encodeURIComponent(path).replace(/%2F/g, "/")
export const VALIDATE = {validateStatus: (status: number) => status === 200 || status === 404}

// The server picks a file's next revision without locking, so two overlapping saves of one file can record a revision that was never stored.
const pendingFileSaves = new Map<string, {content: string; save: Promise<void>; settled: Promise<void>}>()

// The latest revision of each file an editor has open, so a save can tell that the file was saved from elsewhere in between.
const openedFileRevisions = new Map<string, number | undefined>()

const fileKey = (payload: {namespace: string; path: string}) => `${payload.namespace}:${slashPrefix(payload.path)}`

export const useBaseNamespacesStore = () => {
    const namespace = ref<Namespace | undefined>(undefined)
    const inheritedSecrets = ref<Record<string, string[]> | undefined>(undefined)
    const inheritedKVs = ref<KvEntry[] | undefined>(undefined)
    const inheritedKVModalVisible = ref(false)
    const addKvModalVisible = ref(false)
    const autocomplete = ref<string[]>()
    const existing = ref(true)

    const axios = useClient()

    const startAutocomplete = latestRequest()

    async function loadAutocomplete(options?: {q?: string, ids?: string[], existingOnly?: boolean}) {
        const isLatest = startAutocomplete()
        const response = await NamespaceAPI.autocompleteNamespaces({existingOnly: false, ...options})
        if (isLatest()) {
            autocomplete.value = response
        }
        return response
    }

    async function search(options: NamespaceSearchOptions): Promise<PagedResultsNamespace> {
        const {commit: _commit, sort, ...rest} = options

        const data = await NamespaceAPI.searchNamespaces({...rest, sort: sort ? [sort] : undefined})
        return data
    }

    const startLoad = latestRequest()

    async function load(id: string) {
        const isLatest = startLoad()
        let data: Namespace
        try {
            data = await NamespaceAPI.loadNamespace({id})
        }catch (e: unknown) {
            if ((e as KestraHttpError).status === 404) {
                handled(e)
                // A load the user has navigated away from must not report its absence for the
                // namespace they are on, the same way a superseded search is dropped in
                // `stores/logs.ts`.
                if (isLatest()) existing.value = false
                return null
            }
            throw e
        }

        if (!isLatest()) return data

        namespace.value = data
        existing.value = true

        return namespace.value
    }

    async function update(_: {route: unknown, payload: unknown}) {
        // NOOP IN OSS
    }

    async function loadDependencies(options: {namespace: string}) {
        const data = await FlowsAPI.flowDependenciesFromNamespace(options)
        return {data}
    }

    async function kvsList(item: {id: string}) {
        const filters: QueryFilter[] = [{field: "namespace", operation: "EQUALS", value: item.id}]
        const data = await KvAPI.listAllKeys({filters})
        return data?.results
    }

    async function kv(payload: {namespace: string; key: string}) {
        return KvAPI.keyValue(payload)
    }

    /** The KV detail as its raw response body: `parseAs: "text"` yields the string, though the SDK still types it as the parsed detail. */
    async function kvBody(payload: {namespace: string; key: string}): Promise<string> {
        const body: unknown = await KvAPI.keyValue(payload, {parseAs: "text"})
        return typeof body === "string" ? body : JSON.stringify(body)
    }

    async function loadInheritedKVs(id: string) {
        inheritedKVs.value = await KvAPI.listKeysWithInheritence({namespace: id})
    }

    async function createKv(payload: {namespace: string; key: string; value: string; contentType: string; description: string; ttl?: string}) {
        // The generated SDK omits these headers from its options type because they are absent from the OpenAPI spec.
        const headers = {"Content-Type": payload.contentType, "description": payload.description, ...(payload.ttl ? {ttl: payload.ttl} : {})}
        await KvAPI.setKeyValue(
            {namespace: payload.namespace, key: payload.key, body: payload.value},
            {headers} as NonNullable<Parameters<typeof KvAPI.setKeyValue>[1]>,
        )
    }

    async function deleteKv(payload: {namespace: string; key: string}) {
        await KvAPI.deleteKeyValue(payload)
    }

    async function deleteKvs(payload: {namespace: string; request: DeleteKvsRequest}) {
        await KvAPI.deleteKeyValues({namespace: payload.namespace, ...payload.request})
    }

    async function loadInheritedSecrets({id, commit: shouldCommit}: {id: string; commit: boolean | undefined; [key: string]: unknown}): Promise<Record<string, string[]>> {
        let data: Record<string, string[]>
        try {
            data = await NamespaceAPI.inheritedSecrets({namespace: id})
        } catch (e: unknown) {
            if ((e as KestraHttpError).status === 404) {
                handled(e)
                data = {[id]: []}
            } else {
                throw e
            }
        }
        if (shouldCommit !== false) {
            inheritedSecrets.value = data
        }
        return data
    }

    async function listSecrets({id}: {id: string; commit: boolean | undefined; [key: string]: unknown}): Promise<ApiSecretListResponseApiSecretMeta> {
        try {
            const filters: QueryFilter[] = [{field: "namespace", operation: "EQUALS", value: id}]
            const data = await SecretsAPI.listSecrets({filters})
            return data
        } catch (e: unknown) {
            if ((e as KestraHttpError).status === 404) {
                handled(e)
                return {total: 0, results: [], readOnly: false}
            }

            throw e
        }
    }

    async function usableSecrets(
        this: {loadInheritedSecrets: typeof loadInheritedSecrets; listSecrets: typeof listSecrets},
        id: string,
    ): Promise<string[]> {
        return [
            ...Object.values((await this.loadInheritedSecrets({id, commit: false})) ?? {}).flat(),
            ...(await this.listSecrets({id, commit: false})).results.map(({key}) => key),
        ]
    }

    async function createSecrets(_: {namespace: string; secret: unknown}) {
        // NOOP IN OSS
    }

    async function patchSecret(_: {namespace: string; secret: unknown}) {
        // NOOP IN OSS
    }

    async function deleteSecrets(_: {namespace: string; key: string}) {
        // NOOP IN OSS
    }

    async function loadInheritedVariables(_: {id: string, commit?: boolean}) {
        // NOOP IN OSS
    }

    async function createDirectory(payload: {namespace: string; path: string}) {
        await FilesAPI.createNamespaceDirectory(payload)
    }

    async function readDirectory(payload: {namespace: string; path?: string}): Promise<FileAttributes[]> {
        try {
            // A directory removed server-side is handled by the caller (see fileExplorer loadNodes), so its 404 must not toast.
            const data = await FilesAPI.listNamespaceDirectoryFiles(payload)
            return data ?? []
        } catch (e: unknown) {
            if ((e as KestraHttpError).status === 404) {
                handled(e)
                const notFoundError = new Error("Directory not found") as KestraHttpError
                notFoundError.status = 404
                throw notFoundError
            }
            throw e
        }
    }

    function createFile(payload: {namespace: string; path: string; content: string}): Promise<void> {
        const key = fileKey(payload)
        const pending = pendingFileSaves.get(key)
        if (pending?.content === payload.content) {
            return pending.save
        }
        const save = (pending?.settled ?? Promise.resolve())
            .then(() => postFile(payload))
            // a save from this page makes its own revision the one the open editor is based on
            .then(() => openedFileRevisions.has(key) ? trackFileRevision(payload) : undefined)
        const settled = save.then(() => undefined, () => undefined)
        pendingFileSaves.set(key, {content: payload.content, save, settled})
        settled.then(() => {
            if (pendingFileSaves.get(key)?.settled === settled) {
                pendingFileSaves.delete(key)
            }
        })
        return save
    }

    async function postFile(payload: {namespace: string; path: string; content: string}) {
        const DATA = new FormData()
        const BLOB = new Blob([payload.content], {type: "text/plain"})
        DATA.append("fileContent", BLOB)

        const URL = `${base(payload.namespace)}/files?path=${slashPrefix(safePath(payload.path))}`
        // Don't set Content-Type - the browser must generate the multipart boundary itself.
        await axios.post(URL, Utils.toFormData(DATA))
    }

    async function fileRevisions(payload: {namespace: string; path: string}): Promise<{revision: number}[]> {
        if (!payload.path) return []

        try {
            const revisions = await FilesAPI.fileRevisions(payload)
            return revisions.flatMap(({revision}) => revision === undefined ? [] : [{revision}])
        } catch (e: unknown) {
            console.error(e instanceof Error ? e.message : "File not found")
            return []
        }
    }

    async function latestFileRevision(payload: {namespace: string; path: string}): Promise<number | undefined> {
        const revisions = await fileRevisions(payload)
        return revisions.length ? Math.max(...revisions.map(({revision}) => revision)) : undefined
    }

    /** Remembers the latest revision of a file as the one its editor is based on. Call it before reading the content, so a save landing in between is still reported. */
    async function trackFileRevision(payload: {namespace: string; path: string}): Promise<void> {
        openedFileRevisions.set(fileKey(payload), await latestFileRevision(payload))
    }

    /** Whether the file has a newer revision than the one its editor is based on, which a save would overwrite. */
    async function isFileOutdated(payload: {namespace: string; path: string}): Promise<boolean> {
        const opened = openedFileRevisions.get(fileKey(payload))
        if (opened === undefined) return false

        const latest = await latestFileRevision(payload)
        return latest !== undefined && latest > opened
    }

    async function fileMetadata(payload: {namespace: string; path: string}) {
        // A file removed server-side (e.g. by a delete-sync) is reported by the caller, so its 404 must not also toast.
        return await FilesAPI.fileMetadatas(payload).catch((e: unknown) => {
            handledIf(e, [404])
            throw e
        })
    }

    async function readFile(payload: {namespace: string; path: string, revision?: number}): Promise<{content?: string, notFound?: boolean, error?: string}> {
        if (!payload.path) return {error: "Path is required"}

        try {
            // `notFound` below reports a removed file, so its 404 must not also raise the global toast.
            const blob = await FilesAPI.fileContent(payload)
            return {content: await blob.text() ?? ""}
        } catch (e: unknown) {
            if ((e as KestraHttpError).status === 404) {
                handled(e)
                return {notFound: true, error: e instanceof Error ? e.message : "File not found"}
            }
            throw e
        }
    }

    async function searchFiles(payload: {namespace: string; query: string}) {
        return await FilesAPI.searchNamespaceFiles({namespace: payload.namespace, q: payload.query}) ?? []
    }

    /** Sent as a File, not a Blob: the server unpacks only a part named `*.zip`, and a Blob arrives as `filename="blob"`. */
    async function importFileDirectory(payload: {namespace: string; path: string; file: File}) {
        const DATA = new FormData()
        DATA.append("fileContent", payload.file, payload.file.name)

        const URL = `${base(payload.namespace)}/files?path=${slashPrefix(safePath(payload.path))}`
        // Don't set Content-Type - the browser must generate the multipart boundary itself.
        await axios.post(URL, DATA)
    }

    async function moveFileDirectory(payload: {namespace: string; old: string; new: string}) {
        await FilesAPI.moveFileDirectory({namespace: payload.namespace, from: safePath(payload.old), to: safePath(payload.new)})
    }

    /**
     * Unlike {@link moveFileDirectory}, this suppresses the global error toast: the rename caller
     * reports the failure itself, and the two together left a persistent raw
     * "Internal Server Error" alongside the friendly one.
     */
    async function renameFileDirectory(payload: {namespace: string; old: string; new: string}) {
        await FilesAPI.moveFileDirectory(
            {namespace: payload.namespace, from: safePath(payload.old), to: safePath(payload.new)},
        )
    }

    async function deleteFileDirectory(payload: {namespace: string; path: string}) {
        await FilesAPI.deleteFileDirectory(payload)
    }

    async function exportFileDirectory(payload: {namespace: string}) {
        const URL = `${base(payload.namespace)}/files/export`
        const request = await axios.get(URL)

        const name = payload.namespace + "_files.zip"
        Utils.downloadUrl(request.request?.responseURL ?? "", name)
    }

    return {
        autocomplete,
        loadAutocomplete,
        search,
        load,
        update,
        loadDependencies,
        existing,
        namespace,
        inheritedSecrets,
        inheritedKVModalVisible,
        addKvModalVisible,
        kvsList,
        kv,
        kvBody,
        loadInheritedKVs,
        inheritedKVs,
        createKv,
        deleteKv,
        deleteKvs,
        loadInheritedSecrets,
        listSecrets,
        usableSecrets,
        createSecrets,
        patchSecret,
        deleteSecrets,
        loadInheritedVariables,
        createDirectory,
        readDirectory,
        saveOrCreateFile: createFile,
        fileMetadata,
        readFile,
        fileRevisions,
        trackFileRevision,
        isFileOutdated,
        searchFiles,
        importFileDirectory,
        moveFileDirectory,
        renameFileDirectory,
        deleteFileDirectory,
        exportFileDirectory,
    }
}
