import {h, markRaw} from "vue"

import CodeTagsIcon from "vue-material-design-icons/CodeTags.vue"
import FolderOpenOutline from "vue-material-design-icons/FolderOpenOutline.vue"
import FileDocumentIcon from "vue-material-design-icons/FileDocument.vue"
import MouseRightClickIcon from "vue-material-design-icons/MouseRightClick.vue"
import FileTreeOutlineIcon from "vue-material-design-icons/FileTreeOutline.vue"
import ShapePlusOutline from "vue-material-design-icons/ShapePlusOutline.vue"
import FileCodeOutlineIcon from "vue-material-design-icons/FileCodeOutline.vue"
import FlaskOutline from "vue-material-design-icons/FlaskOutline.vue"

import NoCode from "../../../components/no-code/NoCode.vue"
import FlowFileEditorTab from "../../../components/inputs/FlowFileEditorTab.vue"
import PluginListWrapper from "../../../components/plugins/PluginListWrapper.vue"
import LowCodeEditorWrapper from "../../../components/inputs/LowCodeEditorWrapper.vue"
import FileExplorerWrapper from "../../../components/inputs/FileExplorerWrapper.vue"
import BlueprintsWrapper from "../../../components/flows/blueprints/BlueprintsWrapper.vue"
import SubflowCodePanel from "../../../components/flows/SubflowCodePanel.vue"
import FlowPlayground from "../../../components/flows/FlowPlayground.vue"
import {EditorElement} from "../../../utils/multiPanelTypes"

export const EDITOR_ELEMENTS: EditorElement[] = [
    {
        button: {
            icon: markRaw(CodeTagsIcon),
            label: "Flow Code",
        },
        uid: "code",
        main: true,
        component: () => h(FlowFileEditorTab, {
            path: "Flow.yaml",
            name: "Flow.yaml",
            dirty: false,
            extension: "yaml",
            flow: true,
        }),
    },
    {
        button: {
            icon: markRaw(MouseRightClickIcon),
            label: "No Code",
        },
        uid: "nocode",
        main: true,
        component: markRaw(NoCode),
    },
    {
        button: {
            icon: markRaw(FileTreeOutlineIcon),
            label: "Topology",
        },
        uid: "topology",
        component: markRaw(LowCodeEditorWrapper),
    },
    {
        button: {
            icon: markRaw(FileDocumentIcon),
            label: "Docs",
        },
        uid: "doc",
        component: markRaw(PluginListWrapper),
    },
    {
        button: {
            icon: markRaw(FolderOpenOutline),
            label: "Files",
        },
        uid: "files",
        prepend: true,
        preferredSize: 25,
        component: markRaw(FileExplorerWrapper),
    },
    {
        button: {
            icon: markRaw(ShapePlusOutline),
            label: "Blueprints",
        },
        uid: "blueprints",
        component: markRaw(BlueprintsWrapper),
    },
    {
        button: {
            icon: markRaw(FileCodeOutlineIcon),
            label: "Subflow",
        },
        uid: "subflow",
        component: markRaw(SubflowCodePanel),
    },
    {
        button: {
            icon: markRaw(FlaskOutline),
            label: "Playground",
            divided: true,
        },
        uid: "playground",
        component: markRaw(FlowPlayground),
    },
].map((e): EditorElement => ({
    // add a default deserializer
    deserialize: (value: string) => {
        if (e.uid === value) {
            return e
        }
        return undefined
    },
    ...e,
}))
