import {ref} from "vue"
import {apiUrl} from "override/utils/route"
import * as Utils from "../utils/utils"
import {useClient, type PagedResultsNamespace} from "@kestra-io/kestra-sdk"
import * as NamespaceAPI from "@kestra-io/kestra-sdk/namespaces"
import * as FlowsAPI from "@kestra-io/kestra-sdk/flows"
import * as KvAPI from "@kestra-io/kestra-sdk/kv"
import * as FilesAPI from "@kestra-io/kestra-sdk/files"
import * as SecretsAPI from "@kestra-io/kestra-sdk/secrets"
import type {KestraRequestOptions} from "../utils/kestraHttp"

export {PagedResultsNamespace}

function base(namespace: string) {
    return `${apiUrl()}/namespaces/${namespace}`
}

const slashPrefix = (path: string) => (path.startsWith("/") ? path : `/${path}`)

// The latest revision of each file an editor has open, so a save can tell that the file was saved from elsewhere in between.
const openedFileRevisions = new Map<string, number | undefined>()

const fileKey = (payload: {namespace: string; path: string}) => `${payload.namespace}:${slashPrefix(payload.path)}`
export const safePath = (path: string) => encodeURIComponent(path).replace(/%2F/g, "/")
export const VALIDATE = {validateStatus: (status: number) => status === 200 || status === 404}

export const useBaseNamespacesStore = () => {
    const namespace = ref<any>(undefined)
    const inheritedSecrets = ref<any>(undefined)
    const inheritedKVs = ref<any>(undefined)
    const inheritedKVModalVisible = ref(false)
    const addKvModalVisible = ref(false)
    const autocomplete = ref<string[]>()
    const existing = ref(true)

    const axios = useClient()

    let latestAutocomplete = 0

    async function loadAutocomplete(options?: {q?: string, ids?: string[], existingOnly?: boolean}) {
        const current = ++latestAutocomplete
        const response = await NamespaceAPI.autocompleteNamespaces({existingOnly: false, ...options})
        if (current === latestAutocomplete) {
            autocomplete.value = response
        }
        return response
    }

    async function search(options: {commit?: boolean, sort?: string, [key: string]: any}): Promise<PagedResultsNamespace> {
        const {commit: _commit, sort, ...rest} = options

        const data = await NamespaceAPI.searchNamespaces({...rest, sort: sort ? [sort] : undefined})
        return data
    }

    // A missing namespace is reported through `existing` below, so it must not also toast.
    const expectNotFound: KestraRequestOptions = {ignoreNotFound: true}

    let latestLoad = 0

    async function load(id: string) {
        const current = ++latestLoad
        let data: any
        try{
            data = await NamespaceAPI.loadNamespace({id}, expectNotFound)
        }catch (e: any) {
            if (e.status === 404) {
                // A load the user has navigated away from must not report its absence for the
                // namespace they are on, the same way a superseded search is dropped in
                // `stores/logs.ts`.
                if (current === latestLoad) existing.value = false
                return null
            }
            throw e
        }

        if (current !== latestLoad) return data

        namespace.value = data
        existing.value = true

        return namespace.value
    }

    async function update(_: {route: any, payload: any}) {
        // NOOP IN OSS
    }

    async function loadDependencies(options: {namespace: string}) {
        const data = await FlowsAPI.flowDependenciesFromNamespace(options)
        return {data}
    }

    async function kvsList(item: {id: string}) {
        const data = await KvAPI.listAllKeys({filters: [{field: "namespace", operation: "EQUALS", value: item.id}] as any})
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

    async function createKv(payload: {namespace: string; key: string; value: any; contentType: string; description: string; ttl?: string}) {
        await KvAPI.setKeyValue(
            {namespace: payload.namespace, key: payload.key, body: payload.value},
            {headers: {"Content-Type": payload.contentType, "description": payload.description, "ttl": payload.ttl}} as any,
        )
    }

    async function deleteKv(payload: {namespace: string; key: string}) {
        await KvAPI.deleteKeyValue(payload)
    }

    async function deleteKvs(payload: {namespace: string; request: any}) {
        await KvAPI.deleteKeyValues({namespace: payload.namespace, ...payload.request})
    }

    async function loadInheritedSecrets({id, commit: shouldCommit}: {id: string; commit: boolean | undefined; [key: string]: any}): Promise<Record<string, string[]>> {
        let data: Record<string, string[]>
        try {
            data = await NamespaceAPI.inheritedSecrets({namespace: id})
        } catch (e: any) {
            if (e.status === 404) {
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

    async function listSecrets({id}: {id: string; commit: boolean | undefined; [key: string]: any}): Promise<{total: number, results: {key: string, description?: string, tags?: {key: string, value: string}[]}[], readOnly?: boolean}> {
        try {
            const data = await SecretsAPI.listSecrets({filters: [{field: "namespace", operation: "EQUALS", value: id}] as any}) as any
            return data
        } catch (e: any) {
            if (e.status === 404) return {total: 0, results: [], readOnly: false}
            throw e
        }
    }

    async function usableSecrets(this: ReturnType<typeof useBaseNamespacesStore>, id: string): Promise<string[]> {
        return [
            ...Object.values((await this.loadInheritedSecrets({id, commit: false})) ?? {}).flat(),
            ...(await this.listSecrets({id, commit: false})).results.map(({key}) => key),
        ]
    }

    async function createSecrets(_: {namespace: string; secret: any}) {
        // NOOP IN OSS
    }

    async function patchSecret(_: {namespace: string; secret: any}) {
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

    async function readDirectory<T>(payload: {namespace: string; path?: string}): Promise<T[]> {
        try {
            const data = await FilesAPI.listNamespaceDirectoryFiles(payload)
            return (data ?? []) as unknown as T[]
        } catch (e: any) {
            if (e.status === 404) {
                const notFoundError: any = new Error("Directory not found")
                notFoundError.status = 404
                throw notFoundError
            }
            throw e
        }
    }

    async function createFile(payload: {namespace: string; path: string; content: string}) {
        const DATA = new FormData()
        const BLOB = new Blob([payload.content], {type: "text/plain"})
        DATA.append("fileContent", BLOB)

        const URL = `${base(payload.namespace)}/files?path=${slashPrefix(safePath(payload.path))}`
        // Don't set Content-Type - the browser must generate the multipart boundary itself.
        await axios.post(URL, Utils.toFormData(DATA))

        // a save from this page makes its own revision the one the open editor is based on
        if (openedFileRevisions.has(fileKey(payload))) {
            await trackFileRevision(payload)
        }
    }

    async function fileRevisions(payload: {namespace: string; path: string}): Promise<{revision: number}[]> {
        if (!payload.path) return []

        try {
            return await FilesAPI.fileRevisions(payload) as unknown as {revision: number}[]
        } catch (e: any) {
            console.error(e.message ?? "File not found")
            return []
        }
    }

    async function latestFileRevision(payload: {namespace: string; path: string}): Promise<number | undefined> {
        const revisions = (await fileRevisions(payload)).flatMap(({revision}) => revision === undefined ? [] : [revision])
        return revisions.length ? Math.max(...revisions) : undefined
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
        return await FilesAPI.fileMetadatas(payload)
    }

    async function readFile(payload: {namespace: string; path: string, revision?: number}): Promise<{content?: string, notFound?: boolean, error?: string}> {
        if (!payload.path) return {error: "Path is required"}

        try {
            const blob = await FilesAPI.fileContent(payload)
            return {content: await blob.text() ?? ""}
        } catch (e: any) {
            if (e.status === 404) {
                return {notFound: true, error: e.message ?? "File not found"}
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
        await FilesAPI.moveFileDirectory({namespace: payload.namespace, from: payload.old, to: payload.new})
    }

    /**
     * Unlike {@link moveFileDirectory}, this suppresses the global error toast: the rename caller
     * reports the failure itself, and the two together left a persistent raw
     * "Internal Server Error" alongside the friendly one.
     */
    async function renameFileDirectory(payload: {namespace: string; old: string; new: string}) {
        await FilesAPI.moveFileDirectory(
            {namespace: payload.namespace, from: payload.old, to: payload.new},
            {showMessageOnError: false} as Parameters<typeof FilesAPI.moveFileDirectory>[1],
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
