import {afterAll, beforeEach, describe, expect, it, vi} from "vitest"
import {defineComponent, h, KeepAlive, nextTick, ref} from "vue"
import ContextNews from "./ContextNews.vue"
import {mount} from "@vue/test-utils"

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

const globalConfig = {
    mocks: {$t: (key: string) => messages.feeds[key.replace("feeds.", "") as keyof typeof messages.feeds] ?? key},
    stubs: {
        ContextInfoContent: {template: "<div><slot /></div>"},
        KsDateAgo: true,
    },
}

function mountNews() {
    return mount(ContextNews, {global: globalConfig})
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
        expect(localStorage.getItem("feeds")).toBeNull()
    })

    it("marks news as read once feeds finish loading while the tab is open", async () => {
        const wrapper = mountNews()
        await nextTick()
        expect(localStorage.getItem("feeds")).toBeNull()

        mockFeeds.value = [
            feedItem({id: "feed-2", publicationDate: "2026-12-04T00:00:00Z", title: "Latest webinar"}),
            feedItem({id: "feed-1", publicationDate: "2026-12-01T00:00:00Z", title: "Kestra 2.1"}),
        ]
        await nextTick()

        expect(wrapper.findAll("[data-test='context-news-open-in-new-link']")).toHaveLength(2)
        expect(localStorage.getItem("feeds")).toBe("2026-12-04T00:00:00Z")
    })

    it("marks news as read immediately when opened after feeds have already loaded", async () => {
        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]

        const wrapper = mountNews()
        await nextTick()

        expect(wrapper.findAll("[data-test='context-news-open-in-new-link']")).toHaveLength(1)
        expect(localStorage.getItem("feeds")).toBe("2026-12-04T00:00:00Z")
    })

    it("updates the read date when newer news is present than previously stored", async () => {
        localStorage.setItem("feeds", "2026-09-09T00:00:00Z")
        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]

        mountNews()
        await nextTick()

        expect(localStorage.getItem("feeds")).toBe("2026-12-04T00:00:00Z")
    })

    it("does not mark news as read while deactivated in KeepAlive, and marks read on reactivation", async () => {
        const activeTab = ref<"news" | "docs">("news")
        const OtherTab = defineComponent({render: () => h("div")})
        const Host = defineComponent({
            setup: () => () => h(KeepAlive, null, () => (activeTab.value === "news" ? h(ContextNews) : h(OtherTab))),
        })

        mount(Host, {global: globalConfig})
        await nextTick()
        expect(localStorage.getItem("feeds")).toBeNull()

        activeTab.value = "docs"
        await nextTick()

        mockFeeds.value = [feedItem({publicationDate: "2026-12-04T00:00:00Z"})]
        await nextTick()
        expect(localStorage.getItem("feeds")).toBeNull()

        activeTab.value = "news"
        await nextTick()
        expect(localStorage.getItem("feeds")).toBe("2026-12-04T00:00:00Z")
    })
})

