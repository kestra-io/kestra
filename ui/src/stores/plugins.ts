import {defineStore} from "pinia"
import {ref, shallowRef, shallowReactive, computed, toRaw, nextTick, markRaw} from "vue"
import {trackPluginDocumentationView} from "../utils/tabTracking"
import {apiUrlWithoutTenants} from "override/utils/route"
import semver from "semver"
import {API_URL} from "./api"
import InitialFlowSchema from "./flow-schema.json" with {type: "json"}
import {isEntryAPluginElementPredicate, latestVersionEntries, type Plugin, type PluginElement, type PluginIconMap} from "../utils/pluginUtils"
import type {JSONSchema} from "../components/plugins/schema/utils/schemaUtils"
import {useClient, type PluginArtifact, type PluginControllerApiTriggerPlugin, type PluginInstallJob} from "@kestra-io/kestra-sdk"
import * as PluginsAPI from "@kestra-io/kestra-sdk/plugins"
import {handledIf} from "../utils/kestraHttp"
import {inflateCompactSchema} from "../utils/compactSchema"

export type {PluginArtifact, PluginInstallJob, PluginInstallJobArtifactProgress as ArtifactProgress} from "@kestra-io/kestra-sdk"

export interface PluginAutoInstallDetectResult {
    enabled: boolean;
    missingTypes: string[];
    artifacts: PluginArtifact[];
}

export interface PluginComponent {
    icon?: string;
    cls?: string;
    title?: string;
    deprecated?: boolean;
    version?: string;
    description?: string;
    properties?: Record<string, unknown>;
    schema: JSONSchema;
    markdown?: string;
}

export type {Plugin} from "../utils/pluginUtils"
/** What the endpoint sends: the generated type, which misses that `description` and `deprecated` are `null` when unset. */
type ApiTriggerPlugin = Omit<PluginControllerApiTriggerPlugin, "description" | "deprecated"> & {
    description?: string | null;
    deprecated?: boolean | null;
}

/**
 * A trigger of the catalog. The generated type leaves every field optional, but the backend always sends the
 * identifying ones, and `listTriggers` only returns entries that have them.
 * `pluginTitle` is the owning plugin's (or subgroup's) declared, correctly-cased title (for example "MongoDB"
 * or "Debezium MongoDB"), resolved server-side from the plugin's own metadata rather than guessed from the
 * class package, and `pluginGroupTitle` is the manifest title (for example "NATS" for every NATS subgroup), the
 * disambiguation fallback for when `pluginTitle` itself resolves to a bare package segment.
 */
export type TriggerPluginDto = ApiTriggerPlugin & Required<Pick<ApiTriggerPlugin, "type" | "name" | "pluginTitle" | "group">>

function isTriggerPluginDto(trigger: ApiTriggerPlugin): trigger is TriggerPluginDto {
    return Boolean(trigger.type && trigger.name && trigger.pluginTitle && trigger.group)
}

interface LoadOptions {
    cls: string;
    version?: string;
    all?: boolean;
    commit?: boolean;
    hash?: number;
}

export interface JsonSchemaDef {
    [key: string]: unknown;
    $ref?: string;
    allOf?: JsonSchemaDef[];
    anyOf?: JsonSchemaDef[];
    oneOf?: JsonSchemaDef[];
    type?: string;
    required?: string[];
    items?: JsonSchemaDef;
    properties?: Record<string, JsonSchemaDef>;
    definitions?: Record<string, JsonSchemaDef>;
}

export interface RootJsonSchema extends JsonSchemaDef {
    $ref: string;
    definitions: Record<string, JsonSchemaDef>;
}

/** The schema types whose tasks and triggers are served as `$stub` definitions, completed per type on demand. */
const STUBBED_SCHEMA_TYPES = ["flow", "task", "trigger"]
const OUTDATED_RELOAD_DELAY = 30_000

interface StubDefinition {
    $stub?: boolean;
    properties?: {type?: {const?: string; enum?: string[]}};
}

function stubbedTypes(definitions: object | undefined): Set<string> {
    return new Set((Object.values(definitions ?? {}) as StubDefinition[])
        .filter(definition => definition.$stub)
        .flatMap(definition => definition.properties?.type?.enum ?? definition.properties?.type?.const ?? []))
}

export function removeRefPrefix(refStr?: string): string {
    return refStr?.replace(/^#\/definitions\//, "") ?? ""
}

export interface PluginIconData {
    flowable: boolean;
    monochrome: boolean;
    hasIcon: boolean;
    iconUrl?: string;
    hash?: string;
}

interface RawPluginIcon {
    icon: string | null;
    flowable: boolean;
    monochrome?: boolean;
    hash?: string;
}

// Bulk indexes carry icon metadata only; `hash` is set exactly when the class has an icon, whose bytes are
// then fetched per class from `/plugins/icons/{cls}/icon.svg`.
function toPluginIconData(raw: RawPluginIcon): PluginIconData {
    return {
        flowable: raw.flowable,
        monochrome: raw.monochrome ?? false,
        hasIcon: raw.icon != null || raw.hash != null,
        hash: raw.hash,
    }
}

function toPluginIconDataMap(raw: Record<string, RawPluginIcon> | undefined): Record<string, PluginIconData> {
    return Object.fromEntries(
        Object.entries(raw ?? {}).map(([cls, icon]) => [cls, toPluginIconData(icon)]),
    )
}

// The group index holds an entry for every group and subgroup, iconless ones included. Callers treat any entry as
// "this group has an icon", so keeping the iconless ones would render the generic icon instead of letting
// TaskIcon fall through to its lazy lookup and the ecosystem catalog.
function toGroupIconDataMap(raw: Record<string, RawPluginIcon> | undefined): Record<string, PluginIconData> {
    return Object.fromEntries(
        Object.entries(raw ?? {})
            .filter(([, icon]) => icon.icon != null || icon.hash != null)
            .map(([cls, icon]) => [cls, toPluginIconData(icon)]),
    )
}

function usePluginsIcons() {
    const iconsLoaded = ref(false)

    const apiIcons = ref<Record<string, PluginIconData>>({})
    const pluginsIcons = ref<Record<string, PluginIconData>>({})
    const iconsPromiseLocal = ref<Promise<Record<string, PluginIconData>>>()
    const iconRequests = new Map<string, Promise<PluginIconData | undefined>>()
    const axios = useClient()

    const icons = computed(() => {
        return {
            ...pluginsIcons.value,
            ...apiIcons.value,
        }
    })

    function fetchIcons() {
        if (iconsLoaded.value) {
            return Promise.resolve(icons.value)
        }

        if (iconsPromiseLocal.value) {
            return iconsPromiseLocal.value
        }

        iconsPromiseLocal.value =
            axios.get<Record<string, RawPluginIcon>>(`${apiUrlWithoutTenants()}/plugins/icons`, {}).then(response => {
                pluginsIcons.value = toPluginIconDataMap(response.data)
                iconsLoaded.value = true
                return icons.value
            }).catch(() => {
                // rejected request -> try again
                iconsPromiseLocal.value = undefined
                return icons.value
            })

        return iconsPromiseLocal.value
    }

    function probeImageExists(url: string): Promise<boolean> {
        return new Promise(resolve => {
            const img = new Image()
            img.onload = () => resolve(true)
            img.onerror = () => resolve(false)
            img.src = url
        })
    }

    function loadEcosystemIcon(cls: string): Promise<PluginIconData | undefined> {
        const url = `${API_URL}/v1/plugins/icons/${encodeURIComponent(cls)}`
        return probeImageExists(url).then(exists => {
            if (!exists) {
                return undefined
            }
            const icon: PluginIconData = {flowable: false, monochrome: false, hasIcon: true, iconUrl: url}
            apiIcons.value = {...apiIcons.value, [cls]: icon}
            return icon
        })
    }

    function loadIcon(cls: string): Promise<PluginIconData | undefined> {
        const cached = icons.value[cls]
        if (cached) {
            return Promise.resolve(cached)
        }

        const pending = iconRequests.get(cls)
        if (pending) {
            return pending
        }

        const localLookup = () => iconsLoaded.value
            ? Promise.resolve(undefined)
            : axios.get<{icon: RawPluginIcon | null}>(`${apiUrlWithoutTenants()}/plugins/icons/${encodeURIComponent(cls)}`)
                .then(response => {
                    const raw = response.data.icon
                    if (!raw) {
                        return undefined
                    }
                    const icon = toPluginIconData(raw)
                    pluginsIcons.value = {...pluginsIcons.value, [cls]: icon}
                    return icon
                })
                .catch(() => undefined)

        // A bulk fetch in flight (the topology asks for one on mount) answers most classes, so
        // wait for it instead of racing it with one request per rendered node.
        const catalogPending = !iconsLoaded.value ? iconsPromiseLocal.value : undefined

        const request = (catalogPending ? catalogPending.then(() => icons.value[cls] ?? localLookup()) : localLookup())
            .then(icon => icon ?? loadEcosystemIcon(cls))
            .finally(() => iconRequests.delete(cls))

        iconRequests.set(cls, request)
        return request
    }

    return {
        icons,
        iconsLoaded,
        fetchIcons,
        loadIcon,
    }
}

export const usePluginsStore = defineStore("plugins", () => {
    const axios = useClient()

    const plugin = ref<PluginComponent>()
    const versions = ref<Record<string, string[]>>({})
    const plugins = ref<Plugin[]>()
    const latestPlugins = computed<Plugin[]>(() => latestVersionEntries(plugins.value ?? []))

    const pluginsDocumentation = ref<Record<string, PluginComponent>>({})
    const editorPlugin = ref<(PluginComponent & {cls: string})>()
    // Shallow: a schema is megabytes of read-only JSON, replaced as a whole and never mutated in place.
    const schemaType = shallowRef<Record<string, RootJsonSchema>>()
    const pendingSchemaLoads = shallowReactive(new Map<string, Promise<RootJsonSchema>>())
    const forceIncludeProperties = ref<string[]>()

    const flowSchema = computed<RootJsonSchema>(() => {
        return schemaType.value?.flow ?? InitialFlowSchema
    })
    const isFlowSchemaLoading = computed(() => pendingSchemaLoads.has("flow"))
    const flowDefinitions = computed(() => {
        return flowSchema.value.definitions
    })
    const flowStubTypes = computed(() => stubbedTypes(flowDefinitions.value))
    const flowRootSchema = computed(() => {
        return flowDefinitions.value?.[removeRefPrefix(flowSchema.value.$ref)]
    })
    const flowRootProperties = computed(() => {
        return flowRootSchema.value?.properties
    })
    const allTypes = computed(() => {
        const declared = plugins.value?.flatMap(p => Object.entries(p))
            ?.filter(([key, value]) => isEntryAPluginElementPredicate(key, value))
            ?.flatMap(([, value]) => (value as PluginElement[]).map(({cls}) => cls)) ?? []
        return [...declared, ...(plugins.value?.flatMap(({aliases}) => aliases ?? []) ?? [])]
    })
    const deprecatedTypes = computed(() => {
        const deprecatedPlugins = plugins.value?.flatMap(p => Object.entries(p))
            ?.filter(([key, value]) => isEntryAPluginElementPredicate(key, value))
            ?.flatMap(([, value]) => (value as PluginElement[]).filter(({deprecated}) => deprecated === true).map(({cls}) => cls)) ?? []
        return [
            ...deprecatedPlugins,
            ...(plugins.value?.flatMap(({aliases}) => aliases ?? [])) ?? [],
        ]
    })

    function resolveRef(obj: JsonSchemaDef): JsonSchemaDef {
        if (obj?.$ref) {
            return flowDefinitions.value?.[removeRefPrefix(obj.$ref)]
        }
        if (obj?.allOf) {
            const def = obj.allOf.reduce<JsonSchemaDef>((acc, item) => {
                if (item.$ref) {
                    const resolved = toRaw(flowDefinitions.value?.[removeRefPrefix(item.$ref)])
                    if (resolved?.type === "object" && resolved?.properties) {
                        acc.properties = {
                            ...acc.properties,
                            ...resolved.properties,
                        }
                    }
                }
                if (item.type === "object" && item.properties) {
                    acc.properties = {
                        ...acc.properties,
                        ...item.properties,
                    }
                }
                return acc
            }, {})
            return def
        }
        return obj
    }

    async function filteredPlugins(excludedElements: string[]) {
        await ensurePlugins()

        return (plugins.value ?? []).map(p => ({
            ...p,
            ...Object.fromEntries(excludedElements.map(e => [e, undefined])),
        })).filter(p => Object.entries(p)
                .filter(([key, value]) => isEntryAPluginElementPredicate(key, value))
                .some(([, value]) => (value as PluginElement[]).length !== 0))
    }

    async function list() {
        const response = await PluginsAPI.listPlugins() as {results: Plugin[]; total: number}
        plugins.value = response.results
        return response.results
    }

    const installedPluginTypes = ref<string[]>()
    let installedPluginTypesPending: Promise<string[]> | null = null
    async function loadInstalledPluginTypes(): Promise<string[]> {
        if (installedPluginTypes.value) return installedPluginTypes.value
        if (installedPluginTypesPending) return installedPluginTypesPending
        installedPluginTypesPending = (PluginsAPI.listPlugins() as Promise<{results: Plugin[]; total: number}>)
            .then(response => {
                installedPluginTypes.value = response.results.flatMap(p => [
                    ...Object.entries(p)
                        .filter(([key, value]) => isEntryAPluginElementPredicate(key, value))
                        .flatMap(([, value]) => (value as PluginElement[]).map(({cls}) => cls)),
                    ...(p.aliases ?? []),
                ])
                return installedPluginTypes.value
            })
            .finally(() => {
                installedPluginTypesPending = null
            })
        return installedPluginTypesPending
    }

    async function listTriggers() {
        const response = await PluginsAPI.listTriggerPlugins()
        // The triggers grid keys its cards by type, and duplicate keys corrupt Vue's keyed diff on
        // every filter change (https://github.com/kestra-io/kestra/issues/18419), so drop duplicates
        // even if the API misbehaves.
        const seen = new Set<string>()
        const triggers: ApiTriggerPlugin[] = response?.results ?? []
        return triggers.filter(isTriggerPluginDto).filter(trigger => {
            if (seen.has(trigger.type)) return false
            seen.add(trigger.type)
            return true
        })
    }

    async function listWithSubgroup() {
        const response = await PluginsAPI.pluginBySubgroups() as Plugin[]
        plugins.value = response
        return response
    }

    let pluginsPending: Promise<Plugin[]> | null = null
    async function ensurePlugins(): Promise<Plugin[]> {
        if (plugins.value) return plugins.value
        if (pluginsPending) return pluginsPending
        pluginsPending = listWithSubgroup().finally(() => {
            pluginsPending = null
        })
        return pluginsPending
    }

    async function load(options: LoadOptions) {
        if (options.cls === undefined) {
            throw new Error("missing required cls")
        }

        const id = options.version ? `${options.cls}/${options.version}` : options.cls
        // `all` returns a superset of the properties, so it gets its own key and never satisfies (or
        // gets satisfied by) a request that did not ask for it.
        const cacheKey = (options.all ? "all:" : "") + (options.hash ? options.hash + id : id)
        const cachedPluginDoc = pluginsDocumentation.value[cacheKey]
        if (cachedPluginDoc) {
            if (options.commit !== false && options.all !== true) {
                nextTick(() => {
                    plugin.value = cachedPluginDoc
                })
            }
            return cachedPluginDoc
        }

        let data: PluginComponent
        try {
            data = (options.version
                ? await PluginsAPI.pluginDocumentationFromVersion({cls: options.cls, version: options.version, all: options.all})
                : await PluginsAPI.pluginDocumentation({cls: options.cls, all: options.all})) as PluginComponent
        } catch (e: unknown) {
            handledIf(e, [404])
            throw e
        }

        if (options.commit !== false && options.all !== true) {
            plugin.value = data
        }

        pluginsDocumentation.value[cacheKey] = data

        return data
    }

    async function loadVersions(options: {cls: string; commit?: boolean}): Promise<{type: string, versions: string[]}> {
        const data = await PluginsAPI.pluginVersions({cls: options.cls}) as {type: string, versions: string[]}
        
        if (options.commit !== false) {
            versions.value[options.cls] = data.versions
        }

        return data
    }

    function lazyLoadSchemaType(options: {type: string}) {
        const loaded = schemaType.value?.[options.type]
        if(loaded) {
            return Promise.resolve(loaded)
        }

        let pending = pendingSchemaLoads.get(options.type)
        if(!pending) {
            pending = loadSchemaType(options).finally(() => pendingSchemaLoads.delete(options.type))
            pendingSchemaLoads.set(options.type, pending)
        }
        return pending
    }

    // Raw, so that reading it through the store keeps `isLoading` a ref for the components it is provided to.
    const flowSchemaLoader = markRaw({
        load: () => void lazyLoadSchemaType({type: "flow"}),
        isLoading: isFlowSchemaLoading,
    })

    function fetchSchemaType(type: string): Promise<unknown> {
        if (!STUBBED_SCHEMA_TYPES.includes(type)) {
            return PluginsAPI.schemasFromType({type: type as Parameters<typeof PluginsAPI.schemasFromType>[0]["type"]})
        }
        return axios.get(`${apiUrlWithoutTenants()}/plugins/schemas/${type}`, {params: {stubs: true}}).then(response => response.data)
    }

    function loadSchemaType(options: {type: string}) {
        return fetchSchemaType(options.type).then(data => {
            const schema = inflateCompactSchema(data as RootJsonSchema)
            schemaType.value = {...schemaType.value, [options.type]: schema}
            return schema
        })
    }

    const pendingDefinitions = new Map<string, Promise<void>>()

    /** Replaces the stubs of a task or trigger in the flow schema with its definitions. */
    function loadFlowDefinitions(type: string): Promise<void> {
        let pending = pendingDefinitions.get(type)
        if (!pending) {
            pending = fetchFlowDefinitions(type).finally(() => pendingDefinitions.delete(type))
            pendingDefinitions.set(type, pending)
        }
        return pending
    }

    let lastOutdatedReload = -Infinity

    async function fetchFlowDefinitions(type: string): Promise<void> {
        let data: Record<string, unknown>
        try {
            data = (await axios.get<Record<string, unknown>>(`${apiUrlWithoutTenants()}/plugins/schemas/definitions/${encodeURIComponent(type)}`)).data
        } catch (e: unknown) {
            handledIf(e, [404])
            throw e
        }

        const known = flowDefinitions.value
        const outdated = [...JSON.stringify(data).matchAll(/"#\/definitions\/([^"]+)"/g)]
            .some(([, name]) => !(name in known) && !(name in data))
        // A reference to a definition the schema lacks means the installed plugins changed since it was fetched.
        // Reloading stubs every type again, so web servers with different plugins would otherwise have it reload without end.
        if (outdated && Date.now() - lastOutdatedReload > OUTDATED_RELOAD_DELAY) {
            lastOutdatedReload = Date.now()
            await loadSchemaType({type: "flow"})
            return fetchFlowDefinitions(type)
        }

        const {definitions} = inflateCompactSchema({definitions: data})
        const flow = flowSchema.value
        const completed = {...flow.definitions, ...definitions} as RootJsonSchema["definitions"]
        // Publishing a type that is still a stub would make its form request it again, without end.
        if (stubbedTypes(completed).has(type)) throw new Error(`No definition completes the type ${type}.`)
        schemaType.value = {...schemaType.value, flow: {...flow, definitions: completed}}
    }

    const schemaRevision = ref(0)

    /** Reloads the schemas already fetched, after the installed plugins changed. */
    async function refreshSchemas() {
        schemaRevision.value++
        await Promise.all(Object.keys(schemaType.value ?? {}).map(type => loadSchemaType({type})))
    }

    let currentlyLoading: {cls?: string; version?: string} | undefined = undefined

    async function updateDocumentation(pluginElement?: (LoadOptions & {forceRefresh?: boolean}) | undefined) {
        if (!pluginElement?.cls || !allTypes.value.includes(pluginElement.cls)) {
            editorPlugin.value = undefined
            currentlyLoading = undefined
            return
        }

        const {cls,  version, hash, forceRefresh = false} = pluginElement

        if (currentlyLoading?.cls === cls &&
            currentlyLoading?.version === version &&
            !forceRefresh) {
            return
        }

        if (!forceRefresh &&
            editorPlugin.value?.cls === cls &&
            editorPlugin.value?.version === version) {
            return
        }

        let payload: LoadOptions = {cls, version, hash}

        if (version !== undefined) {
            if (semver.valid(version) !== null ||
                "latest" === version.toString().toLowerCase() ||
                "oldest" === version.toString().toLowerCase()
            ) {
                payload = {
                    ...payload,
                    version,
                }
            }
        }

        currentlyLoading = {
            cls,
            version,
        }

        let pluginData
        try {
            pluginData = await load(payload)
        } catch {
            // catalog-only type: no local doc until the plugin is actually installed
            editorPlugin.value = undefined
            currentlyLoading = undefined
            return
        }

        if (currentlyLoading?.cls !== cls || currentlyLoading?.version !== version) {
            return
        }

        editorPlugin.value = {
            cls,
            version,
            ...pluginData,
        }

        trackPluginDocumentationView(cls)

        forceIncludeProperties.value = Object.keys(pluginElement).filter(k => k !== "cls" && k !== "version" && k !== "forceRefresh")
    }

    const {icons, iconsLoaded, fetchIcons, loadIcon} = usePluginsIcons()

    const groupIcons = ref<PluginIconMap>({})
    let groupIconsPending: Promise<PluginIconMap> | null = null
    function ensureGroupIcons(): Promise<PluginIconMap> {
        if (Object.keys(groupIcons.value).length > 0) return Promise.resolve(groupIcons.value)
        if (groupIconsPending) return groupIconsPending
        groupIconsPending = axios.get<Record<string, RawPluginIcon>>(`${apiUrlWithoutTenants()}/plugins/icons/groups`, {})
            .then(response => {
                groupIcons.value = toGroupIconDataMap(response.data)
                return groupIcons.value
            })
            .finally(() => {
                groupIconsPending = null
            })
        return groupIconsPending
    }

    function findPluginByCls(cls: string | null | undefined): Plugin | null {
        if (!cls || !plugins.value) return null
        // A declared class, then a declared alias, then the package-prefix guess: an alias such as
        // io.kestra.plugin.fs.http.Request shares no prefix with the group that owns it.
        return findDeclaringPlugin(latestPlugins.value, cls)
            ?? findDeclaringPlugin(plugins.value, cls)
            ?? latestPlugins.value.find(p => p.subGroup && cls.startsWith(p.subGroup + "."))
            ?? null
    }

    function findDeclaringPlugin(candidates: Plugin[], cls: string): Plugin | undefined {
        const declaring = candidates.filter(p => Object.entries(p)
            .some(([key, value]) => isEntryAPluginElementPredicate(key, value) && value.some(el => el?.cls === cls)))
        if (declaring.length) return declaring.find(p => p.subGroup) ?? declaring[0]
        const aliasing = candidates.filter(p => p.aliases?.includes(cls))
        return aliasing.find(p => !p.subGroup) ?? aliasing[0]
    }

    function findPluginByName(name: string | null | undefined, subGroup?: string | null): Plugin | null {
        if (!name || !plugins.value) return null
        if (subGroup) {
            return latestPlugins.value.find(p => p.name === name && p.subGroup === subGroup) ?? null
        }
        return latestPlugins.value.find(p => p.name === name && !p.subGroup) ?? null
    }

    function sidebarPluginsFor(context: {cls?: string | null; owner?: Plugin | null}): Plugin[] {
        const all = latestPlugins.value
        let ownerGroup: string | undefined
        if (context.owner) {
            ownerGroup = context.owner.group
        } else if (context.cls) {
            ownerGroup = all.find(p =>
                (p.subGroup && context.cls!.startsWith(p.subGroup + "."))
                || context.cls!.startsWith(p.group + "."),
            )?.group
        }
        if (!ownerGroup) return all.filter(p => !p.subGroup)
        const sameGroup = all.filter(p => p.group === ownerGroup)
        const subgroups = sameGroup.filter(p => p.subGroup)
        return subgroups.length > 1 ? subgroups : sameGroup.filter(p => !p.subGroup)
    }

    async function detectMissingPlugins(flowYaml: string): Promise<PluginAutoInstallDetectResult> {
        try {
            const response = await axios.post<PluginAutoInstallDetectResult>(
                `${apiUrlWithoutTenants()}/plugins/auto-install/detect`,
                flowYaml,
                {headers: {"Content-Type": "text/plain"}},
            )
            return response.data
        } catch (e: unknown) {
            handledIf(e, [403, 404])
            throw e
        }
    }

    async function startInstall(artifacts: PluginArtifact[]): Promise<PluginInstallJob> {
        try {
            const response = await axios.post<PluginInstallJob>(
                `${apiUrlWithoutTenants()}/plugins/install`,
                artifacts,
            )
            return response.data
        } catch (e: unknown) {
            handledIf(e, [403, 404])
            throw e
        }
    }

    async function getInstallJob(jobId: string): Promise<PluginInstallJob | null> {
        try {
            const response = await axios.get<PluginInstallJob>(
                `${apiUrlWithoutTenants()}/plugins/install/${jobId}`,
            )
            return response.data
        } catch (error: unknown) {
            // The install toast counts a null as one failed poll and gives up after a few.
            handledIf(error, [403, 404])
            return null
        }
    }

    return {
        plugin,
        versions,
        plugins,
        pluginsDocumentation,
        editorPlugin,
        schemaType,
        currentlyLoading,
        forceIncludeProperties,

        flowSchema,
        flowStubTypes,
        loadFlowDefinitions,
        refreshSchemas,
        schemaRevision,
        isFlowSchemaLoading,
        flowSchemaLoader,
        flowDefinitions,
        flowRootSchema,
        flowRootProperties,
        allTypes,
        deprecatedTypes,

        resolveRef,
        filteredPlugins,
        findPluginByCls,
        findPluginByName,
        sidebarPluginsFor,
        latestPlugins,
        list,
        listTriggers,
        listWithSubgroup,
        ensurePlugins,
        installedPluginTypes,
        loadInstalledPluginTypes,
        load,
        loadVersions,
        loadSchemaType,
        lazyLoadSchemaType,
        updateDocumentation,

        icons,
        iconsLoaded,
        fetchIcons,
        loadIcon,
        groupIcons,
        ensureGroupIcons,

        // auto-install
        detectMissingPlugins,
        startInstall,
        getInstallJob,
    }
})

