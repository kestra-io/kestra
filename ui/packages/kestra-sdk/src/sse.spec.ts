/// <reference types="node" />
import {createServer, type IncomingMessage, type Server, type ServerResponse} from "node:http"
import type {AddressInfo} from "node:net"
import {afterEach, describe, expect, it} from "vitest"

import {configureClient} from "./index"
import {followExecution} from "./generated/executions"

type Handler = (request: IncomingMessage, response: ServerResponse) => void

let server: Server | undefined

async function serve(handler: Handler): Promise<void> {
    server = createServer(handler)
    await new Promise<void>((resolve) => server?.listen(0, "127.0.0.1", resolve))
    const {port} = server.address() as AddressInfo
    configureClient({baseUrl: `http://127.0.0.1:${port}`})
}

function streamOf(...chunks: string[]): Handler {
    return (_request, response) => {
        response.writeHead(200, {"Content-Type": "text/event-stream"})
        chunks.forEach((chunk, index) => setTimeout(() => response.write(chunk), index * 20))
        setTimeout(() => response.end(), chunks.length * 20)
    }
}

async function collect(stream: AsyncIterable<unknown>, limit = Infinity): Promise<unknown[]> {
    const events: unknown[] = []
    for await (const event of stream) {
        events.push(event)
        if (events.length >= limit) break
    }
    return events
}

const follow = (options: Parameters<typeof followExecution>[1] = {reconnect: false}) =>
    followExecution({tenant: "main", executionId: "abc"}, options)

describe("stream operations", () => {
    afterEach(async () => {
        server?.closeAllConnections()
        await new Promise((resolve) => server?.close(resolve))
    })

    it("yields the id and the event name next to the parsed data", async () => {
        await serve(streamOf("id: 7\nevent: progress\ndata: {\"id\":\"abc\"}\n\n"))

        expect(await collect(await follow())).toEqual([{id: "7", event: "progress", data: {id: "abc"}}])
    })

    it("yields an event that carries no data, as the closing `end` event does", async () => {
        await serve(streamOf("data: {\"id\":\"abc\"}\n\n", "id: end\nevent: end\n\n"))

        expect(await collect(await follow())).toEqual([
            {data: {id: "abc"}},
            {id: "end", event: "end"},
        ])
    })

    it("joins the lines of a multi-line data field", async () => {
        await serve(streamOf("data: {\"id\":\ndata: \"abc\"}\n\n", "data: first\ndata: second\n\n"))

        expect(await collect(await follow())).toEqual([
            {data: {id: "abc"}},
            {data: "first\nsecond"},
        ])
    })

    it("reassembles an event split across chunks, mid-line and between a CR and its LF", async () => {
        await serve(streamOf("id: 1\r", "\ndata: {\"id\":", "\"abc\"}\r\n\r", "\n"))

        expect(await collect(await follow())).toEqual([{id: "1", data: {id: "abc"}}])
    })

    it("reconnects with the last event id once the server closes the stream", async () => {
        const lastEventIds: (string | undefined)[] = []
        await serve((request, response) => {
            const lastEventId = request.headers["last-event-id"] as string | undefined
            lastEventIds.push(lastEventId)
            response.writeHead(200, {"Content-Type": "text/event-stream"})
            response.end(lastEventId ? "id: 2\ndata: \"second\"\n\n" : "id: 1\ndata: \"first\"\n\n")
        })

        const events = await collect(await follow({retryDelay: 10}), 2)

        expect(events).toEqual([{id: "1", data: "first"}, {id: "2", data: "second"}])
        expect(lastEventIds).toEqual([undefined, "1"])
    })

    it("rejects with the problem the server answered instead of opening a stream", async () => {
        await serve((_request, response) => {
            response.writeHead(404, {"Content-Type": "application/problem+json"})
            response.end(JSON.stringify({type: "about:blank", title: "Not Found", status: 404, detail: "No execution abc."}))
        })

        await expect(follow()).rejects.toMatchObject({status: 404, problem: {detail: "No execution abc."}})
    })
})
