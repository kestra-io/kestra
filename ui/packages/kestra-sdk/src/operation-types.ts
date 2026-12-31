import type {ApiMcpServer, ListAllKeysParams, ListSecretsParams} from "./generated/kestra.schemas"

// Per-operation type names the previous SDK published and the app still imports.
export type ListAllKeysData = {query?: ListAllKeysParams}
export type ListSecretsData = {query?: ListSecretsParams}
export type ApiMcpServerWritable = Omit<ApiMcpServer, "isDefault" | "created" | "updated">
