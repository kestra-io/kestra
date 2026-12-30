/** Reads a value completion: a trailing `:` marks a key, while any other colon belongs to the value (`AWS::EC2::VPC`). */
export function parseValueCompletion(completion: string): {label: string, isKey: boolean} {
    const isKey = completion.endsWith(":")
    return {label: isKey ? completion.slice(0, -1) : completion, isKey}
}

/** The columns of the value under the cursor, colons included, starting right after the colon of `key` when no space follows it. */
export function valueColumns(line: string, column: number, key: string): {startColumn: number, endColumn: number} {
    const typed = /[^}%\s'"]*$/.exec(line.slice(0, column - 1))?.[0] ?? ""
    const rest = /^[^}%\s'"]*/.exec(line.slice(column - 1))?.[0] ?? ""
    const value = typed.startsWith(`${key}:`) ? typed.slice(key.length + 1) : typed
    return {startColumn: column - value.length, endColumn: column + rest.length}
}
