import {describe, expect, it, vi} from "vitest"
import {createMemoryHistory, createRouter} from "vue-router"
import {flushPromises, RouterLinkStub} from "@vue/test-utils"
import {dateUtils, dayjs} from "@kestra-io/design-system"
import {useMiscStore} from "override/stores/misc"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import {routedPinia} from "../../../../tests/unit/memoryRouter"
import Usages from "./Usages.vue"

const day = {
    groupBy: "day",
    duration: {count: 3, sum: "PT2H5M"},
    taskRunsDuration: {count: 7, sum: "PT3H20M"},
}

const messages = {
    "last 24 hours": "last 24 hours",
    "last 7 days": "last 7 days",
    "last 30 days": "last 30 days",
    "since {date}": "since {date}",
}

const dayStartingAgo = (days: number, count: number) => ({
    groupBy: "day",
    startDate: dayjs.utc().subtract(days, "day").startOf("day").toISOString(),
    duration: {count, sum: "PT1M"},
    taskRunsDuration: {count, sum: "PT1M"},
})

async function mountUsages(props: object) {
    const wrapper = i18nMount(Usages, {props, messages, global: {plugins: [routedPinia()]}})
    await flushPromises()
    return wrapper
}

async function cardLinks(fetchedUsages: object, period: 1 | 7 | 30 = 1) {
    const wrapper = i18nMount(Usages, {props: {fetchedUsages, period}, messages, global: {plugins: [routedPinia()], stubs: {RouterLink: RouterLinkStub}}})
    await flushPromises()
    return Object.fromEntries(
        wrapper.findAllComponents(RouterLinkStub).map((link) => [
            link.find("[data-test=usage-card-label]").text(),
            link.props("to") as {name: string; query?: Record<string, string>},
        ]),
    )
}

async function subtitles(props: object) {
    const wrapper = await mountUsages(props)
    return wrapper
        .findAll(".subtitle")
        .map((subtitle) => subtitle.text())
        .filter((text) => !text.startsWith("usage hint"))
}

async function cardValues(fetchedUsages: object) {
    const wrapper = await mountUsages({fetchedUsages})
    return Object.fromEntries(
        wrapper.findAll("[data-test=usage-card]").map((card) => [
            card.find("[data-test=usage-card-label]").text(),
            card.find("[data-test=usage-card-value]").text(),
        ]),
    )
}

describe("Usages", () => {
    it("shouldLeaveTheTutorialNamespaceOutOfTheFlowsListTheFlowBasedCardsLinkTo", async () => {
        const wrapper = i18nMount(Usages, {props: {fetchedUsages: {}}, messages, global: {plugins: [routedPinia()], stubs: {RouterLink: RouterLinkStub}}})
        await flushPromises()

        const links = Object.fromEntries(wrapper.findAllComponents(RouterLinkStub).map((link) => [link.text().split(/\d/)[0].trim(), link.props("to")]))
        const withoutTutorial = {name: "flows/list", query: {"filters[namespace][NOT_IN]": "tutorial"}}
        expect(links.flows).toEqual(withoutTutorial)
        expect(links["usage tasks"]).toEqual(withoutTutorial)
        expect(links["usage task runners"]).toEqual(withoutTutorial)
    })

    it("shouldOpenTheManageTabWhenTheTriggersCardIsClicked", async () => {
        const links = await cardLinks({})

        expect(links.triggers).toEqual({name: "admin/triggers", params: {tab: "manage"}, query: undefined})
    })

    it("shouldStartTheExecutionLinksAtTheBeginningOfTheWindowAndLeaveDurationsUnlinked", async () => {
        vi.useFakeTimers({toFake: ["Date"]})
        vi.setSystemTime(new Date("2026-12-02T15:42:10.000Z"))
        const windowStart = "2026-11-25T15:42:10.000Z"
        const links = await cardLinks({}, 7)
        vi.useRealTimers()

        const withWindow = {name: "executions/list", query: {"filters[startDate][GREATER_THAN_OR_EQUAL_TO]": windowStart}}
        expect(links.executions).toEqual(withWindow)
        expect(links["task runs"]).toEqual(withWindow)
        expect(links["executions duration (in minutes)"]).toBeUndefined()
        expect(links["task runs duration (in minutes)"]).toBeUndefined()
    })

    it("shouldStartTheExecutionLinksAtTheFirstDayWithDataWhenTheDataIsYoungerThanTheWindow", async () => {
        const fetchedUsages = {executions: {dailyExecutionsCount: [dayStartingAgo(11, 2), dayStartingAgo(1, 5)]}}
        const links = await cardLinks(fetchedUsages, 30)

        expect(links.executions?.query).toEqual({
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": dayjs.utc().startOf("day").subtract(11, "day").toISOString(),
        })
    })

    it("shouldCountTheParentNamespacesWhenTheBackendReturnsTheTreeCount", async () => {
        const values = await cardValues({flows: {namespacesCount: 3, namespacesTreeCount: 6}})

        expect(values.namespaces).toBe("6")
    })

    it("shouldFallBackToTheLeafNamespacesCountWhenTheBackendHasNoTreeCount", async () => {
        const values = await cardValues({flows: {namespacesCount: 3}})

        expect(values.namespaces).toBe("3")
    })

    it("shouldStartTheExecutionLinksAtTheInstantTheBackendStartsCountingFrom", async () => {
        vi.useFakeTimers({toFake: ["Date"]})
        vi.setSystemTime(new Date("2026-12-02T15:42:10.000Z"))
        const links = await cardLinks({}, 1)
        vi.useRealTimers()

        expect(links.executions?.query).toEqual({"filters[startDate][GREATER_THAN_OR_EQUAL_TO]": "2026-12-01T15:42:10.000Z"})
    })

    it("shouldDescribeWhatEachFlowBasedCardCounts", async () => {
        const wrapper = await mountUsages({fetchedUsages: {flows: {namespacesTreeCount: 6}}})
        const hints = Object.fromEntries(
            wrapper.findAll("[data-test=usage-card]").map((card) => [
                card.find("[data-test=usage-card-label]").text(),
                card.find(".subtitle").exists() ? card.find(".subtitle").text() : undefined,
            ]),
        )

        expect(hints.namespaces).toBe("usage hint namespaces")
        expect(hints.flows).toBe("usage hint flows")
        expect(hints["usage tasks"]).toBe("usage hint tasks")
        expect(hints["usage task runners"]).toBe("usage hint task runners")
        expect(hints.triggers).toBe("usage hint triggers")
    })

    it("shouldNotClaimParentNamespacesWhenTheCountIsTheLeafFallback", async () => {
        const wrapper = await mountUsages({fetchedUsages: {flows: {namespacesCount: 3}}})
        const namespacesCard = wrapper.findAll("[data-test=usage-card]")
            .find((card) => card.find("[data-test=usage-card-label]").text() === "namespaces")

        expect(namespacesCard?.find(".subtitle").exists()).toBe(false)
    })

    it("shouldLeaveEveryCardUnlinkedOnTheInstanceView", async () => {
        const router = createRouter({
            history: createMemoryHistory(),
            routes: [{name: "admin/stats", path: "/:tenant?/admin/stats/:type?", component: {render: () => null}}],
        })
        await router.push({name: "admin/stats", params: {type: "instance"}})
        const wrapper = i18nMount(Usages, {props: {fetchedUsages: {}}, messages, global: {plugins: [router, routedPinia()], stubs: {RouterLink: RouterLinkStub}}})
        await flushPromises()

        expect(wrapper.findAllComponents(RouterLinkStub)).toHaveLength(0)
    })

    it("shouldSumDurationsInMinutesWhenTotalExceedsOneHour", async () => {
        const values = await cardValues({executions: {dailyExecutionsCount: [day, day]}})

        expect(values["executions duration (in minutes)"]).toBe("250")
        expect(values["task runs duration (in minutes)"]).toBe("400")
        expect(values["task runs"]).toBe("14")
    })

    it("shouldIgnoreDaysWhenTaskRunsDurationIsMissing", async () => {
        const values = await cardValues({
            executions: {dailyExecutionsCount: [{groupBy: "day", duration: {count: 1, sum: "PT10M"}}]},
        })

        expect(values["task runs"]).toBe("0")
        expect(values["task runs duration (in minutes)"]).toBe("0")
    })

    it("shouldNameTheWindowInTheSubtitleOfEveryExecutionCard", async () => {
        const usagesSince = (days: number) => ({executions: {dailyExecutionsCount: [dayStartingAgo(days, 1)]}})

        expect(await subtitles({fetchedUsages: usagesSince(1)})).toEqual(Array(4).fill("last 24 hours"))
        expect(await subtitles({fetchedUsages: usagesSince(7), period: 7})).toEqual(Array(4).fill("last 7 days"))
        expect(await subtitles({fetchedUsages: usagesSince(30), period: 30})).toEqual(Array(4).fill("last 30 days"))
    })

    it("shouldGiveTheStartDateWhenTheDataDoesNotCoverTheWindow", async () => {
        const fetchedUsages = {executions: {dailyExecutionsCount: [dayStartingAgo(12, 0), dayStartingAgo(11, 2), dayStartingAgo(1, 5)]}}
        const since = dateUtils.dateFilter(dayjs().subtract(11, "day").startOf("day").toDate(), "D MMM")

        expect(await subtitles({fetchedUsages, period: 30})).toEqual(Array(4).fill(`since ${since}`))
    })

    it("shouldKeepTheWindowNameWhenTheDataStartsWithTheWindow", async () => {
        const fetchedUsages = {executions: {dailyExecutionsCount: [dayStartingAgo(7, 3), dayStartingAgo(2, 1)]}}

        expect(await subtitles({fetchedUsages, period: 7})).toEqual(Array(4).fill("last 7 days"))
    })

    it("shouldKeepTheWindowNameWhenThereAreNoExecutionsAtAll", async () => {
        const fetchedUsages = {executions: {dailyExecutionsCount: [dayStartingAgo(1, 0), dayStartingAgo(0, 0)]}}

        expect(await subtitles({fetchedUsages, period: 30})).toEqual(Array(4).fill("last 30 days"))
    })

    it("shouldLoadTheUsagesAgainWhenThePeriodChanges", async () => {
        const wrapper = i18nMount(Usages, {global: {plugins: [routedPinia()]}})
        const loadAllUsages = vi.spyOn(useMiscStore(), "loadAllUsages").mockResolvedValue({})
        await flushPromises()
        expect(wrapper.find("[data-test=usage-period]").exists()).toBe(true)

        await wrapper.setProps({period: 30})
        await flushPromises()

        expect(loadAllUsages).toHaveBeenLastCalledWith(30)
    })

    it("shouldDropAStaleResponseWhenThePeriodChangedAgainBeforeItLanded", async () => {
        const withExecutions = (count: number) => ({executions: {dailyExecutionsCount: [dayStartingAgo(0, count)]}})
        let resolveSlow: (value: object) => void = () => undefined
        const wrapper = i18nMount(Usages, {messages, global: {plugins: [routedPinia()]}})
        const loadAllUsages = vi.spyOn(useMiscStore(), "loadAllUsages")
            .mockImplementationOnce(() => new Promise((resolve) => { resolveSlow = resolve }))
            .mockResolvedValueOnce(withExecutions(2) as never)
        await flushPromises()

        await wrapper.setProps({period: 30})
        await wrapper.setProps({period: 1})
        await flushPromises()
        resolveSlow(withExecutions(99))
        await flushPromises()

        const values = wrapper.findAll("[data-test=usage-card-value]").map((card) => card.text())
        expect(loadAllUsages).toHaveBeenCalledTimes(2)
        expect(values).toContain("2")
        expect(values).not.toContain("99")
    })
})
