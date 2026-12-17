package io.kestra.webserver.services.ai.agent.tool;

import io.kestra.core.ai.agent.models.ArtefactDraft;
import io.kestra.core.ai.agent.models.ArtefactKind;
import io.kestra.core.mcp.models.McpToolAnnotations;
import io.kestra.core.services.FlowService;
import io.kestra.webserver.services.ai.AiServiceManager;
import io.kestra.webserver.services.ai.agent.AgentCallContext;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Authoring sub-agent for flows: runs the existing one-shot generation pipeline
 * (plugin finder → restricted schema → YAML builder) through {@link AiServiceInterface#generateFlow},
 * validates the result, and publishes it as a non-mutating {@link ArtefactDraft}. Nothing is saved —
 * the draft is surfaced to the user for review and apply.
 */
@Singleton
@Requires(bean = AiServiceManager.class)
@McpToolInfo(title = "Author flow", summary = "Drafts or revises a flow from a description in plain language.")
public class AuthorFlowTool implements AiAuthoringTool, McpExposedTool {
    /**
     * Namespace to fall back on when the agent authors a flow without one (the user's prompt carried no
     * namespace and no flow/namespace page was in focus). The one-shot generation pipeline renders
     * {@code namespace} into a non-lenient prompt template that rejects a null value — throwing
     * "Value for the variable 'namespace' is null" — so authoring with no namespace would otherwise
     * hard-fail, and the agent would retry the identical call in a loop. We default to Kestra's canonical
     * example namespace and report the assumption so the agent can tell the user to change it if needed.
     */
    static final String DEFAULT_NAMESPACE = "company.team";

    private final AiServiceManager aiServiceManager;
    private final FlowService flowService;

    @Inject
    public AuthorFlowTool(final AiServiceManager aiServiceManager, final FlowService flowService) {
        this.aiServiceManager = aiServiceManager;
        this.flowService = flowService;
    }

    @Override
    public ArtefactKind artefact() {
        return ArtefactKind.FLOW;
    }

    @Override
    public McpToolAnnotations annotations() {
        return McpToolAnnotations.READ_ONLY;
    }

    @Tool(
        name = "author_flow",
        value = "Draft a new Kestra flow (YAML) from a natural-language description. To change or fix a flow that is already saved, use `revise_flow` instead. The draft is validated and returned; nothing is saved, so do not tell the user the flow has been created or saved. If the draft comes back invalid, call this tool again passing the draft as `currentFlowYaml` with instructions to fix the reported constraints. "
            + "Returns an object { draftId, kind, valid, validationError, yaml, assumedNamespace }: `draftId` and `yaml` identify the draft and `valid` reflects validation (`validationError` holds the constraints when invalid). When the flow was authored without a namespace, `assumedNamespace` holds the namespace it defaulted to — tell the user the flow was drafted in that namespace and that they can change it. If generation fails, the tool errors with the reason instead of returning."
    )
    public Result authorFlow(
        @P(name = "instructions", value = "What the flow should do, or how the current draft should be changed") String instructions,
        @P(name = "namespace", value = "The namespace the flow belongs to; omit if unknown — a new flow authored without one defaults to '" + DEFAULT_NAMESPACE + "'", required = false) String namespace,
        @P(name = "currentFlowYaml", value = "The YAML of a flow that is not saved yet: a previous draft to fix, or unsaved editor content. Omit otherwise", required = false) String currentFlowYaml,
        final AgentCallContext.Context context) {

        // The generation pipeline requires a non-null namespace (see DEFAULT_NAMESPACE). When the agent
        // omits it, fall back — but only a *creation* with no namespace is an assumption worth surfacing:
        // when revising, the real namespace lives in the provided YAML and is preserved, so the default
        // is merely a placeholder for the template.
        boolean creating = currentFlowYaml == null || currentFlowYaml.isBlank();
        boolean namespaceMissing = namespace == null || namespace.isBlank();
        String effectiveNamespace = namespaceMissing ? DEFAULT_NAMESPACE : namespace;
        String assumedNamespace = namespaceMissing && creating ? effectiveNamespace : null;

        ArtefactDraft draft = FlowDrafts.draft(aiServiceManager, flowService, instructions, effectiveNamespace, currentFlowYaml, context);

        return Result.drafted(draft, assumedNamespace);
    }

    /**
     * A published artefact draft.
     *
     * @param draftId the id of the published draft
     * @param kind the kind of artefact that was drafted
     * @param valid whether the generated YAML passed validation
     * @param validationError the validation constraints when invalid, else null
     * @param yaml the generated YAML
     * @param assumedNamespace the namespace the draft defaulted to when the caller provided none, else null
     */
    public record Result(String draftId, ArtefactKind kind, boolean valid, String validationError, String yaml, String assumedNamespace)
        implements
            PublishableToolResult {
        static Result drafted(final ArtefactDraft draft, final String assumedNamespace) {
            return new Result(draft.draftId(), draft.kind(), draft.valid(), draft.constraints(), draft.yaml(), assumedNamespace);
        }

        @Override
        public ArtefactDraft artefact() {
            return new ArtefactDraft(draftId, kind, yaml, valid, validationError);
        }
    }
}
