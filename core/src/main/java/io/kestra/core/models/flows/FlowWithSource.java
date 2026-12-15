package io.kestra.core.models.flows;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
@ToString
public class FlowWithSource extends Flow {

    String source;

    // Output only: a flow written in YAML cannot claim a commit
    @Nullable
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Where this revision comes from in Git. Only in the revisions a Git Sync applied or pushed, and only in the Enterprise Edition")
    RevisionGit git;

    // Output only: computed when the revision is saved
    @Nullable
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "SHA-256 of the source of this revision, as saved. Null for revisions saved before the hash was kept")
    String hash;

    public Flow toFlow() {
        return Flow.builder()
            .tenantId(this.tenantId)
            .id(this.id)
            .namespace(this.namespace)
            .revision(this.revision)
            .description(this.description)
            .labels(this.labels)
            .inputs(this.inputs)
            .outputs(this.outputs)
            .variables(this.variables)
            .tasks(this.tasks)
            .errors(this.errors)
            ._finally(this._finally)
            .afterExecution(this.afterExecution)
            .triggers(this.triggers)
            .policyRefs(this.policyRefs)
            .disabled(this.disabled)
            .deleted(this.deleted)
            .draft(this.draft)
            .concurrency(this.concurrency)
            .quotas(this.quotas)
            .retry(this.retry)
            .sla(this.sla)
            .checks(this.checks)
            .updated(this.updated)
            .build();
    }

    @Override
    @Schema(hidden = false)
    public String getSource() {
        return this.source;
    }

    @Override
    public FlowWithSource toDeleted() {
        return this.toBuilder()
            .revision(this.revision + 1)
            .deleted(true)
            .draft(false) // switch to false to avoid resurrecting the previous revision
            .git(null)
            .hash(null)
            .build();
    }

    public static FlowWithSource of(Flow flow, String source) {
        return FlowWithSource.builder()
            .tenantId(flow.tenantId)
            .id(flow.id)
            .namespace(flow.namespace)
            .revision(flow.revision)
            .description(flow.description)
            .labels(flow.labels)
            .inputs(flow.inputs)
            .outputs(flow.outputs)
            .variables(flow.variables)
            .tasks(flow.tasks)
            .errors(flow.errors)
            ._finally(flow._finally)
            .afterExecution(flow.afterExecution)
            .triggers(flow.triggers)
            .policyRefs(flow.policyRefs)
            .disabled(flow.disabled)
            .deleted(flow.deleted)
            .draft(flow.draft)
            .source(source)
            .concurrency(flow.concurrency)
            .quotas(flow.quotas)
            .retry(flow.retry)
            .sla(flow.sla)
            .checks(flow.checks)
            .updated(flow.updated)
            .build();
    }
}
