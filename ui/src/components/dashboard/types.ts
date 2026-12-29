import {ChartChartOption, type ChartMetadata, DashboardControllerDashboardResponse, QueryFilterField} from "@kestra-io/kestra-sdk"

export interface Dashboard extends DashboardControllerDashboardResponse {
    charts: Chart[]
}

/** A dashboard chart's data-column config, as declared under `data.columns` in the chart's YAML. Shape is plugin-driven (not modeled in the OpenAPI schema), so unknown properties stay accessible through the index signature. */
export interface Column {
    field?: string;
    key?: string;
    agg?: string;
    displayName?: string;
    graphStyle?: string;
    columnAlignment?: "LEFT" | "RIGHT" | "CENTER";
    [key: string]: unknown;
}

/** What a chart's data query resolves to. Row keys are the chart's own `data.columns` keys, so the cell values stay `unknown`. */
export interface ChartResults {
    results?: Record<string, unknown>[];
    total?: number;
    /** The dashboard filters the chart's data source cannot narrow on, so its rows are not filtered by them. */
    ignoredFilters?: QueryFilterField[];
    /** What the data source tells about the rows, for the data sources that read an execution output. */
    metadata?: ChartMetadata | null;
    /** Why the chart has no rows although its data source is fine, e.g. the file of an output was deleted by the retention. */
    warning?: string;
}

export interface ColorByValue {
    value: string;
    label?: string;
    /** A hex color, or an execution state or log level name. */
    color?: string;
}

/** The executions of a chart per state name, with no entry for a state that has none. Not in the generated SDK until it is regenerated from the state-counts routes. */
export interface ChartStateCounts {
    counts: Record<string, number>;
}

export interface Chart extends ChartChartOption {
    chartOptions?: {
        displayName?: string;
        description?: string;
        width?: number;
        pagination?: {
            enabled?: boolean;
            [key: string]: unknown;
        };
        legend?:{
            enabled?: boolean;
        };
        column?: string;
        /** Bar.vue: caps how many stacked-bar categories render before collapsing the rest into "Others". */
        limit?: number;
        /** Bar.vue and TimeSeries.vue: the column whose value colours and labels each stack. */
        colorByColumn?: string;
        /** Pie, Bar and TimeSeries: label, color and order of the values the chart is split by. */
        colorByValues?: ColorByValue[];
        [key: string]: unknown;
    };
    data?: {
        /** Fully qualified data-source class, e.g. `io.kestra.plugin.core.dashboard.data.Executions`. */
        type?: string;
        columns?: {
            [key: string]: Column;
        };
        [key: string]: unknown;
    };
    content?: string;
    source?: {
        type?: string;
        content?: string;
        [key: string]: unknown;
    };

    [key: string]: unknown;
};

/** The tenant's default dashboards. The schema is Enterprise-only and absent from the OSS SDK, so it is declared here for the store shared by both editions. */
export interface DashboardSettings {
    defaultHomeDashboard?: string;
    defaultFlowOverviewDashboard?: string;
    defaultNamespaceOverviewDashboard?: string;
}
