import {describe, it, expect, vi, beforeEach} from "vitest"
import {flushPromises} from "@vue/test-utils"
import {setActivePinia} from "pinia"

import {i18nMount} from "../../../tests/unit/i18nMount"
import {routedPinia} from "../../../tests/unit/memoryRouter"
import PublishedDefinition from "./PublishedDefinition.vue"
import {useFlowStore, type FlowRevision} from "../../stores/flow"
import {usePluginsStore} from "../../stores/plugins"
import {storageKeys} from "../../utils/constants"

function revision(id: string, revisionNumber: number, draft: boolean): FlowRevision {
    return {id, namespace: "company.team", revision: revisionNumber, tasks: [], disabled: false, deleted: false, draft, source: `id: ${id}`}
}

describe("PublishedDefinition", () => {
    beforeEach(() => {
        localStorage.setItem(storageKeys.FLOW_OVERVIEW_DEFINITION_VIEW, "source")
    })

    it("drops the revisions of a flow the reader already left", async () => {
        const pinia = routedPinia()
        setActivePinia(pinia)
        const flowStore = useFlowStore()
        vi.spyOn(usePluginsStore(), "fetchIcons").mockResolvedValue(undefined as never)
        let answerSlow: (revisions: FlowRevision[]) => void = () => {}
        vi.spyOn(flowStore, "loadRevisions").mockImplementationOnce(() => new Promise(resolve => {answerSlow = resolve}))

        flowStore.flow = {...revision("slow", 3, true), source: "id: slow"}
        const wrapper = i18nMount(PublishedDefinition, {messages: {published_definition: {revision: "Revision {revision}"}}, global: {plugins: [pinia], stubs: {KsEditor: {template: "<div />"}}}})
        await flushPromises()

        flowStore.flow = {...revision("fast", 2, false), source: "id: fast"}
        await flushPromises()
        answerSlow([revision("slow", 1, false), revision("slow", 3, true)])
        await flushPromises()

        expect(wrapper.find("[data-test=published-definition-revision]").text()).toBe("Revision 2")
    })
})
