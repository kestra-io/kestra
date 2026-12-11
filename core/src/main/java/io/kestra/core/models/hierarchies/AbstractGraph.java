package io.kestra.core.models.hierarchies;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

@ToString
@Getter
// Type ids are the class names that the type field already carries, so the serialized graph is unchanged.
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true, include = JsonTypeInfo.As.EXISTING_PROPERTY)
@JsonSubTypes(
    {
        @JsonSubTypes.Type(value = GraphCluster.class, name = "io.kestra.core.models.hierarchies.GraphCluster"),
        @JsonSubTypes.Type(value = GraphClusterAfterExecution.class, name = "io.kestra.core.models.hierarchies.GraphClusterAfterExecution"),
        @JsonSubTypes.Type(value = GraphClusterEnd.class, name = "io.kestra.core.models.hierarchies.GraphClusterEnd"),
        @JsonSubTypes.Type(value = GraphClusterFinally.class, name = "io.kestra.core.models.hierarchies.GraphClusterFinally"),
        @JsonSubTypes.Type(value = GraphClusterRoot.class, name = "io.kestra.core.models.hierarchies.GraphClusterRoot"),
        @JsonSubTypes.Type(value = GraphTask.class, name = "io.kestra.core.models.hierarchies.GraphTask"),
        @JsonSubTypes.Type(value = GraphTrigger.class, name = "io.kestra.core.models.hierarchies.GraphTrigger"),
        @JsonSubTypes.Type(value = SubflowGraphCluster.class, name = "io.kestra.core.models.hierarchies.SubflowGraphCluster"),
        @JsonSubTypes.Type(value = SubflowGraphTask.class, name = "io.kestra.core.models.hierarchies.SubflowGraphTask")
    }
)
public abstract class AbstractGraph {
    @Setter
    protected String uid;
    @JsonInclude
    protected String type;
    @Setter
    protected BranchType branchType;

    public AbstractGraph() {
        this.type = this.getClass().getName();
    }

    public AbstractGraph(String uid) {
        this.uid = uid;
        this.type = this.getClass().getName();
    }

    @JsonIgnore
    public String getLabel() {
        return this.getUid();
    }

    public void updateUidWithChildren(String uid) {
        this.uid = uid;
    }

    public void updateWithChildren(BranchType branchType) {
        this.branchType = branchType;
    }

    public AbstractGraph forExecution() {
        return this;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof AbstractGraph))
            return false;
        return o.hashCode() == this.hashCode();
    }

    public enum BranchType {
        ERROR,
        FINALLY,
        AFTER_EXECUTION
    }
}
