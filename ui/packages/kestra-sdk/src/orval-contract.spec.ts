import {afterEach, describe, expect, it, vi} from "vitest"

import {configureOrvalClient} from "./orval-client"
import {flow} from "./orval-spike/flows"
import {setKeyValue} from "./orval-spike/kv"

const sent = vi.fn(async (_request: Request) => new Response(null, {status: 204}))

describe("orval contract functions", () => {
    afterEach(() => {
        configureOrvalClient()
        sent.mockClear()
    })

    it("sends flat parameters as path, query, header and body, with the selected tenant by default", async () => {
        configureOrvalClient({baseUrl: "http://kestra.test", fetch: sent as unknown as typeof fetch})

        await flow({namespace: "company.team", id: "hello", source: true})
        await setKeyValue({tenant: "acme", namespace: "company", key: "token", ttl: "PT1H", body: "secret"})

        const [read, write] = sent.mock.calls.map(([request]) => request)
        expect(read.url).toBe("http://kestra.test/api/v1/main/flows/company.team/hello?source=true")
        expect(write.url).toBe("http://kestra.test/api/v1/acme/namespaces/company/kv/token")
        expect(write.headers.get("ttl")).toBe("PT1H")
        expect(await write.text()).toBe("secret")
    })
})
