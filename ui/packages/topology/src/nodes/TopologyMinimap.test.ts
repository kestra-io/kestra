import {afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {nextTick} from "vue"
import {flushPromises} from "@vue/test-utils"
import {i18nMount} from "../../../../tests/unit/i18nMount"
import TopologyMinimap from "./TopologyMinimap.vue"
import type {MinimapItem} from "../utils/minimap"

const TASK_TOKEN = "--ks-border-strong"
const LIGHT_TASK_COLOR = "#111111"
const DARK_TASK_COLOR = "#eeeeee"

const items: MinimapItem[] = [{x: 0, y: 0, width: 100, height: 40, isLane: false, taskId: "a"}]

function stubCanvas() {
    const fills: string[] = []
    const drawing = {
        setTransform: vi.fn(),
        clearRect: vi.fn(),
        strokeRect: vi.fn(),
        fillRect: vi.fn(() => fills.push(String(drawing.fillStyle))),
        fillStyle: "",
        strokeStyle: "",
        lineWidth: 1,
    }
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(drawing as unknown as CanvasRenderingContext2D)
    return fills
}

function applyTheme(isDark: boolean) {
    document.documentElement.classList.toggle("dark", isDark)
    document.documentElement.style.setProperty(TASK_TOKEN, isDark ? DARK_TASK_COLOR : LIGHT_TASK_COLOR)
}

function mountMinimap() {
    return i18nMount(TopologyMinimap, {
        props: {
            items,
            bounds: {x: 0, y: 0, width: 100, height: 40},
            stateTokens: new Map(),
            viewport: {x: 0, y: 0, zoom: 1},
            container: {width: 800, height: 600},
        },
    })
}

describe("TopologyMinimap theme", () => {
    beforeEach(() => {
        vi.spyOn(window, "requestAnimationFrame").mockImplementation((callback) => {
            callback(0)
            return 0
        })
    })

    afterEach(() => {
        vi.restoreAllMocks()
        document.documentElement.classList.remove("dark")
        document.documentElement.style.removeProperty(TASK_TOKEN)
    })

    it("should draw the tasks with the tokens of the current theme", async () => {
        applyTheme(false)
        const fills = stubCanvas()

        mountMinimap()
        await flushPromises()

        expect(fills.at(-1)).toBe(LIGHT_TASK_COLOR)
    })

    it("should read the tokens again when the theme switches", async () => {
        applyTheme(false)
        const fills = stubCanvas()
        mountMinimap()
        await flushPromises()

        applyTheme(true)
        await flushPromises()
        await nextTick()

        expect(fills.at(-1)).toBe(DARK_TASK_COLOR)
    })

    it("should stop observing the theme once unmounted", async () => {
        applyTheme(false)
        const fills = stubCanvas()
        const wrapper = mountMinimap()
        await flushPromises()
        wrapper.unmount()
        const drawsBefore = fills.length

        applyTheme(true)
        await flushPromises()

        expect(fills).toHaveLength(drawsBefore)
    })
})
