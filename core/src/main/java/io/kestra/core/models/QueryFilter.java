package io.kestra.core.models;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;

import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.models.dashboards.filters.*;
import io.kestra.core.utils.Enums;
import io.kestra.core.utils.RegexUtils;

import lombok.Builder;

@Builder
public record QueryFilter(
    Field field,
    Op operation,
    Object value,
    Logical logical,
    List<QueryFilter> children) {

    @JsonCreator
    public QueryFilter(
        @JsonProperty("field") Field field,
        @JsonProperty("operation") Op operation,
        @JsonProperty("value") Object value,
        @JsonProperty("logical") Logical logical,
        @JsonProperty("children") List<QueryFilter> children) {
        boolean leafShape = field != null && operation != null && logical == null && children == null;
        boolean nodeShape = logical != null && children != null && !children.isEmpty()
            && field == null && operation == null && value == null;
        if (!leafShape && !nodeShape) {
            throw new IllegalArgumentException(
                "QueryFilter must be either a leaf (field + operation) or a node (logical + non-empty children), not both or neither"
            );
        }
        this.field = field;
        this.operation = operation;
        this.value = value;
        this.logical = logical;
        this.children = children;
    }

    public boolean isLeaf() {
        return logical == null;
    }

    public boolean isNode() {
        return logical != null;
    }

    /**
     * Tells whether the given list of filters references the given {@link Field}, recursing into
     * nested AND/OR groups. Used to decide whether an implicit default (e.g. NORMAL kind on logs)
     * should be applied when the caller hasn't filtered on that field.
     */
    public static boolean hasField(List<QueryFilter> filters, Field field) {
        if (filters == null) {
            return false;
        }
        return filters.stream().anyMatch(filter -> filter.field() == field || (filter.children() != null && hasField(filter.children(), field)));
    }

    public enum Logical {
        @JsonProperty("and")
        AND("and"),
        @JsonProperty("or")
        OR("or");

        private static final Map<String, Logical> BY_VALUE = Arrays.stream(values())
            .collect(Collectors.toMap(Logical::value, Function.identity()));

        private final String value;

        Logical(String value) {
            this.value = value;
        }

        @JsonValue
        public String value() {
            return value;
        }

        @JsonCreator
        public static Logical fromString(String value) {
            return Enums.fromString(value, BY_VALUE, "logical");
        }
    }

    public enum Op {
        EQUALS,
        NOT_EQUALS,
        GREATER_THAN,
        LESS_THAN,
        GREATER_THAN_OR_EQUAL_TO,
        LESS_THAN_OR_EQUAL_TO,
        IN,
        NOT_IN,
        STARTS_WITH,
        ENDS_WITH,
        CONTAINS,
        NOT_CONTAINS,
        IS_NULL,
        IS_NOT_NULL,
        REGEX,
        PREFIX;

        @JsonCreator
        public static Op fromString(String value) {
            return Enums.getForNameIgnoreCase(value, Op.class);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Object> asValues(Object value) {
        if (value instanceof String valueStr) {
            Object[] parts = valueStr.split(",");
            return Arrays.asList(parts);
        }
        return (List<Object>) value;
    }

    public <T extends Enum<T>> AbstractFilter<T> toDashboardFilterBuilder(T field, Object value) {
        if (isNode()) {
            throw new IllegalStateException("toDashboardFilterBuilder is only supported on leaf QueryFilter instances");
        }
        return switch (this.operation) {
            case EQUALS -> EqualTo.<T> builder().field(field).value(value).build();
            case NOT_EQUALS -> NotEqualTo.<T> builder().field(field).value(value).build();
            case GREATER_THAN -> GreaterThan.<T> builder().field(field).value(value).build();
            case LESS_THAN -> LessThan.<T> builder().field(field).value(value).build();
            case GREATER_THAN_OR_EQUAL_TO -> GreaterThanOrEqualTo.<T> builder().field(field).value(value).build();
            case LESS_THAN_OR_EQUAL_TO -> LessThanOrEqualTo.<T> builder().field(field).value(value).build();
            case IN -> In.<T> builder().field(field).values(asValues(value)).build();
            case NOT_IN -> NotIn.<T> builder().field(field).values(asValues(value)).build();
            case STARTS_WITH -> StartsWith.<T> builder().field(field).value(value.toString()).build();
            case ENDS_WITH -> EndsWith.<T> builder().field(field).value(value.toString()).build();
            case CONTAINS -> Contains.<T> builder().field(field).value(value.toString()).build();
            case NOT_CONTAINS -> NotContains.<T> builder().field(field).value(value.toString()).build();
            case IS_NULL -> IsNull.<T> builder().field(field).build();
            case IS_NOT_NULL -> IsNotNull.<T> builder().field(field).build();
            case REGEX -> Regex.<T> builder().field(field).value(value.toString()).build();
            case PREFIX -> Prefix.<T> builder().field(field).value(value.toString()).build();
            default -> throw new UnsupportedOperationException("Unsupported dashboard filter operation: %s.".formatted(this.operation));
        };
    }

    public enum Field {
        @JsonProperty("q")
        QUERY("q") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("scope")
        SCOPE("scope") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("namespace")
        NAMESPACE("namespace") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN, Op.PREFIX);
            }
        },
        @JsonProperty("flowNamespace")
        FLOW_NAMESPACE("flowNamespace") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN, Op.PREFIX);
            }
        },
        @JsonProperty("targetNamespace")
        TARGET_NAMESPACE("targetNamespace") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN, Op.PREFIX);
            }
        },
        @JsonProperty("targetAssetType")
        TARGET_ASSET_TYPE("targetAssetType") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("kind")
        KIND("kind") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        // The kind of the execution a case was opened from (TEST, PLAYGROUND, or NORMAL for production), distinct from KIND, which is the case kind.
        @JsonProperty("executionKind")
        EXECUTION_KIND("executionKind") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        // Governance policy scope (INSTANCE/TENANT/NAMESPACE) — distinct from SCOPE, which is bound to FlowScope
        // in both the request binder and the repository condition mapping.
        @JsonProperty("policyScope")
        POLICY_SCOPE("policyScope") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("enforcement")
        ENFORCEMENT("enforcement") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("labels")
        LABELS("labels") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.IN, Op.NOT_IN, Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.NOT_CONTAINS, Op.IS_NOT_NULL, Op.IS_NULL);
            }
        },
        @JsonProperty("tags")
        TAGS("tags") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.IN, Op.NOT_IN, Op.PREFIX, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH);
            }
        },
        @JsonProperty("metadata")
        METADATA("metadata") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN, Op.CONTAINS);
            }
        },
        @JsonProperty("searchableData")
        SEARCHABLE_DATA("searchableData") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("assetExpiry")
        ASSET_EXPIRY("assetExpiry") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("flowId")
        FLOW_ID("flowId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN, Op.PREFIX);
            }
        },
        @JsonProperty("flowRevision")
        FLOW_REVISION("flowRevision") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("id")
        ID("id") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("assetId")
        ASSET_ID("assetId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("type")
        TYPE("type") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("action")
        ACTION("action") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.REGEX, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("created")
        CREATED("created") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("updated")
        UPDATED("updated") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("startDate")
        START_DATE("startDate") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("endDate")
        END_DATE("endDate") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("expirationDate")
        EXPIRATION_DATE("expirationDate") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("state")
        STATE("state") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("status")
        STATUS("status") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("severity")
        SEVERITY("severity") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("assignee")
        ASSIGNEE("assignee") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN, Op.IS_NULL);
            }
        },
        @JsonProperty("email")
        EMAIL("email") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("timeRange")
        TIME_RANGE("timeRange") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("parentId")
        PARENT_ID("parentId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("origin")
        ORIGIN("origin") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("sourceId")
        SOURCE_ID("sourceId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("targetId")
        TARGET_ID("targetId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("triggerExecutionId")
        TRIGGER_EXECUTION_ID("triggerExecutionId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("triggerId")
        TRIGGER_ID("triggerId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("triggerState")
        TRIGGER_STATE("triggerState") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("executionId")
        EXECUTION_ID("executionId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("taskId")
        TASK_ID("taskId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("loopRunValue")
        LOOP_RUN_VALUE("loopRunValue") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("operationId")
        OPERATION_ID("operationId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("operationOutcome")
        OPERATION_OUTCOME("operationOutcome") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("taskRunId")
        TASK_RUN_ID("taskRunId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("attemptNumber")
        ATTEMPT_NUMBER("attemptNumber") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("childFilter")
        CHILD_FILTER("childFilter") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("workerId")
        WORKER_ID("workerId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.CONTAINS, Op.STARTS_WITH, Op.ENDS_WITH, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("existingOnly")
        EXISTING_ONLY("existingOnly") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("userId")
        USER_ID("userId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("resources")
        RESOURCES("resources") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.IN);
            }
        },
        @JsonProperty("details")
        DETAILS("details") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("level")
        LEVEL("level") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.LESS_THAN_OR_EQUAL_TO, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("path")
        PATH("path") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN);
            }
        },
        @JsonProperty("parentPath")
        PARENT_PATH("parentPath") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.STARTS_WITH);
            }
        },
        @JsonProperty("version")
        VERSION("version") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("enabled")
        ENABLED("enabled") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("result")
        RESULT("result") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("trigger")
        TRIGGER("trigger") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("sync")
        SYNC("sync") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("plannedAction")
        PLANNED_ACTION("plannedAction") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("draft")
        DRAFT("draft") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("username")
        USERNAME("username") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.IN, Op.NOT_IN, Op.CONTAINS);
            }
        },
        @JsonProperty("name")
        NAME("name") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("groupList")
        GROUP("groupList") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.IN, Op.EQUALS);
            }
        },
        @JsonProperty("external_id")
        EXTERNAL_ID("external_id") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS, Op.IN, Op.NOT_IN);
            }
        },
        @JsonProperty("expired_at")
        EXPIRED_AT("expired_at") {
            @Override
            public List<Op> supportedOp() {
                return List.of();
            }
        },
        @JsonProperty("instance_owner")
        INSTANCE_OWNER("instance_owner") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("source")
        SOURCE("source") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("locked")
        LOCKED("locked") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.EQUALS);
            }
        },
        @JsonProperty("lastTriggeredDate")
        LAST_TRIGGERED_DATE("lastTriggeredDate") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("nextExecutionDate")
        NEXT_EXECUTION_DATE("nextExecutionDate") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.GREATER_THAN_OR_EQUAL_TO, Op.GREATER_THAN, Op.LESS_THAN_OR_EQUAL_TO, Op.LESS_THAN, Op.EQUALS, Op.NOT_EQUALS);
            }
        },
        @JsonProperty("artifactId")
        ARTIFACT_ID("artifactId") {
            @Override
            public List<Op> supportedOp() {
                return List.of(Op.IN, Op.NOT_IN);
            }
        };

        private static final Map<String, Field> BY_VALUE = Arrays.stream(values())
            .collect(Collectors.toMap(Field::value, Function.identity()));

        public abstract List<Op> supportedOp();

        private final String value;

        Field(String value) {
            this.value = value;
        }

        @JsonCreator
        public static Field fromString(String value) {
            return Enums.fromString(value, BY_VALUE, "field");
        }

        @JsonValue
        public String value() {
            return value;
        }
    }

    public enum Resource {
        FLOW {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.LABELS, Field.NAMESPACE, Field.QUERY, Field.SCOPE, Field.FLOW_ID);
            }
        },
        NAMESPACE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.NAMESPACE, Field.QUERY);
            }
        },
        EXECUTION {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY, Field.SCOPE, Field.FLOW_ID, Field.START_DATE, Field.END_DATE,
                    Field.STATE, Field.LABELS, Field.TRIGGER_EXECUTION_ID, Field.TRIGGER_ID, Field.CHILD_FILTER,
                    Field.NAMESPACE, Field.KIND, Field.PARENT_ID, Field.TASK_ID, Field.LOOP_RUN_VALUE,
                    Field.OPERATION_ID, Field.OPERATION_OUTCOME, Field.ID, Field.SEARCHABLE_DATA
                );
            }
        },
        LOG {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY, Field.SCOPE, Field.NAMESPACE, Field.START_DATE,
                    Field.END_DATE, Field.FLOW_ID, Field.TRIGGER_ID, Field.LEVEL, Field.EXECUTION_ID,
                    Field.TASK_ID, Field.TASK_RUN_ID, Field.ATTEMPT_NUMBER, Field.KIND
                );
            }
        },
        TASK {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.NAMESPACE, Field.QUERY, Field.END_DATE, Field.FLOW_ID, Field.START_DATE,
                    Field.STATE, Field.LABELS, Field.TRIGGER_EXECUTION_ID, Field.CHILD_FILTER
                );
            }
        },
        TEMPLATE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.NAMESPACE, Field.QUERY);
            }
        },
        TRIGGER {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY, Field.SCOPE, Field.NAMESPACE, Field.WORKER_ID, Field.FLOW_ID,
                    Field.TRIGGER_ID, Field.TRIGGER_STATE,
                    Field.SOURCE, Field.LOCKED, Field.LAST_TRIGGERED_DATE, Field.NEXT_EXECUTION_DATE,
                    Field.OPERATION_ID, Field.OPERATION_OUTCOME
                );
            }
        },
        USER {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.USERNAME, Field.GROUP, Field.NAME, Field.TYPE, Field.INSTANCE_OWNER);
            }
        },
        ROLE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.NAME);
            }
        },
        INVITATION {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.EMAIL, Field.STATUS, Field.EXPIRED_AT, Field.INSTANCE_OWNER);
            }

            @Override
            public List<Op> supportedOp(Field field) {
                // STATUS is virtual here (ACCEPTED/PENDING map to the status column, EXPIRED is
                // computed from expired_at), so it can't translate to a single-column SQL IN/NOT_IN.
                return field == Field.STATUS ? List.of(Op.EQUALS, Op.NOT_EQUALS) : super.supportedOp(field);
            }
        },
        GROUP {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.NAME);
            }
        },
        BLUEPRINT {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.TAGS);
            }
        },
        BINDING {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.NAMESPACE, Field.TYPE, Field.EXTERNAL_ID);
            }
        },
        SECURITY_INTEGRATION {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.ENABLED);
            }
        },
        SECRET_METADATA {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.NAMESPACE
                );
            }
        },
        KV_METADATA {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.NAMESPACE,
                    Field.UPDATED,
                    Field.EXPIRATION_DATE
                );
            }
        },
        NAMESPACE_FILE_METADATA {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.NAMESPACE,
                    Field.PATH,
                    Field.PARENT_PATH,
                    Field.VERSION,
                    Field.UPDATED
                );
            }
        },
        PLUGIN {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.ARTIFACT_ID
                );
            }
        },
        ASSET {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.ID,
                    Field.TYPE,
                    Field.NAMESPACE,
                    Field.METADATA,
                    Field.STATUS,
                    Field.ASSET_EXPIRY,
                    Field.UPDATED,
                    Field.LOCKED,
                    Field.PARENT_ID
                );
            }
        },
        ASSET_USAGE {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.ASSET_ID,
                    Field.NAMESPACE,
                    Field.FLOW_ID,
                    Field.FLOW_REVISION,
                    Field.EXECUTION_ID,
                    Field.TASK_ID,
                    Field.TASK_RUN_ID,
                    Field.CREATED
                );
            }
        },
        ASSET_RELATION {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.KIND,
                    Field.ASSET_ID,
                    Field.SOURCE_ID,
                    Field.TARGET_ID,
                    Field.TARGET_NAMESPACE,
                    Field.TARGET_ASSET_TYPE,
                    Field.ORIGIN,
                    Field.NAMESPACE,
                    Field.FLOW_NAMESPACE,
                    Field.FLOW_ID,
                    Field.EXECUTION_ID,
                    Field.TASK_ID,
                    Field.TASK_RUN_ID,
                    Field.CREATED,
                    Field.START_DATE,
                    Field.END_DATE
                );
            }
        },
        CREDENTIALS {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.ID,
                    Field.NAMESPACE,
                    Field.TYPE
                );
            }
        },
        PROMOTION_TARGETS {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.ID
                );
            }
        },
        AUDIT_LOG {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.NAMESPACE,
                    Field.FLOW_ID,
                    Field.EXECUTION_ID,
                    Field.ID,
                    Field.USER_ID,
                    Field.ACTION,
                    Field.RESOURCES,
                    Field.DETAILS,
                    Field.START_DATE,
                    Field.END_DATE
                );
            }
        },
        SERVICE_INSTANCE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.STATE, Field.TYPE, Field.CREATED);
            }
        },
        TENANT {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY);
            }
        },
        APP {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.TAGS, Field.NAMESPACE, Field.FLOW_ID, Field.ENABLED);
            }
        },
        WORKER_GROUP {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.ID);
            }
        },
        BANNER {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.TYPE);
            }
        },
        POLICY {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.NAMESPACE, Field.POLICY_SCOPE, Field.ENFORCEMENT);
            }
        },
        SYNC {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.DRAFT);
            }

            @Override
            public List<Op> supportedOp(Field field) {
                // A flag has no partial match nor negation
                return List.of(Op.EQUALS, Op.IN);
            }
        },
        SYNC_BRANCH {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.NAME);
            }

            @Override
            public List<Op> supportedOp(Field field) {
                return List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN, Op.STARTS_WITH, Op.ENDS_WITH, Op.CONTAINS);
            }
        },
        SYNC_HISTORY {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.RESULT, Field.TRIGGER, Field.START_DATE, Field.END_DATE);
            }
        },
        SYNC_RESOURCE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.TYPE, Field.NAMESPACE, Field.ID, Field.DRAFT, Field.SYNC, Field.PLANNED_ACTION);
            }

            @Override
            public List<Op> supportedOp(Field field) {
                return switch (field) {
                    case QUERY -> List.of(Op.EQUALS, Op.NOT_EQUALS);
                    case DRAFT -> List.of(Op.EQUALS, Op.IN);
                    default -> List.of(Op.EQUALS, Op.NOT_EQUALS, Op.IN, Op.NOT_IN);
                };
            }
        },
        CASE {
            @Override
            public List<Field> supportedField() {
                return List.of(
                    Field.QUERY,
                    Field.NAMESPACE,
                    Field.STATUS,
                    Field.SEVERITY,
                    Field.ASSIGNEE,
                    Field.KIND,
                    Field.EXECUTION_KIND,
                    Field.START_DATE,
                    Field.END_DATE,
                    Field.CREATED,
                    Field.UPDATED
                );
            }
        },
        CASE_TEMPLATE {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.QUERY, Field.NAME);
            }
        },
        CONCURRENCY_LIMIT {
            @Override
            public List<Field> supportedField() {
                return List.of(Field.NAMESPACE);
            }
        };

        public abstract List<Field> supportedField();

        /**
         * Operations {@code field} supports for this resource. Defaults to the field's own list;
         * override when a resource's backing store can't honor an op the field allows for other
         * resources (a {@code Field}'s {@code supportedOp()} is shared across every resource that
         * declares it, so widening it for one resource widens it for all of them unless overridden here).
         */
        public List<Op> supportedOp(Field field) {
            return field.supportedOp();
        }

        /**
         * Converts {@code Resource} enums to a list of {@code ResourceField},
         * including fields and their supported operations.
         *
         * @return List of {@code ResourceField} with resource names, fields, and operations.
         */

        private static FieldOp toFieldInfo(Field field) {
            List<Operation> operations = field.supportedOp().stream()
                .map(Resource::toOperation)
                .toList();
            return new FieldOp(field.name().toLowerCase(Locale.ROOT), field.value(), operations);
        }

        private static Operation toOperation(Op op) {
            return new Operation(op.name(), op.name());
        }
    }

    public record FieldOp(String name, String value, List<Operation> operations) {
    }

    public record Operation(String name, String value) {
    }

    public static void validateQueryFilters(List<QueryFilter> filters, Resource resource) {
        if (filters == null) {
            return;
        }
        List<String> errors = new ArrayList<>();
        filters.forEach(filter -> collectValidationErrors(filter, resource, errors));
        if (hasField(filters, Field.OPERATION_OUTCOME) && !hasField(filters, Field.OPERATION_ID)) {
            errors.add("Field OPERATION_OUTCOME requires field OPERATION_ID to also be present in the filters.");
        }
        if (!errors.isEmpty()) {
            throw new InvalidQueryFiltersException(errors);
        }
    }

    private static void collectValidationErrors(QueryFilter filter, Resource resource, List<String> errors) {
        if (filter.isNode()) {
            filter.children().forEach(child -> collectValidationErrors(child, resource, errors));
            return;
        }
        if (!resource.supportedOp(filter.field()).contains(filter.operation())) {
            errors.add(
                "Operation %s is not supported for field %s. Supported operations are %s".formatted(
                    filter.operation(), filter.field().name(),
                    resource.supportedOp(filter.field()).stream().map(Op::name).collect(Collectors.joining(", "))
                )
            );
        }
        if (!resource.supportedField().contains(filter.field())) {
            errors.add(
                "Field %s is not supported for resource %s. Supported fields are %s".formatted(
                    filter.field().name(), resource.name(),
                    resource.supportedField().stream().map(Field::name).collect(Collectors.joining(", "))
                )
            );
        }
        collectRegexErrors(filter, errors);
    }

    /**
     * Validates only the REGEX filters, for callers whose filters do not map to a {@link Resource}.
     *
     * @throws InvalidQueryFiltersException when a REGEX value is unsafe or not a valid regular expression.
     */
    public static void validateRegexFilters(List<QueryFilter> filters) {
        if (filters == null) {
            return;
        }
        List<String> errors = new ArrayList<>();
        filters.forEach(filter -> collectRegexErrors(filter, errors));
        if (!errors.isEmpty()) {
            throw new InvalidQueryFiltersException(errors);
        }
    }

    private static void collectRegexErrors(QueryFilter filter, List<String> errors) {
        if (filter.isNode()) {
            filter.children().forEach(child -> collectRegexErrors(child, errors));
            return;
        }
        if (filter.operation() == Op.REGEX && filter.value() instanceof String pattern) {
            if (!RegexUtils.isSafeUserRegex(pattern)) {
                errors.add(
                    "REGEX pattern for field %s is too long or prone to catastrophic backtracking".formatted(filter.field().name())
                );
            } else {
                RegexUtils.syntaxError(pattern).ifPresent(
                    error -> errors.add(
                        "REGEX pattern '%s' for field %s is not a valid regular expression: %s".formatted(pattern, filter.field().name(), error)
                    )
                );
            }
        }
    }

}
