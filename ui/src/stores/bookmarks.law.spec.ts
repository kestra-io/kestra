import {afterEach, beforeEach, describe, expect, it} from "vitest"
import {createPinia, setActivePinia} from "pinia"
import {useBookmarksStore} from "./bookmarks"

const STORAGE_KEY = "starred.bookmarks"
const path = "/dashboards/ops"
const dashboardParts = [{key: "dashboards.labels.plural"}, "Ops"]

const heldLabels = [
    {name: "typed by the user", page: {path, label: "Ops board", custom: true}},
    {name: "of unknown origin", page: {path, label: "My ops board"}},
]

describe("custom-label-never-rewritten", () => {
    beforeEach(() => setActivePinia(createPinia()))
    afterEach(() => localStorage.removeItem(STORAGE_KEY))

    it.each(heldLabels)("should keep a label $name when the page is visited in another language", ({page}) => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify([page]))
        const store = useBookmarksStore()

        store.refreshLabel({path, label: "Tableaux de bord: Ops", labelParts: dashboardParts})
        store.refreshLabel({path, label: "Ops"})

        expect(store.pages[0].label).toBe(page.label)
        expect(store.pages[0].labelParts).toBeUndefined()
    })

    it.each(heldLabels)("should keep a label $name when the stored bookmarks are reloaded", ({page}) => {
        localStorage.setItem(STORAGE_KEY, JSON.stringify([page, page]))

        expect(useBookmarksStore().pages.map(p => p.label)).toEqual([page.label])
    })
})
