import {afterEach, beforeEach, describe, expect, it, vi} from "vitest";
import {AxiosError, AxiosResponse, InternalAxiosRequestConfig} from "axios";
import {createPinia, setActivePinia} from "pinia";
import {createAxios} from "../../../src/utils/axios";

const unauthorized = (config: InternalAxiosRequestConfig) => Promise.reject(
    new AxiosError("Unauthorized", "ERR_BAD_REQUEST", config, null, {
        status: 401,
        statusText: "Unauthorized",
        data: {},
        headers: {},
        config,
    } as AxiosResponse)
);

const SETTLE_WINDOW_MS = 50;

describe("createAxios 401 handling", () => {
    const originalLocation = window.location;
    let assign: ReturnType<typeof vi.fn>;

    function stubLocation(pathname: string) {
        assign = vi.fn();
        Object.defineProperty(window, "location", {
            configurable: true,
            writable: true,
            value: {pathname, search: "", assign},
        });
    }

    beforeEach(() => {
        setActivePinia(createPinia());
        (window as any).KESTRA_BASE_PATH = "/";
    });

    afterEach(() => {
        Object.defineProperty(window, "location", {configurable: true, writable: true, value: originalLocation});
    });

    it("never settles the request while the browser leaves for the login page", async () => {
        stubLocation("/ui/main/flows");
        const instance = createAxios(undefined, true);
        instance.defaults.adapter = unauthorized;

        const onSettled = vi.fn();
        instance.get("/api/v1/main/dashboards/main/charts/executions")
            .then(onSettled, onSettled);

        await new Promise((resolve) => setTimeout(resolve, SETTLE_WINDOW_MS));

        // a request resolved with `undefined` makes every caller crash on `response.data`
        expect(onSettled).not.toHaveBeenCalled();
        expect(assign).toHaveBeenCalledWith("/ui/login?from=/ui/main/flows");
    });

    it("rejects instead of redirecting when already on the login page", async () => {
        stubLocation("/ui/login");
        const instance = createAxios(undefined, true);
        instance.defaults.adapter = unauthorized;

        await expect(instance.get("/api/v1/main/flows")).rejects.toMatchObject({
            response: {status: 401},
        });
        expect(assign).not.toHaveBeenCalled();
    });
});
