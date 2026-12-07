import {describe, it, expect, vi} from "vitest"
import {createPinia} from "pinia"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../../../tests/unit/i18nMount"

const {server} = vi.hoisted(() => ({server: {authType: "BASIC", serverType: "PRIVATE"}}))

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {tenant: "main", id: "docs"}, query: {}}),
    useRouter: () => ({push: vi.fn()}),
}))
vi.mock("../../../../stores/mcp", () => ({useMcpStore: () => ({server})}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {url: "http://localhost:8080"}})}))
vi.mock("override/components/admin/mcp/connectExtension", () => ({
    connectTokenAction: {props: ["serverId", "serverUrl"], template: "<a data-test='token-action' :href='serverUrl'>{{ serverId }}</a>"},
}))

import McpConnect from "./McpConnect.vue"

function mountConnect(authType: string, serverType = "PRIVATE") {
    Object.assign(server, {authType, serverType})
    return i18nMount(McpConnect, {
        global: {plugins: [createPinia()], stubs: {KsEditor: {inheritAttrs: false, props: ["modelValue"], template: "<pre data-test='snippet'>{{ modelValue }}</pre>"}}},
    })
}

async function snippetFor(client: string, authType: string) {
    const wrapper = mountConnect(authType)
    const tab = wrapper.findAll("[role=tab]").find((candidate) => candidate.text() === `mcp.connect_tab.${client}`)
    await tab?.trigger("click")
    await flushPromises()
    return wrapper.get("[data-test=snippet]").text()
}

describe("McpConnect", () => {
    it("gives Codex one table per server with the authorization read from an environment variable", async () => {
        const basic = (await snippetFor("codex", "BASIC")).split("\n")
        expect(basic[0]).toBe("[mcp_servers.docs]")
        expect(basic[1]).toMatch(/^url = "http:\/\/localhost:8080\/.*\/mcp\/docs"$/)
        expect(basic[2]).toBe("env_http_headers = { Authorization = \"KESTRA_AUTHORIZATION\" }")
        expect(await snippetFor("codex", "API_TOKEN")).toContain("bearer_token_env_var = \"KESTRA_TOKEN\"")
    })

    it("references environment variables with Cursor's ${env:} syntax", async () => {
        expect(JSON.parse(await snippetFor("cursor", "BASIC")).mcpServers.docs.headers.Authorization).toBe("Basic ${env:KESTRA_BASIC_AUTH}")
        expect(JSON.parse(await snippetFor("cursor", "API_TOKEN")).mcpServers.docs.headers.Authorization).toBe("Bearer ${env:KESTRA_TOKEN}")
    })

    it("references environment variables with OpenCode's {env:} syntax and keeps OAuth for OAuth servers only", async () => {
        const token = JSON.parse(await snippetFor("opencode", "API_TOKEN")).mcp.docs
        expect(token).toMatchObject({type: "remote", oauth: false, headers: {Authorization: "Bearer {env:KESTRA_TOKEN}"}})
        expect(JSON.parse(await snippetFor("opencode", "BASIC")).mcp.docs.headers.Authorization).toBe("Basic {env:KESTRA_BASIC_AUTH}")
        const oauth = JSON.parse(await snippetFor("opencode", "OAUTH")).mcp.docs
        expect(oauth.oauth).toBeUndefined()
        expect(oauth.headers).toBeUndefined()
    })

    it("offers the edition's token action only on a private server that authenticates with API tokens", () => {
        const action = mountConnect("API_TOKEN").get("[data-test=token-action]")
        expect(action.text()).toBe("docs")
        expect(action.attributes("href")).toMatch(/^http:\/\/localhost:8080\/.*\/mcp\/docs$/)

        expect(mountConnect("BASIC").find("[data-test=token-action]").exists()).toBe(false)
        expect(mountConnect("OAUTH").find("[data-test=token-action]").exists()).toBe(false)
        expect(mountConnect("API_TOKEN", "PUBLIC").find("[data-test=token-action]").exists()).toBe(false)
    })
})
