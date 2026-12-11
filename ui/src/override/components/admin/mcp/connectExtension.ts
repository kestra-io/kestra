import type {Component} from "vue"

// No-op in OSS; EE renders a component that creates the API token of a client, given `serverId` and `serverUrl`.
export const connectTokenAction: Component | undefined = undefined
