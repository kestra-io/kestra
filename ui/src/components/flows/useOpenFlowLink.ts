import {inject} from "vue"
import {useRouter} from "vue-router"
import {openFlowInNewTab} from "../../utils/openFlow"
import {toSubflowReference} from "../../services/subflowReferences"
import {SUBFLOW_OPEN_TAB_INJECTION_KEY} from "./subflowPanelKeys"

export interface FlowLink {
    namespace: string
    id: string
    revision?: number
    executionId?: string
}

export function useOpenFlowLink() {
    const router = useRouter()
    const openSubflowTab = inject(SUBFLOW_OPEN_TAB_INJECTION_KEY, undefined)

    return (link: FlowLink) => {
        const target = link.executionId ? undefined : toSubflowReference({namespace: link.namespace, flowId: link.id, revision: link.revision})
        if (openSubflowTab && target) {
            openSubflowTab(target)
            return
        }
        openFlowInNewTab({namespace: link.namespace, flowId: link.id, executionId: link.executionId, tab: "overview"}, router)
    }
}
