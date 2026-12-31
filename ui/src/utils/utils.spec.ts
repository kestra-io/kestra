import {afterAll, afterEach, beforeEach, describe, expect, it, vi} from "vitest"
import {getTheme, getSelectedTheme, switchTheme, type SelectedTheme, flatten, executionVars, getDateGrouping, downloadUrl, humanFileSize, humanTextSize, splitFirst, getParentNamespaces, isFile, isIon, asArray, deepEqual, getValueAtJsonPath, hexToRgba, extractFileNameFromContentDisposition, resolve$ref} from "./utils"

function mockSystemPrefersDark(prefersDark: boolean) {
    vi.stubGlobal("matchMedia", vi.fn().mockImplementation((query: string) => ({
        matches: prefersDark,
        media: query,
        onchange: null,
        addEventListener: () => {},
        removeEventListener: () => {},
        addListener: () => {},
        removeListener: () => {},
        dispatchEvent: () => false,
    })))
}

describe("downloadUrl()", () => {
    afterEach(() => vi.restoreAllMocks())

    // https://github.com/kestra-io/kestra/issues/17322
    it("does not set a target attribute", () => {
        const createElementSpy = vi.spyOn(document, "createElement")
        // jsdom cannot navigate, which is what a real click on the link would do.
        const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {})

        downloadUrl("blob:http://localhost/fake", "flow.yaml")

        const link = createElementSpy.mock.results[0]?.value as HTMLAnchorElement
        expect(link.getAttribute("download")).toBe("flow.yaml")
        expect(link.getAttribute("target")).toBeNull()
        expect(click).toHaveBeenCalledOnce()
    })
})

describe("theme utils", () => {
    beforeEach(() => {
        localStorage.clear()
        document.documentElement.className = ""
        mockSystemPrefersDark(false)
    })

    afterAll(() => {
        localStorage.clear()
        document.documentElement.className = ""
        vi.unstubAllGlobals()
    })

    describe("getTheme()", () => {
        it("collapses dark-2 to dark so consumers branching on 'dark' render dark", () => {
            localStorage.setItem("theme", "dark-2")
            expect(getTheme()).toBe("dark")
        })

        it("returns the concrete value for dark and light", () => {
            localStorage.setItem("theme", "dark")
            expect(getTheme()).toBe("dark")
            localStorage.setItem("theme", "light")
            expect(getTheme()).toBe("light")
        })

        it("resolves syncWithSystem via prefers-color-scheme", () => {
            localStorage.setItem("theme", "syncWithSystem")
            mockSystemPrefersDark(true)
            expect(getTheme()).toBe("dark")
            mockSystemPrefersDark(false)
            expect(getTheme()).toBe("light")
        })
    })

    describe("getSelectedTheme()", () => {
        it("preserves the raw selection (dark-2) for the settings picker", () => {
            localStorage.setItem("theme", "dark-2")
            expect(getSelectedTheme()).toBe("dark-2")
        })

        it("defaults to syncWithSystem when nothing is stored", () => {
            expect(getSelectedTheme()).toBe("syncWithSystem")
        })
    })

    describe("switchTheme()", () => {
        const newStore = () => ({theme: undefined} as unknown as {theme: SelectedTheme})

        it("layers both dark and dark-2 classes for the dark-2 theme", () => {
            switchTheme(newStore(), "dark-2")
            const cls = document.documentElement.classList
            expect(cls.contains("dark")).toBe(true)
            expect(cls.contains("dark-2")).toBe(true)
        })

        it("clears the dark-2 class when switching back to light", () => {
            switchTheme(newStore(), "dark-2")
            switchTheme(newStore(), "light")
            const cls = document.documentElement.classList
            expect(cls.contains("dark-2")).toBe(false)
            expect(cls.contains("dark")).toBe(false)
            expect(cls.contains("light")).toBe(true)
        })

        it("stores the raw selection (not the effective value) in localStorage", () => {
            switchTheme(newStore(), "dark-2")
            expect(localStorage.getItem("theme")).toBe("dark-2")
            expect(getSelectedTheme()).toBe("dark-2")
        })

        it("starts a first visit on Sync with system instead of saving the OS theme of that moment", () => {
            mockSystemPrefersDark(true)
            const store = newStore()

            switchTheme(store)

            expect(store.theme).toBe("syncWithSystem")
            expect(localStorage.getItem("theme")).toBe("syncWithSystem")
            expect(document.documentElement.classList.contains("dark")).toBe(true)
        })

        it("keeps a saved choice when no theme is passed", () => {
            localStorage.setItem("theme", "light")
            mockSystemPrefersDark(true)

            switchTheme(newStore())

            expect(localStorage.getItem("theme")).toBe("light")
            expect(document.documentElement.classList.contains("dark")).toBe(false)
        })
    })
})

describe("flatten()", () => {
    it("keeps flat keys as-is", () => {
        expect(flatten({a: 1, b: "x"})).toEqual({a: 1, b: "x"})
    })

    it("flattens nested objects to dotted keys", () => {
        expect(flatten({values: {greeting: "hello", count: "42"}, uri: "kestra:///x"}))
            .toEqual({"values.greeting": "hello", "values.count": "42", uri: "kestra:///x"})
    })

    // An empty output used to vanish from the Outputs view: recursion found no leaves and
    // contributed nothing, so the user could not tell an empty value from a missing one.
    it("keeps an empty object as its own value instead of dropping the key", () => {
        expect(flatten({data: "Code finished", outputFiles: {}}))
            .toEqual({data: "Code finished", outputFiles: {}})
    })

    it("keeps an empty array as its own value instead of dropping the key", () => {
        expect(flatten({data: "x", outputFiles: []})).toEqual({data: "x", outputFiles: []})
    })

    it("keeps a nested empty object at its dotted path", () => {
        expect(flatten({a: {b: {}}})).toEqual({"a.b": {}})
    })

    it("still flattens a top-level empty object to an empty result", () => {
        expect(flatten({})).toEqual({})
    })

    it("flattens arrays with index keys and keeps nulls", () => {
        expect(flatten({list: ["a", "b"], empty: null}))
            .toEqual({"list.0": "a", "list.1": "b", empty: null})
    })
})

describe("getDateGrouping()", () => {
    it("returns a date-only day grouping when no dates and no time range are provided", () => {
        expect(getDateGrouping(undefined, undefined, undefined)).toEqual({format: "YYYY-MM-DD", unit: "day"})
    })

    it("returns a month grouping for ranges over a year", () => {
        expect(getDateGrouping(undefined, undefined, "P400D")).toEqual({format: "YYYY-MM", unit: "month"})
    })

    it("returns a week grouping for ranges over 180 days", () => {
        expect(getDateGrouping(undefined, undefined, "P200D")).toEqual({format: "GGGG-[W]WW", unit: "week"})
    })

    it("returns a day grouping from 2 whole days", () => {
        expect(getDateGrouping(undefined, undefined, "P2D")).toEqual({format: "YYYY-MM-DD", unit: "day"})
    })

    it("returns an hour grouping, date and hour separated with a space, for ranges over 6 hours", () => {
        expect(getDateGrouping(undefined, undefined, "PT7H")).toEqual({format: "YYYY-MM-DD HH:00", unit: "hour"})
    })

    it("returns a minute grouping, date and time separated with a space, for ranges up to 6 hours", () => {
        expect(getDateGrouping(undefined, undefined, "PT30M")).toEqual({format: "YYYY-MM-DD HH:mm", unit: "minute"})
    })

    it.each(["PT3H", "PT6H", "PT6H59M"])("keeps a minute grouping for %s like the backend does up to 6 whole hours", (timeRange) => {
        expect(getDateGrouping(undefined, undefined, timeRange)).toEqual({format: "YYYY-MM-DD HH:mm", unit: "minute"})
    })

    it.each(["P1DT2H", "P1DT23H"])("keeps an hour grouping for %s since the backend only counts whole days", (timeRange) => {
        expect(getDateGrouping(undefined, undefined, timeRange)).toEqual({format: "YYYY-MM-DD HH:00", unit: "hour"})
    })

    it("uses whole days for the week and month thresholds too", () => {
        expect(getDateGrouping(undefined, undefined, "P180DT12H")).toEqual({format: "YYYY-MM-DD", unit: "day"})
        expect(getDateGrouping(undefined, undefined, "P365DT12H")).toEqual({format: "GGGG-[W]WW", unit: "week"})
    })

    it("derives the duration from start and end dates when no time range is provided", () => {
        expect(getDateGrouping("2026-08-17T00:00:00Z", "2026-08-17T12:00:00Z", undefined)).toEqual({format: "YYYY-MM-DD HH:00", unit: "hour"})
    })
})

describe("executionVars()", () => {
    it("returns one row per flattened output", () => {
        const rows = executionVars({values: {greeting: "hello"}})
        expect(rows).toEqual([{key: "values.greeting", value: "hello"}])
    })

    it("returns an empty list when data is undefined", () => {
        expect(executionVars(undefined as unknown as Record<string, unknown>)).toEqual([])
    })

    it.each([
        [1234567, "1 234 567"],
        [3.14159, "3.14159"],
        [-0.12345678, "-0.12345678"],
        [1234.5678, "1 234.5678"],
    ])("groups the thousands of %d and leaves its decimals alone", (value, shown) => {
        expect(executionVars({value})).toEqual([{key: "value", value: shown}])
    })
})

describe("humanFileSize()", () => {
    it("returns a sub-threshold size as '<n> B'", () => {
        expect(humanFileSize(512)).toBe("512 B")
    })

    it("uses binary units by default, so 1024 is 1.0 KiB", () => {
        expect(humanFileSize(1024)).toBe("1.0 KiB")
    })

    it("switches to powers of 1000 when si is true, so 1000 is 1.0 kB", () => {
        expect(humanFileSize(1000, true)).toBe("1.0 kB")
    })

    it("honours dp for the number of decimal places", () => {
        expect(humanFileSize(1536, false, 2)).toBe("1.50 KiB")
    })

    it("drops the decimals entirely when dp is 0", () => {
        expect(humanFileSize(1024, false, 0)).toBe("1 KiB")
    })

    it("formats a negative size rather than treating it as below the threshold", () => {
        expect(humanFileSize(-1024)).toBe("-1.0 KiB")
    })

    it("returns the literal '0B' for undefined", () => {
        expect(humanFileSize(undefined as unknown as number)).toBe("0B")
    })
})

describe("humanTextSize()", () => {
    it("measures the UTF-8 byte length, counting a multi-byte character as more than one byte", () => {
        expect(humanTextSize("€")).toBe("3 B")
    })
})


describe("splitFirst()", () => {
    it("drops the first segment and rejoins the rest", () => {
        expect(splitFirst("a/b/c", "/")).toBe("b/c")
        expect(splitFirst("namespace/flow/task/output", "/")).toBe("flow/task/output")
        expect(splitFirst("a:b:c", ":")).toBe("b:c")
    })

    it("returns an empty string when the separator is absent", () => {
        expect(splitFirst("abc", "/")).toBe("")
        expect(splitFirst("no_separator", ":")).toBe("")
        expect(splitFirst("", "/")).toBe("")
    })

    it("returns an empty string when there is only one segment before the separator", () => {
        expect(splitFirst("a/", "/")).toBe("")
    })
})

describe("getParentNamespaces()", () => {
    it("returns every ancestor of a nested namespace, in order", () => {
        expect(getParentNamespaces("a.b.c")).toEqual(["a", "a.b", "a.b.c"])
        expect(getParentNamespaces("company.team.project")).toEqual([
            "company",
            "company.team",
            "company.team.project",
        ])
    })

    it("returns nothing extra for a root-level namespace", () => {
        expect(getParentNamespaces("company")).toEqual(["company"])
        expect(getParentNamespaces("root")).toEqual(["root"])
    })

    it("returns an empty array for empty or falsy namespace", () => {
        expect(getParentNamespaces("")).toEqual([])
    })
})

describe("isFile()", () => {
    it("returns true for an internal-storage file URI", () => {
        expect(isFile("kestra:///company/flow/execution/file.txt")).toBe(true)
        expect(isFile("kestra:///output.ion")).toBe(true)
        expect(isFile("nsfile:///data/input.csv")).toBe(true)
    })

    it("returns false for an ordinary string or non-file values", () => {
        expect(isFile("ordinary-string")).toBe(false)
        expect(isFile("https://example.com/file.txt")).toBe(false)
        expect(isFile("/local/path/file.txt")).toBe(false)
        expect(isFile("")).toBe(false)
        expect(isFile(null)).toBe(false)
        expect(isFile(undefined)).toBe(false)
        expect(isFile(123)).toBe(false)
        expect(isFile({})).toBe(false)
    })
})

describe("isIon()", () => {
    it("returns true only for a file URI ending in .ion, case-insensitively", () => {
        expect(isIon("kestra:///data/output.ion")).toBe(true)
        expect(isIon("kestra:///data/OUTPUT.ION")).toBe(true)
        expect(isIon("kestra:///data/records.Ion")).toBe(true)
        expect(isIon("nsfile:///data/output.ion")).toBe(true)
    })

    it("returns false for a file URI with a different extension", () => {
        expect(isIon("kestra:///data/output.csv")).toBe(false)
        expect(isIon("kestra:///data/output.json")).toBe(false)
        expect(isIon("kestra:///data/output.txt")).toBe(false)
    })

    it("returns false for a non-file value that merely ends in .ion", () => {
        expect(isIon("regular-text.ion")).toBe(false)
        expect(isIon("https://example.com/data.ion")).toBe(false)
        expect(isIon("/local/path/test.ion")).toBe(false)
        expect(isIon(".ion")).toBe(false)
        expect(isIon(null)).toBe(false)
        expect(isIon(undefined)).toBe(false)
        expect(isIon({uri: "kestra:///data/output.ion"})).toBe(false)
    })
})

describe("asArray()", () => {
    it("wraps a single value", () => {
        expect(asArray("single")).toEqual(["single"])
        expect(asArray(123)).toEqual([123])
        expect(asArray({key: "val"})).toEqual([{key: "val"}])
    })

    it("passes an array through", () => {
        expect(asArray(["a", "b"])).toEqual(["a", "b"])
        expect(asArray([])).toEqual([])
    })

    it("returns [] for undefined", () => {
        expect(asArray(undefined)).toEqual([])
    })
})

describe("deepEqual()", () => {
    it("is true for structurally equal objects", () => {
        expect(deepEqual({a: 1, b: {c: 2}}, {a: 1, b: {c: 2}})).toBe(true)
        expect(deepEqual([1, 2, {x: "y"}], [1, 2, {x: "y"}])).toBe(true)
        expect(deepEqual("hello", "hello")).toBe(true)
        expect(deepEqual(42, 42)).toBe(true)
        expect(deepEqual(null, null)).toBe(true)
    })

    it("is false when a nested value differs", () => {
        expect(deepEqual({a: 1, b: {c: 2}}, {a: 1, b: {c: 3}})).toBe(false)
        expect(deepEqual({a: 1}, {a: 1, b: 2})).toBe(false)
        expect(deepEqual([1, 2], [1, 3])).toBe(false)
        expect(deepEqual({a: 1}, "a")).toBe(false)
    })
})

describe("getValueAtJsonPath()", () => {
    const schema = {
        definitions: {
            user: {
                properties: {
                    name: "Alice",
                },
            },
        },
    }

    it("reads a nested value", () => {
        expect(getValueAtJsonPath(schema, "#/definitions/user/properties/name")).toBe("Alice")
        expect(getValueAtJsonPath(schema, "definitions/user/properties/name")).toBe("Alice")
    })

    it("returns undefined for a path that does not exist", () => {
        expect(getValueAtJsonPath(schema, "#/definitions/user/nonexistent")).toBeUndefined()
        expect(getValueAtJsonPath(schema, "#/missing/path")).toBeUndefined()
        expect(getValueAtJsonPath(undefined as unknown as Record<string, unknown>, "#/path")).toBeUndefined()
        expect(getValueAtJsonPath(schema, "")).toBeUndefined()
    })
})

describe("hexToRgba()", () => {
    it("expands a 3-digit hex, handles a 6-digit hex, and applies the opacity", () => {
        expect(hexToRgba("#f00", 0.5)).toBe("rgba(255,0,0,0.5)")
        expect(hexToRgba("#0f0", 1)).toBe("rgba(0,255,0,1)")
        expect(hexToRgba("#ff0000", 0.5)).toBe("rgba(255,0,0,0.5)")
        expect(hexToRgba("#00ff00", 0.8)).toBe("rgba(0,255,0,0.8)")
        expect(hexToRgba("#0000ff", 1)).toBe("rgba(0,0,255,1)")
    })

    it("throws 'Bad Hex' for a malformed value", () => {
        expect(() => hexToRgba("invalid", 1)).toThrow("Bad Hex")
        expect(() => hexToRgba("#12", 1)).toThrow("Bad Hex")
        expect(() => hexToRgba("#12345", 1)).toThrow("Bad Hex")
        expect(() => hexToRgba("#1234567", 1)).toThrow("Bad Hex")
        expect(() => hexToRgba("#xyz", 1)).toThrow("Bad Hex")
    })
})

describe("extractFileNameFromContentDisposition()", () => {
    it("handles the filename*=UTF-8'' form and percent-decodes it", () => {
        expect(extractFileNameFromContentDisposition("attachment; filename*=UTF-8''my%20file.txt")).toBe("my file.txt")
        expect(extractFileNameFromContentDisposition("attachment; filename*=UTF-8''document%C3%A9.pdf")).toBe("documenté.pdf")
    })

    it("handles the quoted filename=\"...\" form and the bare filename=... form", () => {
        expect(extractFileNameFromContentDisposition("attachment; filename=\"report.pdf\"")).toBe("report.pdf")
        expect(extractFileNameFromContentDisposition("inline; filename=archive.zip")).toBe("archive.zip")
    })

    it("returns null for a missing or empty header", () => {
        expect(extractFileNameFromContentDisposition(null)).toBeNull()
        expect(extractFileNameFromContentDisposition(undefined)).toBeNull()
        expect(extractFileNameFromContentDisposition("")).toBeNull()
        expect(extractFileNameFromContentDisposition("inline")).toBeNull()
    })
})

describe("resolve$ref", () => {
    const schema = {definitions: {name: {type: "string"}, wrapper: {$ref: "#/definitions/name"}}}

    it("follows a $ref to its definition, through chained refs", () => {
        expect(resolve$ref(schema, {$ref: "#/definitions/name"})).toEqual({type: "string"})
        expect(resolve$ref(schema, {$ref: "#/definitions/wrapper"})).toEqual({type: "string"})
    })

    it.each([
        ["an object without a $ref", {type: "number"}],
        ["an empty $ref", {$ref: ""}],
        ["a non-string $ref", {$ref: 3}],
    ])("returns %s unchanged", (_label, node) => {
        expect(resolve$ref(schema, node)).toBe(node)
    })

    it("returns null and undefined as they are", () => {
        expect(resolve$ref(schema, null)).toBeNull()
        expect(resolve$ref(schema, undefined)).toBeUndefined()
    })
})
