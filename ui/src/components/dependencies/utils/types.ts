export const NODE = "NODE" as const
export const EDGE = "EDGE" as const

export const FLOW = "FLOW" as const
export const EXECUTION = "EXECUTION" as const
export const NAMESPACE = "NAMESPACE" as const
export const ASSET = "ASSET" as const

export type Types = typeof FLOW | typeof EXECUTION | typeof NAMESPACE | typeof ASSET;

type HubInfo = {
    collapsed?: boolean;
    totalDegree?: number;
    /** Not derivable from `node.id`, which falls back to the graph uid once anonymized. */
    expandable?: boolean;
    exhausted?: boolean;
};

type Flow = {
    subtype: typeof FLOW;
} & HubInfo;

type Execution = {
    subtype: typeof EXECUTION;
    id?: string;
    state?: string;
} & HubInfo;

type Namespace = {
    subtype: typeof NAMESPACE;
} & HubInfo;

type Asset = {
    subtype: typeof ASSET;
    /** Source system of the asset, e.g. `bigquery`. */
    system?: string;
    /** Warehouse schema, e.g. a BigQuery dataset. */
    schema?: string;
    /** ISO timestamp of the last lineage event. */
    updated?: string;
    /** Name the asset is shown under, when it has one. */
    displayName?: string;
    /** Asset type FQCN, e.g. `io.kestra.plugin.ee.assets.Table`; display sites show the trailing segment. */
    assetType?: string;
    /** Task type FQCN of whatever last wrote the asset; resolves the plugin icon and the grouping key. */
    producer?: string;
    /** Raw metadata the producing task attached to the asset; handed to the plugin's card footer artifact. */
    assetMetadata?: Record<string, unknown>;
    /** Freshness against the producing flow's schedule: fresh, stale, failed, unknown. */
    status?: string;
    /** Most recent runs that wrote the asset, newest first. */
    runs?: AssetRun[];
    /** The status the host shows for the asset elsewhere, such as its lifecycle in an inventory. */
    lifecycle?: AssetLifecycle;
} & HubInfo;

export type AssetLifecycle = {
    /** The raw status the graph's status filter keys on, such as `active`; the label is what it shows. */
    status?: string;
    label: string;
    type?: "success" | "warning" | "danger" | "info";
    /** The resource no longer exists, so its node is greyed out and the status filter hides it by default. */
    retired?: boolean;
};

export type AssetRun = {
    executionId?: string;
    namespace?: string;
    flowId?: string;
    created?: string;
    state?: string;
};

export type Node = {
    id: string;
    type: "NODE";
    flow: string;
    /** Absent on asset nodes; the other three subtypes always carry one. */
    namespace?: string;
    metadata: Flow | Execution | Namespace | Asset;
};

export type Edge = {
    id: string;
    type: "EDGE";
    source: string;
    target: string;
    /** Relation kind (e.g. an asset's PRODUCES/CONSUMED_BY/UPSTREAM_OF), when the caller's graph carries one. */
    kind?: string;
    /** False only for an undirected kind (RELATED); absent means directed, matching every other view's edges. */
    directed?: boolean;
};

export type Element = { data: Node } | { data: Edge };

export const nodesOf = (elements: Element[]): Node[] =>
    elements.filter((el): el is {data: Node} => el.data.type === NODE).map(({data}) => data)

export const edgesOf = (elements: Element[]): Edge[] =>
    elements.filter((el): el is {data: Edge} => el.data.type === EDGE).map(({data}) => data)

/** The shape every dependency data source resolves to, whether an asset graph, a flow graph or a namespace graph. */
export type ElementsResult = {
    data: Element[];
    count: number;
    /** True only when the asset graph's node budget was hit; absent/false for every other subtype. */
    truncated?: boolean;
};
