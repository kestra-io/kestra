import {describe, it, expect, afterAll, beforeEach, vi} from "vitest"
import {defineComponent, nextTick, ref} from "vue"
import {useStorage} from "@vueuse/core"
import {storageKeys} from "../../utils/constants"
const mockAiEnabled = ref(true)
vi.mock("../../../src/composables/useAiEnabled", () => ({useAiEnabled: () => mockAiEnabled}))
const mockFeeds = ref<Array<{publicationDate: string}>>([])
vi.mock("../../stores/api", () => ({
    useApiStore: () => ({
        get feeds() {
            return mockFeeds.value
        },
    }),
}))

const mockUnreadCount = {value: 0}
vi.mock("../../stores/notifications", () => ({
    useNotificationsStore: () => ({
        get unreadCount() {
            return mockUnreadCount.value
        },
    }),
}))

vi.mock("@vueuse/core", async (importOriginal) => {
    const actual = await importOriginal<typeof import("@vueuse/core")>()
    return {...actual, useNetwork: () => ({isOnline: {value: true}})}
})

import {useContextButtons} from "./contextButtons"
import {i18nMount} from "../../../tests/unit/i18nMount"

function mountButtons() {
    let api: ReturnType<typeof useContextButtons>
    const Comp = defineComponent({
        setup() {
            api = useContextButtons()
            return () => null
        },
    })
    i18nMount(Comp, {messages: {contextBar: {news: "News", docs: "Docs", help: "Help", issue: "Issue", demo: "Demo", star: "Star", notifications: "Notifications"}}})
    return api!
}

describe("useContextButtons news unread", () => {
    beforeEach(() => {
        localStorage.clear()
        mockFeeds.value = []
        mockUnreadCount.value = 0
    })

    afterAll(() => {
        localStorage.clear()
    })

    it("marks the notifications button unread when the store reports an unread count", () => {
        mockUnreadCount.value = 3

        const {buttons} = mountButtons()

        expect(buttons.notifications.unread?.value).toBe(true)
    })

    it("marks the notifications button read when the store reports no unread count", () => {
        mockUnreadCount.value = 0

        const {buttons} = mountButtons()

        expect(buttons.notifications.unread?.value).toBe(false)
    })

    it("is unread when no read date has been stored yet", () => {
        mockFeeds.value = [{publicationDate: "2024-01-01T00:00:00Z"}]

        const {buttons} = mountButtons()

        expect(buttons.news.unread?.value).toBe(true)
    })

    it("is unread when the latest feed is newer than the last read date", () => {
        localStorage.setItem("feeds", "2024-01-01T00:00:00Z")
        mockFeeds.value = [{publicationDate: "2024-06-01T00:00:00Z"}]

        const {buttons} = mountButtons()

        expect(buttons.news.unread?.value).toBe(true)
    })

    it("is read once the last read date is at or after the latest feed", () => {
        localStorage.setItem("feeds", "2024-06-01T00:00:00Z")
        mockFeeds.value = [{publicationDate: "2024-01-01T00:00:00Z"}]

        const {buttons} = mountButtons()

        expect(buttons.news.unread?.value).toBe(false)
    })

    it("is read when there are no feeds at all", () => {
        localStorage.setItem("feeds", "2024-01-01T00:00:00Z")
        mockFeeds.value = []

        const {buttons} = mountButtons()

        expect(buttons.news.unread?.value).toBe(false)
    })

    it("is read when no read date has been stored yet and feeds are empty or loading", () => {
        mockFeeds.value = []

        const {buttons} = mountButtons()

        expect(buttons.news.unread?.value).toBe(false)
    })

    it("becomes unread when feeds arrive with no stored read date, then clears once read", async () => {
        const {buttons} = mountButtons()
        expect(buttons.news.unread?.value).toBe(false)

        mockFeeds.value = [{publicationDate: "2024-01-01T00:00:00Z"}]
        await nextTick()
        expect(buttons.news.unread?.value).toBe(true)

        const readDate = useStorage<string | null>(storageKeys.LAST_NEWS_READ_DATE, null)
        readDate.value = "2024-01-01T00:00:00Z"
        await nextTick()
        expect(buttons.news.unread?.value).toBe(false)
    })
})

describe("useContextButtons AI tab", () => {
    it("is hidden when the instance has AI disabled", () => {
        mockAiEnabled.value = false

        const {buttons} = mountButtons()

        expect(buttons.ai.hidden).toBe(true)
    })
})
