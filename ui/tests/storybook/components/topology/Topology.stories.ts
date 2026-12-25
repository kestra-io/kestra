import type {Meta, StoryFn, StoryObj} from "@storybook/vue3-vite"
import {expect, userEvent, waitFor} from "storybook/test"
import {ref} from "vue"
import {NODE_SIZES, READABLE_ZOOM, Topology, type FlowGraph, type LoopLaneData} from "@kestra-io/topology"
import allowFailureDemo from "../../../fixtures/flowgraphs/allow-failure-demo.json"
import eachSequential from "../../../fixtures/flowgraphs/each-sequential.json"
import switchCaseLabels from "../../../fixtures/flowgraphs/switch-case-labels.json"
import nestedLoopDemo from "../../../fixtures/flowgraphs/nested-loop-demo.json"
import singleTaskLoop from "../../../fixtures/flowgraphs/single-task-loop.json"

const ALLOW_FAILURE_SOURCE = `
id: allow-failure-demo
namespace: tutorial
tasks:
  - id: allow_failure
    type: io.kestra.plugin.core.flow.AllowFailure
    tasks:
      - id: fail_silently
        type: io.kestra.plugin.scripts.shell.Commands
        commands:
          - exit 1
  - id: print_to_console
    type: io.kestra.plugin.scripts.shell.Commands
    commands:
      - echo "this will run since previous failure was allowed"
`.trim()

const EACH_SEQUENTIAL_SOURCE = `
id: each-sequential
namespace: tutorial
tasks:
  - id: 1_each
    type: io.kestra.plugin.core.flow.EachSequential
    value: '["value 1", "value 2", "value 3"]'
    tasks:
      - id: 1-1
        type: io.kestra.plugin.core.debug.Return
        format: "{{task.id}} > {{taskrun.value}}"
      - id: 1-2
        type: io.kestra.plugin.core.debug.Return
        format: "{{task.id}} > {{taskrun.value}}"
  - id: 2_each
    type: io.kestra.plugin.core.flow.EachSequential
    value: '["value 1", "value 2", "value 3"]'
    tasks:
      - id: 2-1
        type: io.kestra.plugin.core.debug.Return
        format: "{{task.id}} > {{taskrun.value}}"
`.trim()

const STATUS_SHOWCASE_SOURCE = `
id: topology_status_showcase
namespace: qa.topology
tasks:
  - id: log_start
    type: io.kestra.plugin.core.log.Log
    message: "Topology status showcase started"
  - id: parallel_status_showcase
    type: io.kestra.plugin.core.flow.Parallel
    tasks:
      - id: branch_success
        type: io.kestra.plugin.core.log.Log
        message: "Branch that succeeds normally"
      - id: branch_warning
        type: io.kestra.plugin.core.execution.Fail
        allowFailure: true
        errorMessage: "Soft fail - parent should render as WARNING"
      - id: branch_loop
        type: io.kestra.plugin.core.flow.Loop
        values: ["alpha", "beta", "gamma"]
        tasks:
          - id: loop_iteration_log
            type: io.kestra.plugin.core.log.Log
            message: "Loop iteration value={{ item.value }}"
      - id: branch_subflow
        type: io.kestra.plugin.core.flow.Subflow
        namespace: qa.topology
        flowId: topology_status_showcase_child
        wait: true
      - id: branch_paused
        type: io.kestra.plugin.core.flow.Pause
      - id: branch_long_sleep_kill
        type: io.kestra.plugin.core.flow.Sleep
        duration: PT5M
  - id: hard_fail_after_parallel
    type: io.kestra.plugin.core.execution.Fail
    errorMessage: "Hard fail after Parallel - this is the FAILED node"
  - id: log_unreached
    type: io.kestra.plugin.core.log.Log
    message: "This task should appear as un-executed in topology"
errors:
  - id: error_handler_log
    type: io.kestra.plugin.core.log.Log
    message: "Errors branch handled"
`.trim()

// flowGraph fetched from local Kestra instance: qa.topology/topology_status_showcase
const STATUS_SHOWCASE_GRAPH = {"nodes":[{"uid":"root.root-6VTGjRXbrltI3rNOtRcumj","type":"io.kestra.core.models.hierarchies.GraphClusterRoot"},{"uid":"root.end-2am3S4TvUJfoMXHGfnmBVI","type":"io.kestra.core.models.hierarchies.GraphClusterEnd"},{"uid":"root.log_start","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"log_start","type":"io.kestra.plugin.core.log.Log","message":"Topology status showcase started"},"relationType":"SEQUENTIAL"},{"uid":"root.parallel_status_showcase.root-2nOxiekcwmId6t69VCONjQ","type":"io.kestra.core.models.hierarchies.GraphClusterRoot"},{"uid":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","type":"io.kestra.core.models.hierarchies.GraphClusterEnd"},{"uid":"root.parallel_status_showcase","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"parallel_status_showcase","type":"io.kestra.plugin.core.flow.Parallel","tasks":[{"id":"branch_success","type":"io.kestra.plugin.core.log.Log","message":"Branch that succeeds normally"},{"id":"branch_warning","type":"io.kestra.plugin.core.execution.Fail","allowFailure":true,"errorMessage":"Soft fail - parent should render as WARNING"},{"id":"branch_loop","type":"io.kestra.plugin.core.flow.Loop","tasks":[{"id":"loop_iteration_log","type":"io.kestra.plugin.core.log.Log","message":"Loop iteration value={{ item.value }}"}],"values":["alpha","beta","gamma"]},{"id":"branch_subflow","type":"io.kestra.plugin.core.flow.Subflow","namespace":"qa.topology","flowId":"topology_status_showcase_child"},{"id":"branch_paused","type":"io.kestra.plugin.core.flow.Pause"},{"id":"branch_long_sleep_kill","type":"io.kestra.plugin.core.flow.Sleep","duration":"PT5M"}]},"relationType":"PARALLEL"},{"uid":"root.parallel_status_showcase.branch_success","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_success","type":"io.kestra.plugin.core.log.Log","message":"Branch that succeeds normally"},"relationType":"PARALLEL"},{"uid":"root.parallel_status_showcase.branch_warning","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_warning","type":"io.kestra.plugin.core.execution.Fail","allowFailure":true,"errorMessage":"Soft fail - parent should render as WARNING"},"relationType":"PARALLEL"},{"uid":"root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","type":"io.kestra.core.models.hierarchies.GraphClusterRoot"},{"uid":"root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF","type":"io.kestra.core.models.hierarchies.GraphClusterEnd"},{"uid":"root.parallel_status_showcase.branch_loop","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_loop","type":"io.kestra.plugin.core.flow.Loop","tasks":[{"id":"loop_iteration_log","type":"io.kestra.plugin.core.log.Log","message":"Loop iteration value={{ item.value }}"}],"values":["alpha","beta","gamma"]},"relationType":"DYNAMIC"},{"uid":"root.parallel_status_showcase.branch_loop.loop_iteration_log","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"loop_iteration_log","type":"io.kestra.plugin.core.log.Log","message":"Loop iteration value={{ item.value }}"},"relationType":"SEQUENTIAL"},{"uid":"root.parallel_status_showcase.branch_subflow","type":"io.kestra.core.models.hierarchies.SubflowGraphTask","task":{"id":"branch_subflow","type":"io.kestra.plugin.core.flow.Subflow","namespace":"qa.topology","flowId":"topology_status_showcase_child"},"relationType":"PARALLEL"},{"uid":"root.parallel_status_showcase.branch_paused","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_paused","type":"io.kestra.plugin.core.flow.Pause"},"relationType":"SEQUENTIAL"},{"uid":"root.parallel_status_showcase.branch_long_sleep_kill","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_long_sleep_kill","type":"io.kestra.plugin.core.flow.Sleep","duration":"PT5M"},"relationType":"PARALLEL"},{"uid":"root.hard_fail_after_parallel","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"hard_fail_after_parallel","type":"io.kestra.plugin.core.execution.Fail","errorMessage":"Hard fail after Parallel - this is the FAILED node"},"relationType":"SEQUENTIAL"},{"uid":"root.log_unreached","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"log_unreached","type":"io.kestra.plugin.core.log.Log","message":"This task should appear as un-executed in topology"},"relationType":"SEQUENTIAL"},{"uid":"root.error_handler_log","type":"io.kestra.core.models.hierarchies.GraphTask","branchType":"ERROR","task":{"id":"error_handler_log","type":"io.kestra.plugin.core.log.Log","message":"Errors branch handled: {{ errorMessage ?? 'unknown' }}"},"relationType":"ERROR"}],"edges":[{"source":"root.hard_fail_after_parallel","target":"root.log_unreached","relation":{"relationType":"SEQUENTIAL"}},{"source":"root.log_unreached","target":"root.end-2am3S4TvUJfoMXHGfnmBVI","relation":{}},{"source":"root.log_start","target":"root.parallel_status_showcase.root-2nOxiekcwmId6t69VCONjQ","relation":{"relationType":"SEQUENTIAL"}},{"source":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","target":"root.hard_fail_after_parallel","relation":{"relationType":"SEQUENTIAL"}},{"source":"root.error_handler_log","target":"root.end-2am3S4TvUJfoMXHGfnmBVI","relation":{}},{"source":"root.root-6VTGjRXbrltI3rNOtRcumj","target":"root.log_start","relation":{}},{"source":"root.root-6VTGjRXbrltI3rNOtRcumj","target":"root.error_handler_log","relation":{"relationType":"ERROR"}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_warning","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_subflow","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase.branch_warning","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase.branch_long_sleep_kill","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase.branch_subflow","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase.root-2nOxiekcwmId6t69VCONjQ","target":"root.parallel_status_showcase","relation":{}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_success","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase.branch_success","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_paused","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase","target":"root.parallel_status_showcase.branch_long_sleep_kill","relation":{"relationType":"PARALLEL"}},{"source":"root.parallel_status_showcase.branch_paused","target":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","relation":{}},{"source":"root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","target":"root.parallel_status_showcase.branch_loop","relation":{}},{"source":"root.parallel_status_showcase.branch_loop","target":"root.parallel_status_showcase.branch_loop.loop_iteration_log","relation":{"relationType":"DYNAMIC"}},{"source":"root.parallel_status_showcase.branch_loop.loop_iteration_log","target":"root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF","relation":{}}],"clusters":[{"cluster":{"uid":"cluster_root.parallel_status_showcase","type":"io.kestra.core.models.hierarchies.GraphCluster","relationType":"PARALLEL","taskNode":{"uid":"root.parallel_status_showcase","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"parallel_status_showcase","type":"io.kestra.plugin.core.flow.Parallel","tasks":[{"id":"branch_success","type":"io.kestra.plugin.core.log.Log","message":"Branch that succeeds normally"},{"id":"branch_warning","type":"io.kestra.plugin.core.execution.Fail","allowFailure":true,"errorMessage":"Soft fail - parent should render as WARNING"},{"id":"branch_loop","type":"io.kestra.plugin.core.flow.Loop","tasks":[{"id":"loop_iteration_log","type":"io.kestra.plugin.core.log.Log","message":"Loop iteration value={{ item.value }}"}],"values":["alpha","beta","gamma"]},{"id":"branch_subflow","type":"io.kestra.plugin.core.flow.Subflow","namespace":"qa.topology","flowId":"topology_status_showcase_child"},{"id":"branch_paused","type":"io.kestra.plugin.core.flow.Pause"},{"id":"branch_long_sleep_kill","type":"io.kestra.plugin.core.flow.Sleep","duration":"PT5M"}]},"relationType":"PARALLEL"},"finally":{"uid":"parallel_status_showcase.finally-2JF59vqtxtXWU9SUKtes7D","type":"io.kestra.core.models.hierarchies.GraphClusterFinally"}},"nodes":["root.parallel_status_showcase.root-2nOxiekcwmId6t69VCONjQ","root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR","root.parallel_status_showcase","root.parallel_status_showcase.branch_success","root.parallel_status_showcase.branch_warning","cluster_root.parallel_status_showcase.branch_loop","root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF","root.parallel_status_showcase.branch_subflow","root.parallel_status_showcase.branch_paused","root.parallel_status_showcase.branch_long_sleep_kill"],"parents":[],"start":"root.parallel_status_showcase.root-2nOxiekcwmId6t69VCONjQ","end":"root.parallel_status_showcase.end-3mf0vf9Ol9bVcIEK0Il9BR"},{"cluster":{"uid":"cluster_root.parallel_status_showcase.branch_loop","type":"io.kestra.core.models.hierarchies.GraphCluster","relationType":"DYNAMIC","taskNode":{"uid":"root.parallel_status_showcase.branch_loop","type":"io.kestra.core.models.hierarchies.GraphTask","task":{"id":"branch_loop","type":"io.kestra.plugin.core.flow.Loop","tasks":[{"id":"loop_iteration_log","type":"io.kestra.plugin.core.log.Log","message":"Loop iteration value={{ item.value }}"}],"values":["alpha","beta","gamma"]},"relationType":"DYNAMIC"},"finally":{"uid":"branch_loop.finally-5FjGaF9hw4qCyqAdqYUrcx","type":"io.kestra.core.models.hierarchies.GraphClusterFinally"}},"nodes":["root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF","root.parallel_status_showcase.branch_loop","root.parallel_status_showcase.branch_loop.loop_iteration_log"],"parents":["cluster_root.parallel_status_showcase"],"start":"root.parallel_status_showcase.branch_loop.root-51RtbtnVgFwYUrGNqksXUI","end":"root.parallel_status_showcase.branch_loop.end-4pzvGyAIDzGia4MnX1svpF"}]}

const SWITCH_CASE_LABELS_SOURCE = `
id: render-language
namespace: company.team
inputs:
  - id: lang
    type: STRING
    defaults: French
tasks:
  - id: render-language
    type: io.kestra.plugin.core.flow.Switch
    value: "{{ inputs.lang }}"
    cases:
      French:
        - id: french
          type: io.kestra.plugin.core.debug.Return
          format: Bonjour
      German:
        - id: german
          type: io.kestra.plugin.core.debug.Return
          format: Hallo
    defaults:
      - id: english
        type: io.kestra.plugin.core.debug.Return
        format: Hello
`.trim()

export default {
    title: "Components/Topology/Topology",
    component: Topology,
    parameters: {
        layout: "fullscreen",
    },
    argTypes: {
        isHorizontal: {control: "boolean"},
        isReadOnly: {control: "boolean"},
    },
} as Meta<typeof Topology>

const Template: StoryFn<typeof Topology> = (args) => ({
    components: {Topology},
    setup() {
        return {args}
    },
    template: "<div style=\"height: 600px; width: 100%;\"><Topology v-bind=\"args\" /></div>",
})

export const AllowFailure = Template.bind({})
AllowFailure.args = {
    id: "story-allow-failure",
    source: ALLOW_FAILURE_SOURCE,
    flowGraph: allowFailureDemo as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
}

export const EachSequential = Template.bind({})
EachSequential.args = {
    id: "story-each-sequential",
    source: EACH_SEQUENTIAL_SOURCE,
    flowGraph: eachSequential as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
}

export const Vertical = Template.bind({})
Vertical.args = {
    id: "story-vertical",
    source: ALLOW_FAILURE_SOURCE,
    flowGraph: allowFailureDemo as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: false,
}

export const StatusShowcase = Template.bind({})
StatusShowcase.storyName = "Status Showcase"
StatusShowcase.args = {
    id: "story-status-showcase",
    source: STATUS_SHOWCASE_SOURCE,
    flowGraph: STATUS_SHOWCASE_GRAPH as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
}

export const SwitchCaseLabels = Template.bind({})
SwitchCaseLabels.storyName = "Switch Case Labels"
SwitchCaseLabels.args = {
    id: "story-switch-case-labels",
    source: SWITCH_CASE_LABELS_SOURCE,
    flowGraph: switchCaseLabels as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: false,
}

export const ValidationIssues = Template.bind({})
ValidationIssues.storyName = "Validation Issues"
ValidationIssues.args = {
    id: "story-validation-issues",
    source: ALLOW_FAILURE_SOURCE,
    flowGraph: allowFailureDemo as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
    // allow_failure: no entry, so no badge. fail_silently: a single issue. print_to_console: several.
    validationIssuesByTask: new Map([
        ["fail_silently", ["commands: must not be empty"]],
        ["print_to_console", [
            "commands: must not be empty",
            "runner: unsupported task runner type",
            "timeout: must be a valid ISO 8601 duration",
        ]],
    ]),
}

// The Parallel's direct children land on purpose-mixed states: the lane header must surface the
// worst of them (WARNING, ranked above RUNNING) rather than the first or the last child.
function taskRun(taskId: string, state: string, id = `${taskId}-run`) {
    return {id, taskId, state: {current: state}}
}

const MIXED_LANE_EXECUTION = {
    id: "story-execution-mixed-lane",
    state: {current: "RUNNING"},
    taskRunList: [
        taskRun("log_start", "SUCCESS"),
        taskRun("parallel_status_showcase", "RUNNING"),
        taskRun("branch_success", "SUCCESS"),
        taskRun("branch_warning", "WARNING"),
        taskRun("branch_loop", "SUCCESS"),
        taskRun("loop_iteration_log", "SUCCESS", "loop-1"),
        taskRun("loop_iteration_log", "SUCCESS", "loop-2"),
        taskRun("loop_iteration_log", "SUCCESS", "loop-3"),
        taskRun("branch_subflow", "RUNNING"),
        // branch_paused and branch_long_sleep_kill: no task run yet — still queued behind the
        // other Parallel branches, so the lane's child count already shows 6 while only 4 ran.
    ],
}

// Mirrors the `executionId` the app stamps onto every node once an execution is loaded
// (executions.ts's loadAugmentedGraph) — without it, TaskNode/ClusterNode never resolve a
// task run for a node, and the story would render as if no execution existed at all.
function withExecutionId<T extends {nodes: object[]}>(flowGraph: T, executionId: string) {
    return {
        ...flowGraph,
        nodes: flowGraph.nodes.map((node) => ({...node, executionId})),
    }
}

const MIXED_LANE_GRAPH = withExecutionId(STATUS_SHOWCASE_GRAPH, MIXED_LANE_EXECUTION.id)

export const LaneHeaderMixedState = Template.bind({})
LaneHeaderMixedState.storyName = "Lane Header — Mixed Child State"
LaneHeaderMixedState.args = {
    id: "story-lane-header-mixed",
    source: STATUS_SHOWCASE_SOURCE,
    flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
    execution: MIXED_LANE_EXECUTION,
}

export const ErrorsLane = Template.bind({})
ErrorsLane.storyName = "Errors Lane"
ErrorsLane.args = {
    id: "story-errors-lane",
    source: STATUS_SHOWCASE_SOURCE,
    // A flow-level `errors:` task (`error_handler_log`) has no cluster of its own in the graph the
    // backend sends — this is exactly what makes it render as a labelled lane rather than a
    // floating dashed line (kestra-io/kestra#19666).
    flowGraph: STATUS_SHOWCASE_GRAPH as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
}

const LodTemplate: StoryFn<typeof Topology> = (args) => ({
    components: {Topology},
    setup() {
        return {args}
    },
    template: `<div style="height: 600px; width: 100%;">
        <Topology v-bind="args">
            <template #taskDetails="taskProps">
                <div style="padding: 8px; font-size: 12px; max-width: 16rem;">
                    Plugin-specific details for {{ taskProps.data.node.task.id }} would render here.
                </div>
            </template>
        </Topology>
    </div>`,
})

const LOW_ZOOM = 0.3

// Below 50% a task used to collapse to an icon-only pill and read as missing (kestra-io/kestra-ee#13389).
export const LevelOfDetailLowZoom: StoryObj<typeof Topology> = {
    name: "Level of Detail — Low zoom keeps the card",
    render: LodTemplate,
    globals: {theme: "dark"},
    args: {
        id: "story-lod-low-zoom",
        source: STATUS_SHOWCASE_SOURCE,
        flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
        defaultViewport: {x: 0, y: 0, zoom: LOW_ZOOM},
    },
    play: async ({canvasElement}) => {
        const node = () => canvasElement.querySelector<HTMLElement>("[data-id=\"root.log_start\"]")

        await waitFor(() => expect(node()).not.toBeNull())

        const card = node()!.querySelector<HTMLElement>(".node-core")
        expect(card).not.toBeNull()
        expect(card!.textContent).toContain("log_start")
        expect(Math.abs(card!.getBoundingClientRect().width - node()!.getBoundingClientRect().width)).toBeLessThan(1)
    },
}

export const LevelOfDetailDefault = LodTemplate.bind({})
LevelOfDetailDefault.storyName = "Level of Detail — Default"
LevelOfDetailDefault.args = {
    id: "story-lod-default",
    source: STATUS_SHOWCASE_SOURCE,
    flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: true,
    execution: MIXED_LANE_EXECUTION,
    defaultViewport: {x: 0, y: 0, zoom: 1},
}

const PEEK = "[data-test=\"node-details-peek\"]"

const peeksIn = (canvasElement: HTMLElement) => Array.from(canvasElement.querySelectorAll<HTMLElement>(PEEK))

const taskCardIn = (canvasElement: HTMLElement, uid: string) =>
    canvasElement.querySelector<HTMLElement>(`[data-id="${uid}"] .node-core`)

function expectClearOfEveryOtherTask(canvasElement: HTMLElement, hoveredUid: string) {
    const box = peeksIn(canvasElement)[0].getBoundingClientRect()
    const others = Array.from(canvasElement.querySelectorAll<HTMLElement>("[data-id] .node-core"))
        .filter((card) => card.closest("[data-id]")?.getAttribute("data-id") !== hoveredUid)

    expect(others.length).toBeGreaterThan(0)
    for (const card of others) {
        const other = card.getBoundingClientRect()
        const clear = box.right <= other.left || box.left >= other.right || box.bottom <= other.top || box.top >= other.bottom
        expect(clear, `peek overlaps ${card.closest("[data-id]")?.getAttribute("data-id")}`).toBe(true)
    }
}

export const LevelOfDetailExpanded: StoryObj<typeof Topology> = {
    name: "Level of Detail — Expanded (> 130% zoom), nothing open until a task is pointed at",
    render: LodTemplate,
    args: {
        id: "story-lod-expanded",
        source: STATUS_SHOWCASE_SOURCE,
        flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
        execution: MIXED_LANE_EXECUTION,
        defaultViewport: {x: 0, y: 0, zoom: 1.5},
    },
    play: async ({canvasElement}) => {
        await waitFor(() => expect(taskCardIn(canvasElement, "root.log_start")).not.toBeNull())

        expect(peeksIn(canvasElement)).toHaveLength(0)
    },
}

export const DetailsPeekOnHoverVertical: StoryObj<typeof Topology> = {
    name: "Details Peek — Hover, Vertical Flow",
    render: LodTemplate,
    args: {
        id: "story-details-peek-vertical",
        source: STATUS_SHOWCASE_SOURCE,
        flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: false,
        execution: MIXED_LANE_EXECUTION,
        defaultViewport: {x: 0, y: 0, zoom: 1.5},
    },
    play: async ({canvasElement}) => {
        await waitFor(() => expect(taskCardIn(canvasElement, "root.log_start")).not.toBeNull())
        await userEvent.hover(taskCardIn(canvasElement, "root.log_start")!)

        await waitFor(() => expect(peeksIn(canvasElement)).toHaveLength(1))
        const peek = peeksIn(canvasElement)[0]
        expect(peek.querySelector("[data-test=\"node-details-peek-title\"]")!.textContent).toBe("log_start")

        const box = peek.getBoundingClientRect()
        const elementPaintedAtThePeekCentre = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2)
        expect(peek.contains(elementPaintedAtThePeekCentre)).toBe(true)

        expectClearOfEveryOtherTask(canvasElement, "root.log_start")
    },
}

export const DetailsPeekHorizontalParallel: StoryObj<typeof Topology> = {
    name: "Details Peek — Hover, Horizontal Parallel",
    render: LodTemplate,
    args: {
        id: "story-details-peek-horizontal",
        source: STATUS_SHOWCASE_SOURCE,
        flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
        execution: MIXED_LANE_EXECUTION,
        defaultViewport: {x: 0, y: 0, zoom: 1.5},
    },
    play: async ({canvasElement}) => {
        const branch = "root.parallel_status_showcase.branch_success"
        await waitFor(() => expect(taskCardIn(canvasElement, branch)).not.toBeNull())
        await userEvent.hover(taskCardIn(canvasElement, branch)!)

        await waitFor(() => expect(peeksIn(canvasElement)).toHaveLength(1))

        expectClearOfEveryOtherTask(canvasElement, branch)
    },
}

export const DetailsPeekPinnedByClick: StoryObj<typeof Topology> = {
    name: "Details Peek — Pinned By A Click",
    render: LodTemplate,
    args: {
        id: "story-details-peek-pinned",
        source: STATUS_SHOWCASE_SOURCE,
        flowGraph: MIXED_LANE_GRAPH as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: false,
        execution: MIXED_LANE_EXECUTION,
        defaultViewport: {x: 0, y: 0, zoom: 1.5},
    },
    play: async ({canvasElement}) => {
        await waitFor(() => expect(taskCardIn(canvasElement, "root.log_start")).not.toBeNull())
        await userEvent.click(taskCardIn(canvasElement, "root.log_start")!)
        await userEvent.unhover(taskCardIn(canvasElement, "root.log_start")!)

        await waitFor(() => expect(peeksIn(canvasElement)).toHaveLength(1))
        expect(peeksIn(canvasElement)[0].querySelector("[data-test=\"node-details-peek-title\"]")!.textContent).toBe("log_start")

        await userEvent.click(taskCardIn(canvasElement, "root.log_start")!)
        await waitFor(() => expect(peeksIn(canvasElement)).toHaveLength(0))
    },
}

export const LevelOfDetailExpandedWithoutDetails: StoryObj<typeof Topology> = {
    name: "Level of Detail — Expanded, no details to show",
    render: (args) => ({
        components: {Topology},
        setup() {
            return {args}
        },
        template: `<div style="height: 600px; width: 100%;">
            <Topology v-bind="args">
                <template #taskDetails><span v-if="false" /></template>
            </Topology>
        </div>`,
    }),
    args: {...LevelOfDetailExpanded.args, id: "story-lod-expanded-empty"},
    play: async ({canvasElement}) => {
        await waitFor(() => expect(taskCardIn(canvasElement, "root.log_start")).not.toBeNull())
        await userEvent.hover(taskCardIn(canvasElement, "root.log_start")!)

        await waitFor(() => expect(peeksIn(canvasElement)).toHaveLength(1))
        expect(getComputedStyle(peeksIn(canvasElement)[0]).display).toBe("none")
    },
}

const DURATION_BAR_SOURCE = `
id: duration_bar_showcase
namespace: qa.topology
tasks:
  - id: quick_query
    type: io.kestra.plugin.core.log.Log
    message: "Quick query"
  - id: transform_data
    type: io.kestra.plugin.core.log.Log
    message: "Transform data"
  - id: load_warehouse
    type: io.kestra.plugin.core.log.Log
    message: "Load warehouse"
  - id: notify_team
    type: io.kestra.plugin.core.log.Log
    message: "Notify team"
`.trim()

function logTask(id: string, message: string) {
    return {id, type: "io.kestra.plugin.core.log.Log", message}
}

const DURATION_BAR_GRAPH = {
    nodes: [
        {uid: "root.root-durationbar", type: "io.kestra.core.models.hierarchies.GraphClusterRoot"},
        {uid: "root.end-durationbar", type: "io.kestra.core.models.hierarchies.GraphClusterEnd"},
        {uid: "root.quick_query", type: "io.kestra.core.models.hierarchies.GraphTask", task: logTask("quick_query", "Quick query"), relationType: "SEQUENTIAL"},
        {uid: "root.transform_data", type: "io.kestra.core.models.hierarchies.GraphTask", task: logTask("transform_data", "Transform data"), relationType: "SEQUENTIAL"},
        {uid: "root.load_warehouse", type: "io.kestra.core.models.hierarchies.GraphTask", task: logTask("load_warehouse", "Load warehouse"), relationType: "SEQUENTIAL"},
        {uid: "root.notify_team", type: "io.kestra.core.models.hierarchies.GraphTask", task: logTask("notify_team", "Notify team"), relationType: "SEQUENTIAL"},
    ],
    edges: [
        {source: "root.root-durationbar", target: "root.quick_query", relation: {}},
        {source: "root.quick_query", target: "root.transform_data", relation: {relationType: "SEQUENTIAL"}},
        {source: "root.transform_data", target: "root.load_warehouse", relation: {relationType: "SEQUENTIAL"}},
        {source: "root.load_warehouse", target: "root.notify_team", relation: {relationType: "SEQUENTIAL"}},
        {source: "root.notify_team", target: "root.end-durationbar", relation: {}},
    ],
    clusters: [],
}

function taskRunWithHistory(taskId: string, histories: {date: string; state: string}[]) {
    return {
        id: `${taskId}-run`,
        taskId,
        state: {
            current: histories[histories.length - 1].state,
            histories,
        },
    }
}

// load_warehouse's inter-attempt backoff is billed as queued, not running, matching bucketOf().
const DURATION_BAR_EXECUTION = {
    id: "story-execution-duration-bar",
    state: {current: "SUCCESS", histories: [{date: "2026-01-01T00:00:00.000Z", state: "CREATED"}]},
    taskRunList: [
        taskRunWithHistory("quick_query", [
            {date: "2026-01-01T00:00:00.000Z", state: "CREATED"},
            {date: "2026-01-01T00:00:00.050Z", state: "RUNNING"},
            {date: "2026-01-01T00:00:00.055Z", state: "SUCCESS"},
        ]),
        taskRunWithHistory("transform_data", [
            {date: "2026-01-01T00:00:01.250Z", state: "CREATED"},
            {date: "2026-01-01T00:00:01.330Z", state: "RUNNING"},
            {date: "2026-01-01T00:00:05.750Z", state: "SUCCESS"},
        ]),
        taskRunWithHistory("load_warehouse", [
            {date: "2026-01-01T00:00:05.750Z", state: "CREATED"},
            {date: "2026-01-01T00:00:05.790Z", state: "RUNNING"},
            {date: "2026-01-01T00:00:07.190Z", state: "FAILED"},
            {date: "2026-01-01T00:00:07.190Z", state: "RETRYING"},
            {date: "2026-01-01T00:00:07.890Z", state: "RUNNING"},
            {date: "2026-01-01T00:00:09.190Z", state: "FAILED"},
        ]),
        taskRunWithHistory("notify_team", [
            {date: "2026-01-01T00:00:00.000Z", state: "SKIPPED"},
        ]),
    ],
}

const DURATION_BAR_FLOWGRAPH = withExecutionId(DURATION_BAR_GRAPH, DURATION_BAR_EXECUTION.id)

export const DurationBarComparison = Template.bind({})
DurationBarComparison.storyName = "Duration Bar — Several Durations Side By Side"
DurationBarComparison.args = {
    id: "story-duration-bar-comparison",
    source: DURATION_BAR_SOURCE,
    flowGraph: DURATION_BAR_FLOWGRAPH as unknown as FlowGraph,
    isReadOnly: true,
    isHorizontal: false,
    execution: DURATION_BAR_EXECUTION,
}
DurationBarComparison.play = async ({canvasElement}) => {
    const nodeOf = (taskId: string) => canvasElement.querySelector(`[data-id="root.${taskId}"]`) as HTMLElement | null
    const barOf = (taskId: string) => nodeOf(taskId)?.querySelector("[data-test=\"duration-compact-bar\"]") as HTMLElement | null
    const filledWidthOf = (taskId: string) =>
        Array.from(barOf(taskId)!.querySelectorAll<HTMLElement>("[data-test='duration-task-bar']"))
            .reduce((sum, segment) => sum + segment.getBoundingClientRect().width, 0)

    await waitFor(() => expect(barOf("transform_data")).not.toBeNull())

    expect(barOf("quick_query")).not.toBeNull()
    expect(barOf("load_warehouse")).not.toBeNull()
    expect(barOf("notify_team")).toBeNull()

    const longest = filledWidthOf("transform_data")
    expect(filledWidthOf("quick_query")).toBeLessThan(longest / 2)
    expect(filledWidthOf("load_warehouse")).toBeLessThan(longest)

    for (const taskId of ["quick_query", "transform_data", "notify_team"]) {
        const box = nodeOf(taskId)!.getBoundingClientRect()
        const card = nodeOf(taskId)!.querySelector(".node-core")!.getBoundingClientRect()
        expect(nodeOf(taskId)!.style.height).toBe(`${NODE_SIZES.TASK_HEIGHT_EXECUTION + NODE_SIZES.TASK_STATUS_ROW_HEIGHT}px`)
        expect(Math.round(card.height)).toBe(Math.round(box.height - NODE_SIZES.TASK_STATUS_ROW_HEIGHT))
        expect(Math.round(card.top)).toBe(Math.round(box.top))
    }

    const root = canvasElement.ownerDocument.documentElement
    const originalTheme = root.className
    const taskBars = ["quick_query", "load_warehouse"].map(taskId =>
        barOf(taskId)!.querySelector<HTMLElement>("[data-test='duration-task-bar']")!,
    )
    try {
        root.classList.remove("dark", "dark-2")
        root.classList.add("light")
        const lightColors = taskBars.map(bar => getComputedStyle(bar).backgroundColor)

        root.classList.remove("light")
        root.classList.add("dark")
        await waitFor(() => {
            taskBars.forEach((bar, index) => {
                expect(getComputedStyle(bar).backgroundColor).not.toBe(lightColors[index])
            })
        })
    } finally {
        root.className = originalTheme
    }
}

const taskRunWithAttempts = (taskId: string, current: string, attempts: number) => ({
    ...taskRunWithHistory(taskId, [
        {date: "2026-01-01T00:00:00.000Z", state: "RUNNING"},
        {date: "2026-01-01T00:00:01.790Z", state: current},
    ]),
    attempts: Array.from({length: attempts}, () => ({state: {current}})),
})

const NODE_STATES_EXECUTION = {
    id: "story-execution-node-states",
    state: {current: "FAILED"},
    taskRunList: [
        taskRunWithAttempts("quick_query", "SUCCESS", 1),
        taskRunWithAttempts("transform_data", "FAILED", 3),
        taskRunWithAttempts("load_warehouse", "KILLING", 1),
        taskRunWithAttempts("notify_team", "RUNNING", 1),
    ],
}

export const NodeStatusChips: StoryObj<typeof Topology> = {
    render: () => ({
        components: {Topology},
        setup() {
            return {
                source: DURATION_BAR_SOURCE,
                flowGraph: withExecutionId(DURATION_BAR_GRAPH, NODE_STATES_EXECUTION.id) as unknown as FlowGraph,
                execution: NODE_STATES_EXECUTION,
                artifactCounts: {quick_query: 1, transform_data: 3},
            }
        },
        template: `
            <div style="height: 560px; width: 420px;">
                <Topology id="story-node-states" :source="source" :flowGraph="flowGraph" :execution="execution" :artifactCounts="artifactCounts" isReadOnly :isHorizontal="false" />
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const nodeOf = (taskId: string) => canvasElement.querySelector(`[data-id="root.${taskId}"]`) as HTMLElement | null

        await waitFor(() => expect(nodeOf("quick_query")).not.toBeNull())

        const chipState = (taskId: string) => nodeOf(taskId)!.querySelector("[data-test='node-status-chip']")?.getAttribute("data-state")
        expect(chipState("quick_query")).toBe("SUCCESS")
        expect(chipState("transform_data")).toBe("FAILED")
        expect(chipState("load_warehouse")).toBe("KILLING")
        expect(chipState("notify_team")).toBe("RUNNING")

        expect(nodeOf("quick_query")!.querySelector("[data-test='node-artifact-badge']")?.textContent?.trim()).toBe("1 artifact")
        expect(nodeOf("transform_data")!.querySelector("[data-test='node-artifact-badge']")?.textContent?.trim()).toBe("3 artifacts")
        expect(nodeOf("load_warehouse")!.querySelector("[data-test='node-artifact-badge']")).toBeNull()

        expect(nodeOf("transform_data")!.querySelector("[data-test='node-retry-marker']")).not.toBeNull()
        expect(nodeOf("quick_query")!.querySelector("[data-test='node-retry-marker']")).toBeNull()

        for (const taskId of ["quick_query", "transform_data", "load_warehouse", "notify_team"]) {
            const card = nodeOf(taskId)!.querySelector(".node-core")!.getBoundingClientRect()
            const row = nodeOf(taskId)!.querySelector("[data-test='node-status-row']")!.getBoundingClientRect()
            expect(Math.round(row.top)).toBeGreaterThanOrEqual(Math.round(card.bottom))
        }
    },
}

const RUNNER_TASK = {id: "run_script", type: "io.kestra.plugin.scripts.python.Script", taskRunner: {type: "io.kestra.plugin.scripts.runner.docker.Docker"}}

const RUNNER_GRAPH = {
    nodes: [
        {uid: "root.root-1", type: "io.kestra.core.models.hierarchies.GraphClusterRoot"},
        {uid: "root.end-1", type: "io.kestra.core.models.hierarchies.GraphClusterEnd"},
        {uid: "root.run_script", type: "io.kestra.core.models.hierarchies.GraphTask", task: RUNNER_TASK},
    ],
    edges: [
        {source: "root.root-1", target: "root.run_script", relation: {}},
        {source: "root.run_script", target: "root.end-1", relation: {}},
    ],
    clusters: [],
}

const RUNNER_EXECUTION = {
    id: "story-execution-runner",
    state: {current: "SUCCESS"},
    taskRunList: [taskRunWithAttempts("run_script", "SUCCESS", 1)],
}

export const TaskRunnerAboveTheTaskId: StoryObj<typeof Topology> = {
    render: () => ({
        components: {Topology},
        setup() {
            return {
                source: "id: runner\nnamespace: company.team\ntasks:\n  - id: run_script\n    type: io.kestra.plugin.scripts.python.Script\n",
                flowGraph: withExecutionId(RUNNER_GRAPH, RUNNER_EXECUTION.id) as unknown as FlowGraph,
                execution: RUNNER_EXECUTION,
            }
        },
        template: `
            <div style="height: 320px; width: 420px;">
                <Topology id="story-runner" :source="source" :flowGraph="flowGraph" :execution="execution" isReadOnly :isHorizontal="false" />
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const node = () => canvasElement.querySelector("[data-id=\"root.run_script\"]") as HTMLElement | null

        await waitFor(() => expect(node()!.querySelector("[data-test='node-runner-badge']")).not.toBeNull())

        const badge = node()!.querySelector("[data-test='node-runner-badge']")!.getBoundingClientRect()
        const title = node()!.querySelector(".task-title")!.getBoundingClientRect()
        const card = node()!.querySelector(".node-core")!.getBoundingClientRect()
        expect(badge.bottom).toBeLessThanOrEqual(title.top + 1)
        expect(badge.top).toBeGreaterThanOrEqual(card.top)
    },
}

// A running task's bar keeps updating every tick — the node's laid-out box must not move as a
// result (kestra-io/kestra#19666's hard constraint, the reason this issue's slot was reserved).
export const DurationBarRunningFootprint: StoryObj<typeof Topology> = {
    render: () => ({
        components: {Topology},
        setup() {
            const runningExecution = {
                id: "story-execution-duration-bar-running",
                state: {current: "RUNNING", histories: [{date: new Date(Date.now() - 10_000).toISOString(), state: "CREATED"}]},
                taskRunList: [
                    taskRunWithHistory("quick_query", [
                        {date: new Date(Date.now() - 5_000).toISOString(), state: "CREATED"},
                        {date: new Date(Date.now() - 4_800).toISOString(), state: "RUNNING"},
                    ]),
                ],
            }
            return {
                source: DURATION_BAR_SOURCE,
                flowGraph: withExecutionId(DURATION_BAR_GRAPH, runningExecution.id) as unknown as FlowGraph,
                execution: runningExecution,
            }
        },
        template: `
            <div style="height: 300px; width: 300px;">
                <Topology id="story-duration-bar-running" :source="source" :flowGraph="flowGraph" :execution="execution" :defaultViewport="{x: 0, y: 0, zoom: 1}" isReadOnly :isHorizontal="false" />
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const node = () => canvasElement.querySelector("[data-id=\"root.quick_query\"]") as HTMLElement | null

        await expect(node()).not.toBeNull()
        await waitFor(() => expect(node()!.querySelector(".node-footer [data-test=\"duration-compact-bar\"] [data-test=\"duration-task-bar\"]")).not.toBeNull())
        const dimensionsOf = (el: HTMLElement) => ({width: el.style.width, height: el.style.height})
        const before = dimensionsOf(node()!)
        const barWidth = () => parseFloat(node()!.querySelector<HTMLElement>("[data-test='duration-task-bar']")!.style.width)
        const widthBefore = barWidth()

        await waitFor(() => expect(barWidth()).toBeGreaterThan(widthBefore), {timeout: 3_000})
        expect(dimensionsOf(node()!)).toEqual(before)
        expect(dimensionsOf(node()!)).toEqual({width: `${NODE_SIZES.TASK_WIDTH_EXECUTION}px`, height: `${NODE_SIZES.TASK_HEIGHT_EXECUTION + NODE_SIZES.TASK_STATUS_ROW_HEIGHT}px`})
    },
}

// Three independent canvases, the same flow, three different starting zooms — one zoomed out,
// one at rest, one above the expanded threshold. If a level of detail ever changed the
// laid-out footprint, the same node would measure differently across them; it must not
// (kestra-io/kestra#19666's hard constraint: crossing a zoom threshold moves no node).
export const FootprintInvariance: StoryObj<typeof Topology> = {
    render: () => ({
        components: {Topology},
        setup() {
            return {
                source: STATUS_SHOWCASE_SOURCE,
                flowGraph: STATUS_SHOWCASE_GRAPH as unknown as FlowGraph,
            }
        },
        template: `
            <div style="display: flex; gap: 8px;">
                <div id="footprint-low" style="height: 420px; width: 420px;">
                    <Topology id="story-footprint-low" :source="source" :flowGraph="flowGraph" isReadOnly :isHorizontal="true" :defaultViewport="{x: 0, y: 0, zoom: 0.3}" />
                </div>
                <div id="footprint-default" style="height: 420px; width: 420px;">
                    <Topology id="story-footprint-default" :source="source" :flowGraph="flowGraph" isReadOnly :isHorizontal="true" :defaultViewport="{x: 0, y: 0, zoom: 1}" />
                </div>
                <div id="footprint-expanded" style="height: 420px; width: 420px;">
                    <Topology id="story-footprint-expanded" :source="source" :flowGraph="flowGraph" isReadOnly :isHorizontal="true" :defaultViewport="{x: 0, y: 0, zoom: 1.6}" />
                </div>
            </div>
        `,
    }),
    play: async ({canvasElement}) => {
        const nodeAt = (containerId: string) =>
            canvasElement.querySelector(`#${containerId} [data-id="root.log_start"]`) as HTMLElement | null

        const zoomedOut = nodeAt("footprint-low")
        const atRest = nodeAt("footprint-default")
        const expanded = nodeAt("footprint-expanded")

        await expect(zoomedOut).not.toBeNull()
        await expect(atRest).not.toBeNull()
        await expect(expanded).not.toBeNull()

        const dimensionsOf = (el: HTMLElement) => ({width: el.style.width, height: el.style.height})

        expect(dimensionsOf(zoomedOut!)).toEqual({width: `${NODE_SIZES.TASK_WIDTH}px`, height: `${NODE_SIZES.TASK_HEIGHT}px`})
        expect(dimensionsOf(atRest!)).toEqual(dimensionsOf(zoomedOut!))
        expect(dimensionsOf(expanded!)).toEqual(dimensionsOf(zoomedOut!))
    },
}

const NESTED_LOOP_SOURCE = `
id: nested_loop_demo
namespace: company.team
tasks:
  - id: per_region
    type: io.kestra.plugin.core.flow.Loop
    values: ["EMEA", "AMER", "APAC"]
    tasks:
      - id: per_quarter
        type: io.kestra.plugin.core.flow.Loop
        values: ["Q1", "Q2", "Q3", "Q4"]
        tasks:
          - id: fetch_sales
            type: io.kestra.plugin.core.log.Log
            message: "Fetching {{ parent.taskrun.value }} {{ taskrun.value }}"
          - id: summarize
            type: io.kestra.plugin.core.log.Log
            message: "Summarizing {{ parent.taskrun.value }} {{ taskrun.value }}"
`.trim()

const NESTED_LOOP_EXECUTION = {
    id: "story-execution-nested-loop",
    state: {current: "SUCCESS"},
    taskRunList: [
        taskRun("per_region", "SUCCESS"),
        taskRun("per_quarter", "SUCCESS"),
        taskRun("fetch_sales", "SUCCESS"),
        taskRun("summarize", "SUCCESS"),
    ],
}

export const NestedFlowableLanes: StoryObj<typeof Topology> = {
    name: "Nested Flowable Lanes",
    render: Template,
    args: {
        id: "story-nested-flowable-lanes",
        source: NESTED_LOOP_SOURCE,
        flowGraph: withExecutionId(nestedLoopDemo, NESTED_LOOP_EXECUTION.id) as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
        execution: NESTED_LOOP_EXECUTION,
    },
    play: async ({canvasElement}) => {
        const laneOf = (id: string) => canvasElement.querySelector<HTMLElement>(`[data-id="${id}"]`)

        await waitFor(() => expect(laneOf("cluster_root.per_region.per_quarter")).not.toBeNull())
        const outer = laneOf("cluster_root.per_region")!.getBoundingClientRect()
        const inner = laneOf("cluster_root.per_region.per_quarter")!.getBoundingClientRect()
        const zoom = outer.height / parseFloat(laneOf("cluster_root.per_region")!.style.height)

        expect(inner.top).toBeGreaterThanOrEqual(outer.top + NODE_SIZES.LANE_HEADER_HEIGHT * zoom)
        expect(inner.left).toBeGreaterThanOrEqual(outer.left)
        expect(inner.bottom).toBeLessThanOrEqual(outer.bottom)
        expect(inner.right).toBeLessThanOrEqual(outer.right)
    },
}

const NESTED_LOOP_LANES_KEY = "topology-collapsed-lanes:main:company.team:nested-loop"

export const RemembersCollapsedLanes: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        ...NestedFlowableLanes.args,
        id: "story-remembers-collapsed-lanes",
        lanesStorageKey: NESTED_LOOP_LANES_KEY,
    },
    beforeEach: () => {
        localStorage.setItem(NESTED_LOOP_LANES_KEY, JSON.stringify(["root.per_region.per_quarter"]))
    },
    play: async ({canvasElement}) => {
        const nodeOf = (id: string) => canvasElement.querySelector<HTMLElement>(`[data-id="${id}"]`)

        await waitFor(() => expect(nodeOf("root.per_region.per_quarter")).not.toBeNull())
        expect(nodeOf("cluster_root.per_region")).not.toBeNull()
        expect(nodeOf("cluster_root.per_region.per_quarter")).toBeNull()
        expect(nodeOf("root.per_region.per_quarter.fetch_sales")).toBeNull()
    },
}

/** `--ks-topology-panel-bottom` lifts the bottom panels (the zoom controls) off the canvas edge, set on the topology or an ancestor */
export const PanelBottomOffset: StoryObj<typeof Topology> = {
    render: (args) => ({
        components: {Topology},
        setup() {
            return {args}
        },
        template: "<div style=\"height: 600px; width: 100%; --ks-topology-panel-bottom: 2rem;\"><Topology v-bind=\"args\" /></div>",
    }),
    args: {
        id: "story-panel-bottom",
        source: ALLOW_FAILURE_SOURCE,
        flowGraph: allowFailureDemo as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
    },
    async play({canvasElement}) {
        await waitFor(() => expect(canvasElement.querySelector(".vue-flow__panel.bottom")).not.toBeNull())
        await expect(getComputedStyle(canvasElement.querySelector(".vue-flow__panel.bottom")!).bottom).toBe("32px")
    },
}

const NARROW_LANE_HEADER_WIDTH = 25 * 16

function largeFlow(taskCount: number) {
    const taskIds = Array.from({length: taskCount}, (_, index) => `task_${index + 1}`)
    const rootUid = "root.root-large"
    const endUid = "root.end-large"
    const taskUids = taskIds.map((taskId) => `root.${taskId}`)
    const chain = [rootUid, ...taskUids, endUid]
    const flowGraph = {
        nodes: [
            {uid: rootUid, type: "io.kestra.core.models.hierarchies.GraphClusterRoot"},
            {uid: endUid, type: "io.kestra.core.models.hierarchies.GraphClusterEnd"},
            ...taskIds.map((taskId) => ({
                uid: `root.${taskId}`,
                type: "io.kestra.core.models.hierarchies.GraphTask",
                task: {id: taskId, type: "io.kestra.plugin.core.log.Log", message: taskId},
                relationType: "SEQUENTIAL",
            })),
        ],
        edges: chain.slice(1).map((target, index) => ({source: chain[index], target, relation: {relationType: "SEQUENTIAL"}})),
        clusters: [],
    }
    const source = [
        `id: large_flow_${taskCount}`,
        "namespace: qa.topology",
        "tasks:",
        ...taskIds.flatMap((taskId) => [`  - id: ${taskId}`, "    type: io.kestra.plugin.core.log.Log", `    message: ${taskId}`]),
    ].join("\n")
    return {flowGraph: flowGraph as unknown as FlowGraph, source}
}

function largeExecution(id: string, states: Record<number, string>, lastTask: number) {
    return {
        id,
        state: {current: Object.values(states).includes("RUNNING") ? "RUNNING" : "FAILED"},
        taskRunList: Array.from({length: lastTask}, (_, index) => taskRun(`task_${index + 1}`, states[index + 1] ?? "SUCCESS")),
    }
}

function viewportOf(canvasElement: HTMLElement) {
    const pane = canvasElement.querySelector<HTMLElement>(".vue-flow__viewport")!
    const [x, y, zoom] = pane.style.transform.match(/-?\d+(\.\d+)?/g)!.map(Number)
    return {x, y, zoom}
}

function canvasRect(canvasElement: HTMLElement) {
    return canvasElement.querySelector<HTMLElement>(".vue-flow")!.getBoundingClientRect()
}

function nodeRect(canvasElement: HTMLElement, uid: string) {
    return canvasElement.querySelector<HTMLElement>(`[data-id="${uid}"]`)!.getBoundingClientRect()
}

function isInside(inner: DOMRect, outer: DOMRect) {
    return inner.left >= outer.left && inner.top >= outer.top && inner.right <= outer.right && inner.bottom <= outer.bottom
}

function minimapOf(canvasElement: HTMLElement) {
    return canvasElement.querySelector<HTMLElement>("[data-test='topology-minimap']")
}

async function untilOpened(canvasElement: HTMLElement, uid: string) {
    await waitFor(() => expect(canvasElement.querySelector(`[data-id="${uid}"]`)).not.toBeNull(), {timeout: 10000})
    await waitFor(() => expect(viewportOf(canvasElement).zoom).toBeCloseTo(READABLE_ZOOM, 3), {timeout: 10000})
}

const LARGE_FLOW = largeFlow(300)

export const LargeFlowOpensAtStart: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        id: "story-large-flow-start",
        ...LARGE_FLOW,
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_1")
        const canvas = canvasRect(canvasElement)
        const first = nodeRect(canvasElement, "root.task_1")

        expect(isInside(first, canvas)).toBe(true)
        expect(first.left - canvas.left).toBeLessThan(canvas.width / 3)
        expect(nodeRect(canvasElement, "root.root-large").left).toBeGreaterThanOrEqual(canvas.left)
    },
}

export const LargeFlowMinimapPans: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        id: "story-large-flow-minimap",
        ...LARGE_FLOW,
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_1")
        await waitFor(() => expect(minimapOf(canvasElement)).not.toBeNull())
        const minimap = minimapOf(canvasElement)!
        const opened = viewportOf(canvasElement)
        const box = minimap.getBoundingClientRect()

        minimap.dispatchEvent(new PointerEvent("pointerdown", {bubbles: true, button: 0, pointerId: 1, clientX: box.right - 4, clientY: box.top + box.height / 2}))
        minimap.dispatchEvent(new PointerEvent("pointerup", {bubbles: true, button: 0, pointerId: 1}))

        await waitFor(() => expect(viewportOf(canvasElement).x).toBeLessThan(opened.x - 1000))
        expect(viewportOf(canvasElement).zoom).toBeCloseTo(opened.zoom, 3)
    },
}

export const LargeFlowVertical: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        id: "story-large-flow-vertical",
        ...LARGE_FLOW,
        isReadOnly: true,
        isHorizontal: false,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_1")
        const canvas = canvasRect(canvasElement)
        const first = nodeRect(canvasElement, "root.task_1")

        expect(isInside(first, canvas)).toBe(true)
        expect(first.top - canvas.top).toBeLessThan(canvas.height / 3)
        expect(Math.abs((first.left + first.right) / 2 - (canvas.left + canvas.right) / 2)).toBeLessThan(2)
    },
}

export const LargeExecutionFailedTask: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        id: "story-large-execution-failed",
        ...LARGE_FLOW,
        flowGraph: withExecutionId(LARGE_FLOW.flowGraph, "story-large-failed") as unknown as FlowGraph,
        execution: largeExecution("story-large-failed", {150: "FAILED"}, 150),
        openingTaskId: "task_150",
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_150")
        const canvas = canvasRect(canvasElement)
        const failed = nodeRect(canvasElement, "root.task_150")

        expect(isInside(failed, canvas)).toBe(true)
        expect(Math.abs((failed.left + failed.right) / 2 - (canvas.left + canvas.right) / 2)).toBeLessThan(2)
    },
}

const RUNNING_EXECUTION_ID = "story-large-running"

export const LargeExecutionRunning: StoryObj<typeof Topology> = {
    render: (args) => ({
        components: {Topology},
        setup() {
            const execution = ref(largeExecution(RUNNING_EXECUTION_ID, {200: "RUNNING"}, 200))
            function advance() {
                execution.value = largeExecution(RUNNING_EXECUTION_ID, {200: "FAILED", 201: "RUNNING"}, 201)
            }
            return {args, execution, advance}
        },
        template: `
            <button data-test="advance-execution" @click="advance">advance</button>
            <div style="height: 600px; width: 100%;"><Topology v-bind="args" :execution="execution" /></div>
        `,
    }),
    args: {
        id: "story-large-execution-running",
        ...LARGE_FLOW,
        flowGraph: withExecutionId(LARGE_FLOW.flowGraph, RUNNING_EXECUTION_ID) as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_200")
        const canvas = canvasRect(canvasElement)
        const running = nodeRect(canvasElement, "root.task_200")
        expect(Math.abs((running.left + running.right) / 2 - (canvas.left + canvas.right) / 2)).toBeLessThan(2)
        const opened = viewportOf(canvasElement)

        await userEvent.click(canvasElement.querySelector<HTMLElement>("[data-test='advance-execution']")!)
        await new Promise((resolve) => setTimeout(resolve, 500))

        expect(viewportOf(canvasElement)).toEqual(opened)
    },
}

export const SmallFlowUnchanged: StoryObj<typeof Topology> = {
    render: Template,
    args: {
        id: "story-small-flow",
        source: ALLOW_FAILURE_SOURCE,
        flowGraph: allowFailureDemo as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await waitFor(() => expect(canvasElement.querySelector("[data-id='root.print_to_console']")).not.toBeNull())
        await waitFor(() => expect(viewportOf(canvasElement).zoom).toBeGreaterThan(READABLE_ZOOM))
        const canvas = canvasRect(canvasElement)

        for (const node of canvasElement.querySelectorAll<HTMLElement>(".vue-flow__node")) {
            expect(isInside(node.getBoundingClientRect(), canvas)).toBe(true)
        }
        expect(minimapOf(canvasElement)).toBeNull()
    },
}

const HUGE_FLOW = largeFlow(1000)
const HUGE_FLOW_BUDGET_MS = 8000
let hugeFlowMountedAt = 0

export const LargeFlow1000Nodes: StoryObj<typeof Topology> = {
    render: (args) => ({
        components: {Topology},
        setup() {
            hugeFlowMountedAt = performance.now()
            return {args}
        },
        template: "<div style=\"height: 600px; width: 100%;\"><Topology v-bind=\"args\" /></div>",
    }),
    args: {
        id: "story-large-flow-1000",
        ...HUGE_FLOW,
        isReadOnly: true,
        isHorizontal: true,
    },
    play: async ({canvasElement}) => {
        await untilOpened(canvasElement, "root.task_1")

        expect(performance.now() - hugeFlowMountedAt).toBeLessThan(HUGE_FLOW_BUDGET_MS)
        expect(isInside(nodeRect(canvasElement, "root.task_1"), canvasRect(canvasElement))).toBe(true)
    },
}

const SINGLE_TASK_LOOP_SOURCE = `
id: single_loop
namespace: company.team
tasks:
  - id: only_loop
    type: io.kestra.plugin.core.flow.Loop
    values: ["a", "b", "c"]
    tasks:
      - id: one_log
        type: io.kestra.plugin.core.log.Log
        message: "{{ item.value }}"
`.trim()

const SINGLE_TASK_LOOP_EXECUTION = {
    id: "story-execution-single-task-loop",
    state: {current: "SUCCESS"},
    taskRunList: [
        taskRun("only_loop", "SUCCESS"),
        taskRun("one_log", "SUCCESS"),
    ],
}

const SINGLE_TASK_LOOP_LANES: Record<string, LoopLaneData> = {
    "root.only_loop": {
        taskId: "only_loop",
        status: "ready",
        parentScoped: true,
        iterationCount: 3,
        terminatedIterations: {SUCCESS: 3},
        state: "SUCCESS",
    },
}

export const SingleTaskLoopKeepsItsScopePicker: StoryObj<typeof Topology> = {
    name: "Single-Task Loop Keeps Its Scope Picker",
    render: (args) => ({
        components: {Topology},
        setup: () => ({args}),
        template: `<div style="height: 600px; width: 100%;">
            <Topology v-bind="args">
                <template #loopScope><button type="button" data-test="scope-picker">All iterations</button></template>
            </Topology>
        </div>`,
    }),
    args: {
        id: "story-single-task-loop",
        source: SINGLE_TASK_LOOP_SOURCE,
        flowGraph: withExecutionId(singleTaskLoop, SINGLE_TASK_LOOP_EXECUTION.id) as unknown as FlowGraph,
        isReadOnly: true,
        isHorizontal: true,
        execution: SINGLE_TASK_LOOP_EXECUTION,
        loopLanes: SINGLE_TASK_LOOP_LANES,
    },
    play: async ({canvasElement}) => {
        await waitFor(() => expect(canvasElement.querySelector("[data-test='scope-picker']")).not.toBeNull())
        const picker = canvasElement.querySelector<HTMLElement>("[data-test='scope-picker']")!
        const header = canvasElement.querySelector<HTMLElement>("[data-test='topology-lane-header']")!

        expect(header.offsetWidth).toBeLessThan(NARROW_LANE_HEADER_WIDTH)
        expect(getComputedStyle(picker.parentElement!).display).not.toBe("none")
        expect(picker.getBoundingClientRect().width).toBeGreaterThan(0)
    },
}
