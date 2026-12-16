import {apiUrl} from "override/utils/route";

export interface WebhookUrlParams {
    namespace: string;
    id: string;
    key: string;
}

export function webhookUrl({namespace, id, key}: WebhookUrlParams): string {
    const url = `${apiUrl()}/executions/webhook/${encodeURIComponent(namespace)}/${encodeURIComponent(id)}/${encodeURIComponent(key)}`;
    return /^https?:\/\//.test(url) ? url : `${window.location.origin}${url}`;
}
