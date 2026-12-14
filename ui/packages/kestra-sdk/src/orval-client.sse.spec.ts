/// <reference types="node" />
import {createServer, type IncomingMessage, type Server, type ServerResponse} from "node:http"
import type {AddressInfo} from "node:net"
import {afterEach, beforeEach, describe, expect, it} from "vitest"

import {configureOrvalClient} from "./orval-client"
import {handleRequest} from "./orval-spike/default"
import {followExecution} from "./orval-spike/executions"

const FOLLOW_PATH = "/api/v1/main/executions/exec-1/follow"
const SSE_HEADERS = {"content-type": "text/event-stream", "cache-control": "no-cache"}

const event = (id: string, state: string) => `id: ${id}\ndata: ${JSON.stringify({id: "exec-1", state: {current: state}})}\n\n`

describe("orval SSE client against a mock server", () => {
    let server: Server
    let handler: (request: IncomingMessage, response: ServerResponse, connection: number) => void
    let requests: IncomingMessage[]
    let closed: number

    beforeEach(async () => {
        requests = []
        closed = 0
        server = createServer((request, response) => {
            requests.push(request)
            request.socket.on("close", () => closed++)
            handler(request, response, requests.length)
        })
        await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
        const interceptors = configureOrvalClient({baseUrl: `http://127.0.0.1:${(server.address() as AddressInfo).port}`})
        interceptors.request.push((request) => {
            const headers = new Headers(request.headers)
            headers.set("X-Requested-With", "XMLHttpRequest")
            return new Request(request, {headers})
        })
    })

    afterEach(async () => {
        configureOrvalClient()
        server.closeAllConnections()
        await new Promise((resolve) => server.close(resolve))
    })

    it("parses typed events and resumes a dropped connection with Last-Event-ID", async () => {
        handler = (request, response, connection) => {
            response.writeHead(200, SSE_HEADERS)
            if (connection === 1) {
                response.write(event("1", "RUNNING"), () => request.socket.destroy())
            } else {
                response.write(event("2", "SUCCESS"))
            }
        }

        const controller = new AbortController()
        const states: (string | undefined)[] = []
        for await (const execution of await followExecution({executionId: "exec-1"}, {signal: controller.signal, retryDelay: 10})) {
            // `execution` is the generated `Execution` type, so `state.current` is checked by the compiler
            states.push(execution.state?.current)
            if (states.length === 2) controller.abort()
        }

        expect(states).toEqual(["RUNNING", "SUCCESS"])
        expect(requests.map((request) => request.url)).toEqual([FOLLOW_PATH, FOLLOW_PATH])
        expect(requests[0].headers["last-event-id"]).toBeUndefined()
        expect(requests[1].headers["last-event-id"]).toBe("1")
        expect(requests.map((request) => request.headers["x-requested-with"])).toEqual(["XMLHttpRequest", "XMLHttpRequest"])
        expect(requests[1].headers.accept).toBe("text/event-stream")
    })

    it("closes the connection and stops reconnecting once the signal aborts", async () => {
        handler = (_request, response) => {
            response.writeHead(200, SSE_HEADERS)
            response.write(event("1", "RUNNING"))
        }

        const controller = new AbortController()
        let received = 0
        for await (const execution of await followExecution({executionId: "exec-1"}, {signal: controller.signal, retryDelay: 10})) {
            expect(execution.id).toBe("exec-1")
            received++
            controller.abort()
        }

        await expect.poll(() => closed).toBe(1)
        await new Promise((resolve) => setTimeout(resolve, 100))
        expect(received).toBe(1)
        expect(requests).toHaveLength(1)
    })

    it("rejects with the status and the problem document when the stream is refused", async () => {
        handler = (_request, response) => {
            response.writeHead(404, {"content-type": "application/problem+json"})
            response.end(JSON.stringify({type: "about:blank", title: "Not Found", status: 404}))
        }

        await expect(followExecution({executionId: "exec-1"})).rejects.toMatchObject({status: 404, info: {title: "Not Found"}})
        expect(requests).toHaveLength(1)
    })

    it("buffers the whole body of a mixed JSON and SSE operation instead of streaming it", async () => {
        let finish = () => {}
        handler = (_request, response) => {
            response.writeHead(200, SSE_HEADERS)
            response.write("data: {\"jsonrpc\":\"2.0\",\"id\":1}\n\n")
            finish = () => response.end()
        }

        let settled = false
        const call = handleRequest().finally(() => {settled = true})
        await expect.poll(() => requests.length).toBe(1)
        await new Promise((resolve) => setTimeout(resolve, 100))
        expect(settled).toBe(false)

        finish()
        await expect(call).resolves.toBe("data: {\"jsonrpc\":\"2.0\",\"id\":1}\n\n")
        expect(requests[0].headers.accept).not.toBe("text/event-stream")
    })
})
