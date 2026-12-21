/** Reads a value completion: a trailing `:` marks a key, while any other colon belongs to the value (`AWS::EC2::VPC`). */
export function parseValueCompletion(completion: string): {label: string, isKey: boolean} {
    const isKey = completion.endsWith(":")
    return {label: isKey ? completion.slice(0, -1) : completion, isKey}
}
