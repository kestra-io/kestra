import {afterAll, beforeEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h, KeepAlive, nextTick, ref} from "vue"
import ContextNews from "./ContextNews.vue"
import {i18nMount} from "../../../tests/unit/i18nMount"
import {storageKeys} from "../../utils/constants"

interface FeedItem {
    id: string;
    publicationDate: string;
    title: string;
    link: string;
    href?: string;
    image?: string;
}

const mockFeeds = ref<FeedItem[]>([])

vi.mock("../../stores/api", () => ({
    useApiStore: () => ({
        get feeds() {
            return mockFeeds.value
        },
    }),
}))

vi.mock("../../composables/useScrollMemory", () => ({
    useScrollMemory: vi.fn(),
}))

const messages = {
    feeds: {
        heading: "All things Kestra.",
        subheading: "The latest updates, guides and stories",
    },
}

function feedItem(overrides: Partial<FeedItem> = {}): FeedItem {
    return {
        id: "feed-1",
        publicationDate: "2026-12-04T00:00:00Z",
        title: "Kestra 2.1 is now available!",
        link: "https://kestra.io/blogs/kestra-2-1",
        ...overrides,
    }
}

function mountNews() {
    return i18nMount(ContextNews, {messages})
}

describe("ContextNews", () => {
    beforeEach(() => {
        localStorage.clear()
        mockFeeds.value = []
    })

    afterAll(() => {
        localStorage.clear()
    })

    it("does not throw when opened before news has loaded", async () => {
        const wrapper = mountNews()
        await nextTick()

        expect(wrapper.findAll("[data-test='context-news-open-in-new-link']")).toHaveLength(0)
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBeNull()
    })

    it("marks news as read once feeds finish loading while the tab is open", async () => {
        const wrapper = mountNews()
        await nextTick()
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBeNull()

        mockFeeds.value = [
            feedItem({id: "feed-2", publicationDate: "2026-12-04T00:00:00Z", title: "Latest webinar"}),
            feedItem({id: "feed-1", publicationDate: "2026-12-01T00:00:00Z", title: "Kestra 2.1"}),
        ]
        await nextTick()

        expect(wrapper.findAll("[data-test='context-news-open-in-new-link']")).toHaveLength(2)
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBe("2026-12-04T00:00:00Z")
    })

    it("marks news as read immediately when opened after feeds have already loaded", async () => {
        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]

        const wrapper = mountNews()
        await nextTick()

        expect(wrapper.findAll("[data-test='context-news-open-in-new-link']")).toHaveLength(1)
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBe("2026-12-04T00:00:00Z")
    })

    it("updates the read date when newer news is present than previously stored", async () => {
        localStorage.setItem(storageKeys.LAST_NEWS_READ_DATE, "2026-09-09T00:00:00Z")
        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]

        mountNews()
        await nextTick()

        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBe("2026-12-04T00:00:00Z")
    })

    it("does not mark news as read while deactivated in KeepAlive, and marks read on reactivation", async () => {
        const activeTab = ref<"news" | "docs">("news")
        const OtherTab = defineComponent({render: () => h("div")})
        const Host = defineComponent({
            setup: () => () => h(KeepAlive, null, () => (activeTab.value === "news" ? h(ContextNews) : h(OtherTab))),
        })

        i18nMount(Host, {messages})
        await nextTick()
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBeNull()

        activeTab.value = "docs"
        await nextTick()

        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]
        await nextTick()
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBeNull()

        activeTab.value = "news"
        await nextTick()
        expect(localStorage.getItem(storageKeys.LAST_NEWS_READ_DATE)).toBe("2026-12-04T00:00:00Z")
    })
})

