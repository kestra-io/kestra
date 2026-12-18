/** One server-sent event as the SDK yields it: the payload with the event's own `id` and `event` name. */
export interface KestraSseEvent<T = unknown> {
    id?: string
    event?: string
    data: T
}

const LINE_BREAK = /\r\n|\r|\n/

function parseData(data: string | undefined): unknown {
    if (data === undefined) return undefined
    try {
        return JSON.parse(data)
    } catch {
        return data
    }
}

function encodeEvent(lines: string[]): string {
    const passthrough: string[] = []
    const data: string[] = []
    let id: string | undefined
    let event: string | undefined
    for (const line of lines) {
        const colon = line.indexOf(":")
        const field = colon === -1 ? line : line.slice(0, colon)
        const value = colon === -1 ? "" : line.slice(colon + 1).replace(/^ /, "")
        if (field === "data") {
            data.push(value)
            continue
        }
        if (field === "id") id = value
        if (field === "event") event = value
        passthrough.push(line)
    }
    // A comment-only block is a keep-alive, not an event.
    if (data.length === 0 && id === undefined && event === undefined) return `${lines.join("\n")}\n\n`
    const envelope: KestraSseEvent = {id, event, data: parseData(data.length > 0 ? data.join("\n") : undefined)}
    // Always one `data:` line, or the SSE dispatch rules drop an event that had none (Kestra's `id: end`).
    return `${[...passthrough, `data: ${JSON.stringify(envelope)}`].join("\n")}\n\n`
}

/**
 * Re-emits a `text/event-stream` body with each event's `data` replaced by one JSON line, `{id, event, data}`.
 * The `id:` lines stay, since the generated reader takes `Last-Event-ID` from them when it reconnects.
 */
export function withEventEnvelope(response: Response): Response {
    if (!response.body) return response
    const decoder = new TextDecoder()
    const encoder = new TextEncoder()
    let buffer = ""
    let lines: string[] = []

    const drain = (controller: TransformStreamDefaultController<Uint8Array>, flush: boolean) => {
        for (;;) {
            const match = LINE_BREAK.exec(buffer)
            // A trailing `\r` may be the first half of a `\r\n` split across two chunks.
            if (!match || (!flush && match[0] === "\r" && match.index === buffer.length - 1)) break
            const line = buffer.slice(0, match.index)
            buffer = buffer.slice(match.index + match[0].length)
            if (line !== "") {
                lines.push(line)
                continue
            }
            if (lines.length > 0) controller.enqueue(encoder.encode(encodeEvent(lines)))
            lines = []
        }
    }

    const body = response.body.pipeThrough(new TransformStream<Uint8Array, Uint8Array>({
        transform(chunk, controller) {
            buffer += decoder.decode(chunk, {stream: true})
            drain(controller, false)
        },
        flush(controller) {
            buffer += decoder.decode()
            drain(controller, true)
        },
    }))
    return new Response(body, {status: response.status, statusText: response.statusText, headers: response.headers})
}
