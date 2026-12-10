import type {useClient} from "@kestra-io/kestra-sdk"
import type {RouteLocationRaw} from "vue-router"
import moment, {type Moment} from "moment-timezone"
import {apiUrl} from "override/utils/route"
import type {Execution} from "../stores/executions"

type KestraClient = ReturnType<typeof useClient>

export function waitFor($http: KestraClient, execution: {id: string}, predicate: (data: any) => boolean) {
    return new Promise((resolve) => {
        const callback = () => {
            $http.get(`${apiUrl()}/executions/${execution.id}`).then(response => {
                const result = predicate(response.data)

                if (result === true) {
                    resolve(response.data)
                } else {
                    window.setTimeout(() => {
                        callback()
                    }, 300)
                }
            })

        }

        window.setTimeout(() => {
            callback()
        }, 300)
    })
}

export function findTaskRunsByState(execution: Execution, state: string)  {
    return (execution.taskRunList ?? []).filter((taskRun) => taskRun.state?.current === state)
}

export function statePredicate(execution: Execution, current: {state: {histories?: any[]}}) {
    return (current.state.histories?.length ?? 0) >= (execution.state.histories?.length ?? 0)
}

export function waitForState($http: KestraClient, execution: Execution) {
    return waitFor($http, execution, (current) => {
        return statePredicate(execution, current)
    })
}

const RELATIVE_TIME_RANGES = ["PT24H", "PT48H", "PT168H", "PT720H", "PT8760H"]

export type LoopParentExecution = {
    id: string;
    state?: {startDate?: string; endDate?: string};
}

export function loopIterationsRoute(
    parent: LoopParentExecution | undefined,
    taskId?: string,
    extraQuery: Record<string, string> = {},
    now?: Moment,
): RouteLocationRaw {
    return {
        name: "executions/list",
        query: {
            "filters[parentId][EQUALS]": parent?.id,
            "filters[kind][EQUALS]": "LOOP",
            ...(taskId ? {"filters[taskId][EQUALS]": taskId} : {}),
            ...extraQuery,
            ...parentTimeBound(parent?.state, now),
        },
    }
}

function parentTimeBound(state: LoopParentExecution["state"], now: Moment | undefined): Record<string, string> {
    if (!state?.startDate) {
        return {}
    }

    const startDate = moment(state.startDate).toISOString()
    if (state.endDate) {
        return {
            "filters[startDate][GREATER_THAN_OR_EQUAL_TO]": startDate,
            "filters[endDate][LESS_THAN_OR_EQUAL_TO]": moment(state.endDate).toISOString(),
        }
    }

    const age = (now ?? moment()).diff(startDate)
    const timeRange = RELATIVE_TIME_RANGES.find(range => moment.duration(range).asMilliseconds() > age)
    return timeRange
        ? {"filters[timeRange][EQUALS]": timeRange}
        : {"filters[startDate][GREATER_THAN_OR_EQUAL_TO]": startDate}
}
