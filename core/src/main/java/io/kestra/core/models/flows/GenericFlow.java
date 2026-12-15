package io.kestra.core.models.flows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.models.HasUID;
import io.kestra.core.models.flows.quota.Quota;
import io.kestra.core.models.flows.sla.SLA;
import io.kestra.core.models.tasks.GenericTask;
import io.kestra.core.models.triggers.GenericTrigger;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.utils.ListUtils;

import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

/**
 * Represents an un-typed {@link FlowInterface} implementation for which
 * most properties are backed by a {@link Map}.
 *
 * <p>
 * This implementation should be preferred over other implementations when
 * no direct access to tasks and triggers is required.
 */
@SuperBuilder(toBuilder = true)
@Getter
@NoArgsConstructor
@JsonDeserialize
public class GenericFlow extends AbstractFlow implements HasUID {
    private String source;

    private List<SLA> sla;

    private Concurrency concurrency;

    private List<Quota> quotas;

    private List<GenericTask> tasks;

    private List<GenericTrigger> triggers;

    // Set by Git Sync only: serialized with the revision, never read from a YAML source
    @Nullable
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private RevisionGit git;

    // Set when the revision is saved: serialized with the revision, never read from a YAML source
    @Nullable
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String hash;

    @JsonIgnore
    @Builder.Default
    private Map<String, Object> additionalProperties = new HashMap<>();

    /**
     * Static helper method for constructing a {@link GenericFlow} from {@link FlowInterface}.
     *
     * @param flow The flow.
     * @return a new {@link GenericFlow}
     * @throws DeserializationException if source cannot be deserialized.
     */
    public static GenericFlow of(final FlowInterface flow) throws DeserializationException {
        return fromYaml(flow.getTenantId(), flow.sourceOrGenerateIfNull());
    }

    /**
     * Static helper method for constructing a {@link GenericFlow} from a YAML source.
     *
     * @param source The flow YAML source.
     * @return a new {@link GenericFlow}
     * @throws DeserializationException if source cannot be deserialized.
     */
    public static GenericFlow fromYaml(final String tenantId, final String source) throws DeserializationException {
        GenericFlow parsed = YamlParser.parse(source, GenericFlow.class);
        parsed.getAdditionalProperties().remove("git");
        parsed.getAdditionalProperties().remove("hash");
        return parsed.toBuilder()
            .tenantId(tenantId)
            .source(source)
            .build();
    }

    @JsonAnyGetter
    public Map<String, Object> getAdditionalProperties() {
        return this.additionalProperties;
    }

    @JsonAnySetter
    public void setAdditionalProperty(String name, Object value) {
        this.additionalProperties.put(name, value);
    }

    public List<GenericTask> getTasks() {
        return ListUtils.emptyOnNull(tasks);
    }

    public List<GenericTrigger> getTriggers() {
        return ListUtils.emptyOnNull(triggers);
    }

    @Override
    public FlowInterface toDeleted() {
        throw new UnsupportedOperationException("Can't delete a GenericFlow");
    }
}
