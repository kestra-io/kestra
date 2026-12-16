import {afterEach, describe, expect, it, vi} from "vitest";

const loadWebhookUrl = async (apiUrlValue: string) => {
    vi.resetModules();
    vi.doMock("override/utils/route", () => ({apiUrl: () => apiUrlValue}));
    return (await import("../../../src/utils/webhook")).webhookUrl;
};

describe("webhookUrl", () => {
    afterEach(() => {
        vi.doUnmock("override/utils/route");
    });

    it("keeps an absolute api url as is", async () => {
        const webhookUrl = await loadWebhookUrl("https://kestra.example.com/kestra/api/v1/main");

        expect(webhookUrl({namespace: "company.team", id: "my-flow", key: "1234"}))
            .toBe("https://kestra.example.com/kestra/api/v1/main/executions/webhook/company.team/my-flow/1234");
    });

    it("prefixes the origin to a relative api url and keeps the context path", async () => {
        const webhookUrl = await loadWebhookUrl("/kestra/api/v1/main");

        expect(webhookUrl({namespace: "company.team", id: "my-flow", key: "1234"}))
            .toBe(`${window.location.origin}/kestra/api/v1/main/executions/webhook/company.team/my-flow/1234`);
    });

    it("encodes the path segments", async () => {
        const webhookUrl = await loadWebhookUrl("https://kestra.example.com/api/v1/main");

        expect(webhookUrl({namespace: "company.team", id: "my flow", key: "key/with/slashes"}))
            .toBe("https://kestra.example.com/api/v1/main/executions/webhook/company.team/my%20flow/key%2Fwith%2Fslashes");
    });
});
