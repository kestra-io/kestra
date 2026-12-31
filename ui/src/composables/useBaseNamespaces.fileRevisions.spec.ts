import {beforeEach, describe, expect, test, vi} from "vitest"
import {createPinia, setActivePinia} from "pinia"

const fileRevisionsMock = vi.fn()

vi.mock("@kestra-io/kestra-sdk", () => ({
    useClient: () => ({get: vi.fn(), post: vi.fn().mockResolvedValue({data: undefined}), put: vi.fn(), patch: vi.fn(), delete: vi.fn()}),
}))
vi.mock("@kestra-io/kestra-sdk/namespaces", () => ({}))
vi.mock("@kestra-io/kestra-sdk/flows", () => ({}))
vi.mock("@kestra-io/kestra-sdk/kv", () => ({}))
vi.mock("@kestra-io/kestra-sdk/files", () => ({
    fileRevisions: (...args: unknown[]) => fileRevisionsMock(...args),
}))
vi.mock("@kestra-io/kestra-sdk/secrets", () => ({}))
vi.mock("override/utils/route", () => ({
    apiUrl: () => "http://localhost:8080/api/v1/main",
}))

const {useBaseNamespacesStore} = await import("./useBaseNamespaces")

describe("namespaces store fileRevisions", () => {
    beforeEach(() => {
        setActivePinia(createPinia())
        fileRevisionsMock.mockReset()
    })

    test("returns the revisions the server numbered and leaves out an entry without a number", async () => {
        fileRevisionsMock.mockResolvedValue([{revision: 3}, {}, {revision: 1}])

        await expect(useBaseNamespacesStore().fileRevisions({namespace: "io.kestra.test", path: "main.py"}))
            .resolves.toEqual([{revision: 3}, {revision: 1}])
    })

    test("returns nothing without asking the server when there is no path", async () => {
        await expect(useBaseNamespacesStore().fileRevisions({namespace: "io.kestra.test", path: ""})).resolves.toEqual([])

        expect(fileRevisionsMock).not.toHaveBeenCalled()
    })

    describe("outdated file detection", () => {
        const file = (path: string) => ({namespace: "io.kestra.test", path})
        const revisions = (latest: number) => Array.from({length: latest}, (_, index) => ({revision: latest - index}))

        test("does not report a file no editor has opened", async () => {
            fileRevisionsMock.mockResolvedValue(revisions(4))

            await expect(useBaseNamespacesStore().isFileOutdated(file("never-opened.py"))).resolves.toBe(false)
        })

        test("does not report a file that still is at the revision it was opened with", async () => {
            const store = useBaseNamespacesStore()
            fileRevisionsMock.mockResolvedValue(revisions(2))
            await store.trackFileRevision(file("unchanged.py"))

            await expect(store.isFileOutdated(file("/unchanged.py"))).resolves.toBe(false)
        })

        test("reports a file saved from elsewhere since it was opened", async () => {
            const store = useBaseNamespacesStore()
            fileRevisionsMock.mockResolvedValue(revisions(1))
            await store.trackFileRevision(file("shared.py"))
            fileRevisionsMock.mockResolvedValue(revisions(2))

            await expect(store.isFileOutdated(file("shared.py"))).resolves.toBe(true)
        })

        test("does not report a file when its revisions cannot be read", async () => {
            const store = useBaseNamespacesStore()
            fileRevisionsMock.mockResolvedValue(revisions(1))
            await store.trackFileRevision(file("unreadable.py"))
            fileRevisionsMock.mockRejectedValue(new Error("boom"))

            await expect(store.isFileOutdated(file("unreadable.py"))).resolves.toBe(false)
        })

        test("takes the revision of its own save as the one the editor is based on", async () => {
            const store = useBaseNamespacesStore()
            fileRevisionsMock.mockResolvedValue(revisions(1))
            await store.trackFileRevision(file("saved-here.py"))
            fileRevisionsMock.mockResolvedValue(revisions(2))

            await store.saveOrCreateFile({...file("saved-here.py"), content: "print(1)"})

            await expect(store.isFileOutdated(file("saved-here.py"))).resolves.toBe(false)
        })
    })
})
