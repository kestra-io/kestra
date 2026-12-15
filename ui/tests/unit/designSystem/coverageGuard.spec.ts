import {dirname, resolve} from "node:path"
import {fileURLToPath} from "node:url"
import {describe, expect, it} from "vitest"
import {uncoveredComponents} from "./coverageGuard"

const DESIGN_SYSTEM = resolve(dirname(fileURLToPath(import.meta.url)), "../../../packages/design-system")

const WITHOUT_STORY = new Set([
    "KsBacktop", "KsBreadcrumbColumn", "KsBreadcrumbMenu", "KsBulkSelect", "KsCarousel", "KsCarouselItem", "KsCol",
    "KsContainer", "KsDescriptions", "KsDescriptionsItem", "KsHeader", "KsListingPage", "KsMain", "KsOption",
    "KsOptionGroup", "KsPageHeader", "KsResult", "KsRow", "KsSubMenu",
])

const WITHOUT_TEST = new Set([
    "KsBacktop", "KsCarousel", "KsCol", "KsContainer", "KsHeader", "KsJsonTree", "KsListingPage", "KsMain",
    "KsPageHeader", "KsRadioButton", "KsResult",
])

describe("design-system component coverage", () => {
    const coverage = uncoveredComponents([resolve(DESIGN_SYSTEM, "src"), resolve(DESIGN_SYSTEM, "tests")])

    it("ships every new Ks component with a story", () => {
        const missing = coverage.withoutStory.filter((name) => !WITHOUT_STORY.has(name))
        expect(missing, `Add a *.stories.ts next to each new component:\n${missing.join("\n")}`).toEqual([])
    })

    it("ships every new Ks component with a test", () => {
        const missing = coverage.withoutTest.filter((name) => !WITHOUT_TEST.has(name))
        expect(missing, `Add a *.spec.ts covering each new component:\n${missing.join("\n")}`).toEqual([])
    })

    it("drops a component from the backlog once it is covered", () => {
        const storyless = new Set(coverage.withoutStory)
        const untested = new Set(coverage.withoutTest)
        const stale = [
            ...[...WITHOUT_STORY].filter((name) => !storyless.has(name)).map((name) => `${name} now has a story`),
            ...[...WITHOUT_TEST].filter((name) => !untested.has(name)).map((name) => `${name} now has a test`),
        ]
        expect(stale, `Remove these names from the backlog in coverageGuard.spec.ts:\n${stale.join("\n")}`).toEqual([])
    })
})
