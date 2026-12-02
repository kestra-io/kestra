import type {Schema} from "../components/tasks/getTaskComponent"
import {getValueAtJsonPath} from "../../../utils/utils"

type DataSchema = Omit<Partial<Schema>, "allOf"> & {allOf?: Partial<Schema>[]}

/** The data source a chart definition is specialised for; a documented `data` holds its `$ref` inside `allOf`. */
export function chartDataType(chartSchema: {properties?: Record<string, DataSchema>} | undefined, fullSchema: Record<string, unknown>): string | undefined {
    const data = chartSchema?.properties?.data
    const ref = data?.$ref ?? data?.allOf?.find((branch) => branch.$ref)?.$ref
    const resolved: Partial<Schema> | undefined = ref ? getValueAtJsonPath(fullSchema, ref) : data
    return resolved?.properties?.type?.const
}
