import {describe, expect, it, vi, beforeEach} from "vitest";
import {flushPromises, mount} from "@vue/test-utils";
import {createI18n} from "vue-i18n";
import {ref} from "vue";
import EditorWrapper from "./EditorWrapper.vue";
import Utils from "../../utils/utils";

const fileMetadata = vi.fn();
const readFile = vi.fn();
const downloadFile = vi.fn();
const saveOrCreateFile = vi.fn();
const trackFileRevision = vi.fn();
const isFileOutdated = vi.fn();
const confirmOutdatedFileSave = vi.fn();

vi.mock("vue-router", () => ({
    useRoute: () => ({params: {namespace: "io.kestra.test"}, query: {}}),
    useRouter: () => ({push: vi.fn(), replace: vi.fn()}),
}));
vi.mock("override/utils/route", () => ({
    apiUrl: () => "/api/v1/main",
}));
vi.mock("override/stores/namespaces", () => ({
    useNamespacesStore: () => ({fileMetadata, readFile, downloadFile, saveOrCreateFile, trackFileRevision, isFileOutdated}),
}));
vi.mock("../../utils/confirmOutdatedSave", () => ({
    confirmOutdatedFileSave: (...args: unknown[]) => confirmOutdatedFileSave(...args),
}));
vi.mock("override/stores/auth", () => ({
    useAuthStore: () => ({user: {isAllowed: () => true}}),
}));
vi.mock("override/stores/misc", () => ({
    useMiscStore: () => ({configs: {pluginsHash: 0}}),
}));
vi.mock("../../stores/flow", () => ({
    useFlowStore: () => ({flow: {namespace: "io.kestra.test"}, isReadOnly: false, isCreating: false, flowYaml: "", flowYamlOrigin: "", openAiCopilot: false, setOpenAiCopilot: vi.fn(), onEdit: vi.fn()}),
    isSuccessfulFlowSaveOutcome: () => false,
}));
vi.mock("../../stores/plugins", () => ({
    usePluginsStore: () => ({lazyLoadSchemaType: vi.fn(), editorPlugin: undefined, allTypes: [], updateDocumentation: vi.fn()}),
}));
vi.mock("../../stores/api", () => ({
    useApiStore: () => ({posthogEvents: vi.fn()}),
}));
vi.mock("../../stores/onboardingV2", () => ({
    useOnboardingV2Store: () => ({isGuidedActive: false, recordSave: vi.fn()}),
}));
vi.mock("../../composables/playground/useFlowEditorRunTaskButton", () => ({
    default: () => ({playgroundStore: {enabled: false}, highlightHoveredTask: vi.fn(), highlightedLines: ref(undefined)}),
}));
vi.mock("@kestra-io/ui-libs/flow-yaml-utils", () => ({
    getTypeAtPosition: vi.fn(),
    getVersionAtPosition: vi.fn(),
}));
vi.mock("./Editor.vue", () => ({
    default: {name: "EditorStub", template: "<div data-test=\"editor\" />"},
}));
vi.mock("../ai/AiCopilot.vue", () => ({
    default: {name: "AiCopilot", template: "<div />"},
}));
vi.mock("../ai/AITriggerButton.vue", () => ({
    default: {name: "AITriggerButton", template: "<div />"},
}));
vi.mock("./PlaygroundRunTaskButton.vue", () => ({
    default: {name: "PlaygroundRunTaskButton", template: "<div />"},
}));
vi.mock("./AcceptDecline.vue", () => ({
    default: {name: "AcceptDecline", template: "<div />"},
}));
vi.mock("./FileExplorer.vue", () => ({
    FILES_CLOSE_TAB_INJECTION_KEY: Symbol("files-close-tab-injection-key"),
}));

const i18n = createI18n({
    legacy: false,
    globalInjection: true,
    locale: "en",
    messages: {
        en: {
            download: "Download",
            file_preview: {
                big_file_download_only: "This file is {size}. It is too large to open in the editor, download it instead.",
            },
            "namespace files": {
                read_only: "Read only",
            },
        },
    },
});

function mountTab() {
    return mount(EditorWrapper, {
        props: {name: "data.txt", extension: "txt", path: "data.txt", flow: false, dirty: false},
        global: {
            plugins: [i18n],
            stubs: {
                "el-alert": {template: "<div><slot /></div>"},
                "el-button": {template: "<button v-bind=\"$attrs\"><slot /></button>"},
                "el-tooltip": {template: "<div><slot /></div>"},
            },
        },
    });
}

describe("EditorWrapper", () => {
    beforeEach(() => {
        fileMetadata.mockReset();
        readFile.mockReset();
        downloadFile.mockReset();
        saveOrCreateFile.mockReset();
        trackFileRevision.mockReset().mockResolvedValue(undefined);
        isFileOutdated.mockReset().mockResolvedValue(false);
        confirmOutdatedFileSave.mockReset();
        readFile.mockResolvedValue({content: "file content"});
        downloadFile.mockResolvedValue(new Blob(["file content"]));
        window.URL.createObjectURL = vi.fn(() => "blob:kestra-test");
        vi.spyOn(Utils, "downloadUrl").mockImplementation(() => {});
    });

    it("should load the file content when the file is below the size threshold", async () => {
        fileMetadata.mockResolvedValue({size: 1024});

        const wrapper = mountTab();
        await flushPromises();

        expect(readFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt"});
        expect(wrapper.find("[data-test=\"big-file-warning\"]").exists()).toBe(false);
        expect(wrapper.find("[data-test=\"editor\"]").exists()).toBe(true);
    });

    it("should show a download-only warning instead of loading the content when the file exceeds the size threshold", async () => {
        fileMetadata.mockResolvedValue({size: 11 * 1024 * 1024});

        const wrapper = mountTab();
        await flushPromises();

        expect(readFile).not.toHaveBeenCalled();
        expect(wrapper.find("[data-test=\"big-file-warning\"]").exists()).toBe(true);
        expect(wrapper.find("[data-test=\"editor\"]").exists()).toBe(false);

        await wrapper.find("[data-test=\"big-file-download\"]").trigger("click");
        await flushPromises();

        expect(downloadFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt"});
        expect(Utils.downloadUrl).toHaveBeenCalledWith("blob:kestra-test", "data.txt");
    });

    it("should load the file content when the size stats are unavailable", async () => {
        fileMetadata.mockRejectedValue(new Error("stats unavailable"));

        const wrapper = mountTab();
        await flushPromises();

        expect(readFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt"});
        expect(wrapper.find("[data-test=\"big-file-warning\"]").exists()).toBe(false);
    });

    it("should note the revision of the file before reading its content", async () => {
        fileMetadata.mockResolvedValue({size: 1024});

        mountTab();
        await flushPromises();

        expect(trackFileRevision).toHaveBeenCalledExactlyOnceWith({namespace: "io.kestra.test", path: "data.txt"});
        expect(trackFileRevision.mock.invocationCallOrder[0]).toBeLessThan(readFile.mock.invocationCallOrder[0]);
    });

    async function saveEditedFile() {
        fileMetadata.mockResolvedValue({size: 1024});
        saveOrCreateFile.mockResolvedValue(undefined);
        const wrapper = mountTab();
        await flushPromises();
        const editor = wrapper.findComponent({name: "EditorStub"});
        editor.vm.$emit("update:model-value", "edited content");
        editor.vm.$emit("save");
        await flushPromises();
        return editor;
    }

    it("should save without asking when the file was not saved from elsewhere since it was opened", async () => {
        await saveEditedFile();

        expect(isFileOutdated).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt"});
        expect(confirmOutdatedFileSave).not.toHaveBeenCalled();
        expect(saveOrCreateFile).toHaveBeenCalledTimes(1);
    });

    it("should not overwrite a file saved from elsewhere when the user declines, and ask again on the next save", async () => {
        isFileOutdated.mockResolvedValue(true);
        confirmOutdatedFileSave.mockResolvedValue(false);

        const editor = await saveEditedFile();

        expect(confirmOutdatedFileSave).toHaveBeenCalledExactlyOnceWith(expect.any(Function), "data.txt");
        expect(saveOrCreateFile).not.toHaveBeenCalled();

        editor.vm.$emit("save");
        await flushPromises();

        expect(confirmOutdatedFileSave).toHaveBeenCalledTimes(2);
        expect(saveOrCreateFile).not.toHaveBeenCalled();
    });

    it("should overwrite a file saved from elsewhere once the user confirms", async () => {
        isFileOutdated.mockResolvedValue(true);
        confirmOutdatedFileSave.mockResolvedValue(true);

        await saveEditedFile();

        expect(saveOrCreateFile).toHaveBeenCalledExactlyOnceWith({namespace: "io.kestra.test", path: "data.txt", content: "edited content"});
    });

    it("should send a single save when saving again while the previous save is still pending", async () => {
        fileMetadata.mockResolvedValue({size: 1024});
        let finishSave: () => void = () => {};
        saveOrCreateFile.mockReturnValue(new Promise<void>((resolve) => finishSave = resolve));

        const wrapper = mountTab();
        await flushPromises();
        const editor = wrapper.findComponent({name: "EditorStub"});
        editor.vm.$emit("update:model-value", "edited content");

        editor.vm.$emit("save");
        editor.vm.$emit("save");
        editor.vm.$emit("save");
        finishSave();
        await flushPromises();

        expect(saveOrCreateFile).toHaveBeenCalledTimes(1);
        expect(saveOrCreateFile).toHaveBeenCalledWith({namespace: "io.kestra.test", path: "data.txt", content: "edited content"});
    });

    it("should send the newer content when saving again after editing during a pending save", async () => {
        fileMetadata.mockResolvedValue({size: 1024});
        let finishSave: () => void = () => {};
        saveOrCreateFile.mockReturnValueOnce(new Promise<void>((resolve) => finishSave = resolve)).mockResolvedValue(undefined);

        const wrapper = mountTab();
        await flushPromises();
        const editor = wrapper.findComponent({name: "EditorStub"});
        editor.vm.$emit("update:model-value", "edited content");
        editor.vm.$emit("save");
        editor.vm.$emit("update:model-value", "edited again");
        editor.vm.$emit("save");
        finishSave();
        await flushPromises();

        expect(saveOrCreateFile).toHaveBeenCalledTimes(2);
        expect(saveOrCreateFile).toHaveBeenLastCalledWith({namespace: "io.kestra.test", path: "data.txt", content: "edited again"});
    });
});
