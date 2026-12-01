import {describe, it, expect} from "vitest"
import {isValidFlowId, isValidNamespace, parseRevision, resolveSubflowLinks, toSubflowReference} from "./subflowReferences"

describe("resolveSubflowLinks", () => {
    it("links the flowId value of a Subflow task to the referenced flow", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: call_subflow",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: other.namespace",
            "    flowId: child_flow",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow"})

        const linkedValue = source.slice(links[0].range[0], links[0].range[1])
        expect(linkedValue).toBe("child_flow")
    })

    it("returns no links when the flow has no subflow task", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: log",
            "    type: io.kestra.plugin.core.log.Log",
            "    message: hello",
        ].join("\n")

        expect(resolveSubflowLinks(source)).toEqual([])
    })

    it.each([
        "{{ inputs.target }}",
        "{% if inputs.prod %}deploy{% else %}deploy_dev{% endif %}",
    ])("skips references whose flowId is the templated expression %s", (flowId) => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: dynamic_subflow",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: company.team",
            `    flowId: "${flowId}"`,
        ].join("\n")

        expect(resolveSubflowLinks(source)).toEqual([])
    })

    it("links the referenced flow of a ForEachItem task", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: each",
            "    type: io.kestra.plugin.core.flow.ForEachItem",
            "    items: \"{{ inputs.file }}\"",
            "    namespace: other.namespace",
            "    flowId: child_flow",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow"})
    })

    it("links each subflow task independently when several are present", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: first",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: ns.one",
            "    flowId: flow_one",
            "  - id: second",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: ns.two",
            "    flowId: flow_two",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(2)
        const targets = links.map((link) => link.target)
        expect(targets).toContainEqual({namespace: "ns.one", flowId: "flow_one"})
        expect(targets).toContainEqual({namespace: "ns.two", flowId: "flow_two"})

        const flowOneLink = links.find((link) => source.slice(link.range[0], link.range[1]) === "flow_one")
        expect(flowOneLink?.target).toEqual({namespace: "ns.one", flowId: "flow_one"})
    })

    it("links the legacy Subflow task type alias", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: legacy",
            "    type: io.kestra.core.tasks.flows.Subflow",
            "    namespace: other.namespace",
            "    flowId: child_flow",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow"})
    })

    it.each([
        ["unclosed flow sequence", "tasks:\n  - id: x\n    type: io.kestra.plugin.core.flow.Subflow\n    namespace: ["],
        ["dangling key", "id: parent\nnamespace:"],
        ["tabs and colons garbage", ":::\n\t\tbad: : :"],
        ["just a quote", "\""],
        ["empty string", ""],
        ["only whitespace", "   \n  \n"],
    ])("never throws on malformed YAML (%s)", (_label, source) => {
        expect(() => resolveSubflowLinks(source)).not.toThrow()
        expect(Array.isArray(resolveSubflowLinks(source))).toBe(true)
    })

    it("links the inner value of a double-quoted flowId, excluding the quotes", () => {
        const source = [
            "tasks:",
            "  - id: s",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: \"my.ns\"",
            "    flowId: \"child_flow\"",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(source.slice(links[0].range[0], links[0].range[1])).toBe("child_flow")
        expect(links[0].target).toEqual({namespace: "my.ns", flowId: "child_flow"})
    })

    it("skips a Subflow task whose flowId is an empty string", () => {
        const source = [
            "tasks:",
            "  - id: s",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: ns",
            "    flowId: \"\"",
        ].join("\n")

        expect(resolveSubflowLinks(source)).toEqual([])
    })

    it("links the inner value of a single-quoted flowId, excluding the quotes", () => {
        const source = [
            "tasks:",
            "  - id: s",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: 'my.ns'",
            "    flowId: 'child_flow'",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(source.slice(links[0].range[0], links[0].range[1])).toBe("child_flow")
        expect(links[0].target).toEqual({namespace: "my.ns", flowId: "child_flow"})
    })

    it("does not link a numeric (non-string) flowId", () => {
        const source = [
            "tasks:",
            "  - id: s",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: ns",
            "    flowId: 123",
        ].join("\n")

        expect(resolveSubflowLinks(source)).toEqual([])
    })

    it("returns no links when namespace is omitted but flowId is present", () => {
        const source = [
            "tasks:",
            "  - id: s",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    flowId: child_flow",
        ].join("\n")

        expect(resolveSubflowLinks(source)).toEqual([])
    })

    it("links a subflow task nested inside a flowable task", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: sequential",
            "    type: io.kestra.plugin.core.flow.Sequential",
            "    tasks:",
            "      - id: nested_subflow",
            "        type: io.kestra.plugin.core.flow.Subflow",
            "        namespace: other.namespace",
            "        flowId: child_flow",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow"})
    })

    it("resolves the parent flow namespace expression", () => {
        const source = [
            "id: parent",
            "namespace: company.team",
            "",
            "tasks:",
            "  - id: child",
            "    type: io.kestra.plugin.core.flow.Subflow",
            "    namespace: \"{{ flow.namespace }}\"",
            "    flowId: child_flow",
        ].join("\n")

        const links = resolveSubflowLinks(source)

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({
            namespace: "company.team",
            flowId: "child_flow",
        })
        expect(source.slice(links[0].range[0], links[0].range[1])).toBe("child_flow")
    })
})
function subflowSource(lines: string[]) {
    return [
        "id: parent",
        "namespace: company.team",
        "",
        "tasks:",
        "  - id: child",
        "    type: io.kestra.plugin.core.flow.Subflow",
        ...lines,
    ].join("\n")
}

describe("resolveSubflowLinks revision", () => {
    it.each([
        ["revision: 3", 3],
        ["revision: \"7\"", 7],
    ])("pins the literal %s", (revisionLine, expected) => {
        const links = resolveSubflowLinks(subflowSource([
            "    namespace: other.namespace",
            "    flowId: child_flow",
            `    ${revisionLine}`,
        ]))

        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow", revision: expected})
    })

    it("links the latest revision when the task templates the revision", () => {
        const links = resolveSubflowLinks(subflowSource([
            "    namespace: other.namespace",
            "    flowId: child_flow",
            "    revision: \"{{ inputs.revision }}\"",
        ]))

        expect(links).toHaveLength(1)
        expect(links[0].target).toEqual({namespace: "other.namespace", flowId: "child_flow"})
        expect(links[0].target).not.toHaveProperty("revision")
    })

    it.each(["revision:", "revision: null", "revision: ~"])("links the latest revision when the task sets %s", (revisionLine) => {
        const links = resolveSubflowLinks(subflowSource([
            "    namespace: other.namespace",
            "    flowId: child_flow",
            `    ${revisionLine}`,
        ]))

        expect(links).toHaveLength(1)
        expect(links[0].target).not.toHaveProperty("revision")
    })

    it.each([
        "revision: 0",
        "revision: -2",
        "revision: 1.5",
        "revision: 1.0",
        "revision: 1e1",
        "revision: 0x10",
        "revision: 010",
        "revision: +5",
        "revision: \"01\"",
        "revision: latest",
        "revision: 99999999999999999999",
        "revision: *r",
    ])("emits no link when the task sets the invalid literal %s", (revisionLine) => {
        const links = resolveSubflowLinks(subflowSource([
            "    namespace: other.namespace",
            "    flowId: child_flow",
            `    ${revisionLine}`,
        ]))

        expect(links).toHaveLength(0)
    })
})

describe("resolveSubflowLinks target validation", () => {
    it.each([
        ["namespace: ../admin", "flowId: child_flow"],
        ["namespace: .hidden", "flowId: child_flow"],
        ["namespace: company..team", "flowId: child_flow"],
        ["namespace: company/team", "flowId: child_flow"],
        ["namespace: Company.Team", "flowId: child_flow"],
        ["namespace: other.namespace", "flowId: \"..\""],
        ["namespace: other.namespace", "flowId: child..flow"],
        ["namespace: other.namespace", "flowId: .child"],
        ["namespace: other.namespace", "flowId: a/b"],
        ["namespace: other.namespace", "flowId: \"%2e%2e\""],
    ])("skips the malformed target %s / %s", (namespaceLine, flowIdLine) => {
        expect(resolveSubflowLinks(subflowSource([`    ${namespaceLine}`, `    ${flowIdLine}`]))).toEqual([])
    })
})

describe("subflow reference validation", () => {
    it.each(["company", "company.team", "a-b_c.d1", "0team"])("accepts the namespace %s", (namespace) => {
        expect(isValidNamespace(namespace)).toBe(true)
    })

    it.each(["", ".", "..", ".company", "company.", "company..team", "a/b", "%2e%2e", "Upper", "{{ x }}", "a".repeat(151), 3])(
        "rejects the namespace %s",
        (namespace) => {
            expect(isValidNamespace(namespace)).toBe(false)
        },
    )

    it.each(["child", "Child_Flow-1", "a.b"])("accepts the flowId %s", (flowId) => {
        expect(isValidFlowId(flowId)).toBe(true)
    })

    it.each(["", ".", "..", "a..b", ".child", "-child", "a/b", "%2e%2e", "{{ x }}", "a".repeat(101), undefined])(
        "rejects the flowId %s",
        (flowId) => {
            expect(isValidFlowId(flowId)).toBe(false)
        },
    )

    it.each([
        [1, 1],
        ["12", 12],
        [0, undefined],
        [-1, undefined],
        [2.5, undefined],
        ["1e3", undefined],
        [" 2", undefined],
        ["99999999999999999999", undefined],
        [null, undefined],
    ])("parses the revision %s as %s", (value, expected) => {
        expect(parseRevision(value)).toBe(expected)
    })

    it("drops a revision that is not a positive integer", () => {
        expect(toSubflowReference({namespace: "a", flowId: "b", revision: "latest"})).toEqual({namespace: "a", flowId: "b"})
    })

    it("rejects a reference whose flowId is malformed", () => {
        expect(toSubflowReference({namespace: "a", flowId: "../b"})).toBeUndefined()
    })
})
