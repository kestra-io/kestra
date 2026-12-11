import {describe, expect, it} from "vitest"
import {createI18n} from "vue-i18n"
import type {Notification} from "@kestra-io/kestra-sdk"
import {notificationTitle} from "./notificationTitle"

const {global: i18n} = createI18n({
    legacy: false,
    locale: "en-US",
    missingWarn: false,
    fallbackWarn: false,
    messages: {
        "en-US": {
            notifications: {
                operation: {
                    requested: {
                        EXECUTION_KILL: "Kill requested for {count} execution | Kill requested for {count} executions",
                        WORKER_OPERATION: "{operation} requested on worker {worker}",
                    },
                    names: {EchoWorkerOperation: "Echo"},
                },
            },
        },
    },
})

function notification(overrides: Partial<Notification> = {}): Notification {
    return {
        type: "ASYNC_OPERATION",
        title: "io.kestra.core.utils.EchoWorkerOperation",
        createdDate: "2026-01-01T00:00:00Z",
        updatedDate: "2026-01-01T00:00:00Z",
        ...overrides,
    }
}

function title(overrides: Partial<Notification>) {
    return notificationTitle(notification(overrides), i18n.t, i18n.te)
}

describe("notificationTitle", () => {
    it("names the operation and what it targets from the details of the notification", () => {
        expect(title({
            asyncOperationType: "WORKER_OPERATION",
            details: {operation: "io.kestra.core.utils.EchoWorkerOperation", worker: "worker-1"},
        })).toBe("Echo requested on worker worker-1")
    })

    it("falls back to the class name of an operation that has no translated name", () => {
        expect(title({
            asyncOperationType: "WORKER_OPERATION",
            details: {operation: "io.kestra.core.utils.SleepWorkerOperation", worker: "worker-1"},
        })).toBe("SleepWorkerOperation requested on worker worker-1")
    })

    it("counts the items of a bulk operation", () => {
        expect(title({asyncOperationType: "EXECUTION_KILL", totalItems: 2})).toBe("Kill requested for 2 executions")
    })

    it("keeps the stored title of an operation type with no translation", () => {
        expect(title({asyncOperationType: "PLUGIN_INSTALL", title: "Install of plugin-script"})).toBe("Install of plugin-script")
    })
})
