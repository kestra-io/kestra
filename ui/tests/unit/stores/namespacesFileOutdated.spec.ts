import {beforeEach, describe, expect, test, vi} from "vitest";
import {createPinia, setActivePinia} from "pinia";

const getMock = vi.fn();

vi.mock("vue-router", () => ({
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}));
vi.mock("../../../src/utils/axios", () => ({
    useAxios: () => ({
        get: (...args: unknown[]) => getMock(...args),
        post: vi.fn().mockResolvedValue({data: undefined}),
        put: vi.fn(),
        patch: vi.fn(),
        delete: vi.fn(),
    }),
}));
vi.mock("override/utils/route", () => ({
    apiUrl: () => "http://localhost:8080/api/v1/main",
    apiUrlWithTenant: () => "http://localhost:8080/api/v1/main",
}));

const {useBaseNamespacesStore} = await import("../../../src/composables/useBaseNamespaces");

describe("namespaces store outdated file detection", () => {
    beforeEach(() => {
        setActivePinia(createPinia());
        getMock.mockReset();
    });

    const file = (path: string) => ({namespace: "io.kestra.test", path});
    const revisions = (latest: number) => ({status: 200, data: Array.from({length: latest}, (_, index) => ({revision: latest - index}))});

    test("does not report a file no editor has opened", async () => {
        getMock.mockResolvedValue(revisions(4));

        await expect(useBaseNamespacesStore().isFileOutdated(file("never-opened.py"))).resolves.toBe(false);
    });

    test("does not report a file that still is at the revision it was opened with", async () => {
        const store = useBaseNamespacesStore();
        getMock.mockResolvedValue(revisions(2));
        await store.trackFileRevision(file("unchanged.py"));

        await expect(store.isFileOutdated(file("/unchanged.py"))).resolves.toBe(false);
    });

    test("reports a file saved from elsewhere since it was opened", async () => {
        const store = useBaseNamespacesStore();
        getMock.mockResolvedValue(revisions(1));
        await store.trackFileRevision(file("shared.py"));
        getMock.mockResolvedValue(revisions(2));

        await expect(store.isFileOutdated(file("shared.py"))).resolves.toBe(true);
    });

    test("does not report a file when its revisions cannot be read", async () => {
        const store = useBaseNamespacesStore();
        getMock.mockResolvedValue(revisions(1));
        await store.trackFileRevision(file("unreadable.py"));
        getMock.mockRejectedValue(new Error("boom"));

        await expect(store.isFileOutdated(file("unreadable.py"))).resolves.toBe(false);
    });

    test("takes the revision of its own save as the one the editor is based on", async () => {
        const store = useBaseNamespacesStore();
        getMock.mockResolvedValue(revisions(1));
        await store.trackFileRevision(file("saved-here.py"));
        getMock.mockResolvedValue(revisions(2));

        await store.saveOrCreateFile({...file("saved-here.py"), content: "print(1)"});

        await expect(store.isFileOutdated(file("saved-here.py"))).resolves.toBe(false);
    });
});
