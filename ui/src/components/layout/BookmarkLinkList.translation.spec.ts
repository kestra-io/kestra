import {afterEach, beforeEach, describe, expect, it} from "vitest"
import {nextTick} from "vue"
import {createPinia, setActivePinia} from "pinia"
import {i18nMount} from "../../../tests/unit/i18nMount"
import BookmarkLinkList from "./BookmarkLinkList.vue"

const locales = {
    en: {dashboards: {labels: {plural: "Dashboards"}}},
    fr: {dashboards: {labels: {plural: "Tableaux de bord"}}},
}

const dashboardParts = [{key: "dashboards.labels.plural"}, "Ops"]

const mountList = (pages: {label?: string; path: string; custom?: boolean; labelParts?: typeof dashboardParts}[]) =>
    i18nMount(BookmarkLinkList, {props: {pages}, locales})

const titles = (wrapper: ReturnType<typeof mountList>) =>
    wrapper.findAll("[data-test='bookmark-link-bookmark-anchor-link']").map(link => link.attributes("title"))

describe("BookmarkLinkList translation", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => localStorage.clear())

    it("should show a bookmark in the new language right after a language change", async () => {
        const wrapper = mountList([{path: "/dashboards/ops", label: "Dashboards: Ops", labelParts: dashboardParts, custom: false}])
        expect(titles(wrapper)).toEqual(["Dashboards: Ops"])

        wrapper.vm.$i18n.locale = "fr"
        await nextTick()

        expect(titles(wrapper)).toEqual(["Tableaux de bord: Ops"])
    })

    it("should keep a renamed bookmark as the user typed it", async () => {
        const wrapper = mountList([{path: "/dashboards/ops", label: "Ops board", custom: true}])

        wrapper.vm.$i18n.locale = "fr"
        await nextTick()

        expect(titles(wrapper)).toEqual(["Ops board"])
    })

    it("should show the stored text of a bookmark without label parts", () => {
        const wrapper = mountList([{path: "/flows/a", label: "dev: a", custom: false}])

        expect(titles(wrapper)).toEqual(["dev: a"])
    })
})
