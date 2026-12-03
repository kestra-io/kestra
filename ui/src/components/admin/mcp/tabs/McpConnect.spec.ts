import {describe, it, expect, vi} from "vitest"
import {createPinia} from "pinia"
import {flushPromises, mount} from "@vue/test-utils"
import {createI18n} from "vue-i18n"
import KestraDesignSystem from "@kestra-io/design-system"

const {server} = vi.hoisted(() => ({server: {authType: "BASIC", serverType: "PRIVATE"}}))

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {tenant: "main", id: "docs"}, query: {}}),
    useRouter: () => ({push: vi.fn()}),
}))
vi.mock("../../../../stores/mcp", () => ({useMcpStore: () => ({server})}))
vi.mock("override/stores/misc", () => ({useMiscStore: () => ({configs: {url: "http://localhost:8080"}})}))

import McpConnect from "./McpConnect.vue"

async function snippetFor(client: string, authType: string) {
    server.authType = authType
    const wrapper = mount(McpConnect, {
        global: {plugins: [createI18n({legacy: false, locale: "en", messages: {en: {}}, missingWarn: false, fallbackWarn: false}), createPinia(), KestraDesignSystem], stubs: {KsEditor: {props: ["modelValue"], template: "<pre data-test='snippet'>{{ modelValue }}</pre>"}}},
    })
    const tab = wrapper.findAll("[role=tab]").find((candidate) => candidate.text() === `mcp.connect_tab.${client}`)
    await tab?.trigger("click")
    await flushPromises()
    return wrapper.get("[data-test=snippet]").text()
}

describe("McpConnect", () => {
    it("gives Codex one table per server with the authorization read from an environment variable", async () => {
        const basic = (await snippetFor("codex", "BASIC")).split("\n")
        expect(basic[0]).toBe("[mcp_servers.docs]")
        expect(basic[1]).toMatch(/^url = "http:\/\/[^"]+\/mcp\/docs"$/)
        expect(basic[2]).toBe("env_http_headers = { Authorization = \"KESTRA_AUTHORIZATION\" }")
        expect(await snippetFor("codex", "API_TOKEN")).toContain("bearer_token_env_var = \"KESTRA_TOKEN\"")
    })

    it("references environment variables with Cursor's ${env:} syntax", async () => {
        expect(JSON.parse(await snippetFor("cursor", "BASIC")).mcpServers.docs.headers.Authorization).toBe("Basic ${env:KESTRA_BASIC_AUTH}")
        expect(JSON.parse(await snippetFor("cursor", "API_TOKEN")).mcpServers.docs.headers.Authorization).toBe("Bearer ${env:KESTRA_TOKEN}")
    })
})
