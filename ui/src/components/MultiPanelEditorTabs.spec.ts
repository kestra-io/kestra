import {markRaw} from "vue"
import {describe, expect, it} from "vitest"
import {i18nMount} from "../../tests/unit/i18nMount"
import type {Tab} from "../utils/multiPanelTypes"
import MultiPanelEditorTabs from "./MultiPanelEditorTabs.vue"

const tab = (uid: string, divided?: boolean): Tab => ({
    uid,
    button: {label: uid, icon: markRaw({template: "<span />"}), divided},
    component: markRaw({template: "<div />"}),
})

describe("MultiPanelEditorTabs", () => {
    it("draws a divider right before each divided tab and nowhere else", () => {
        const wrapper = i18nMount(MultiPanelEditorTabs, {
            props: {tabs: [tab("code"), tab("blueprints"), tab("playground", true)], openTabs: [], shownTabs: []},
        })

        const children = [...wrapper.get(".tabs").element.children]
        const dividerIndex = children.findIndex(el => el.matches("[data-test=editor-tabs-divider]"))

        expect(wrapper.findAll("[data-test=editor-tabs-divider]")).toHaveLength(1)
        expect(children[dividerIndex - 1].textContent).toContain("blueprints")
        expect(children[dividerIndex + 1].textContent).toContain("playground")
    })
})
