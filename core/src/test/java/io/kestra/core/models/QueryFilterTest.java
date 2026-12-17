package io.kestra.core.models;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.exceptions.InvalidQueryFiltersException;
import io.kestra.core.models.QueryFilter.Field;
import io.kestra.core.models.QueryFilter.Logical;
import io.kestra.core.models.QueryFilter.Op;
import io.kestra.core.models.QueryFilter.Resource;
import io.kestra.core.models.dashboards.filters.AbstractFilter;
import io.kestra.core.models.dashboards.filters.EqualTo;
import io.kestra.core.models.dashboards.filters.Prefix;
import io.kestra.core.models.dashboards.filters.StartsWith;
import io.kestra.core.serializers.JacksonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class QueryFilterTest {

    @ParameterizedTest
    @MethodSource("validOperationFilters")
    void shouldValidateWhenOperationIsAllowedForField(QueryFilter filter, Resource resource) {
        assertDoesNotThrow(() -> QueryFilter.validateQueryFilters(List.of(filter), resource));
    }

    @ParameterizedTest
    @MethodSource("invalidOperationFilters")
    void shouldThrowExceptionWhenOperationIsNotAllowedForField(QueryFilter filter, Resource resource) {
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), resource)
        );
        assertThat(e.getMessage()).contains("Operation");
    }

    @Test
    void shouldThrowExceptionWhenFieldIsNotSupportedForResource() {
        QueryFilter filter = QueryFilter.builder().field(Field.LOCKED).operation(Op.EQUALS).value(true).build();
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), Resource.FLOW)
        );
        assertThat(e.getMessage()).contains("LOCKED", "FLOW");
    }

    @Test
    void shouldThrowExceptionWhenOperationOutcomeIsFilteredWithoutOperationId() {
        QueryFilter filter = QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value("FAILED").build();
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), Resource.EXECUTION)
        );
        assertThat(e.getMessage()).contains("OPERATION_OUTCOME", "OPERATION_ID");
    }

    @Test
    void shouldNotThrowWhenOperationOutcomeIsFilteredWithOperationId() {
        List<QueryFilter> filters = List.of(
            QueryFilter.builder().field(Field.OPERATION_ID).operation(Op.EQUALS).value("op-1").build(),
            QueryFilter.builder().field(Field.OPERATION_OUTCOME).operation(Op.EQUALS).value("FAILED").build()
        );
        assertDoesNotThrow(() -> QueryFilter.validateQueryFilters(filters, Resource.EXECUTION));
    }

    @Test
    void shouldThrowExceptionWhenFieldIsNotSupportedForPromotionTargets() {
        QueryFilter filter = QueryFilter.builder().field(Field.NAMESPACE).operation(Op.EQUALS).value("io.kestra").build();
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), Resource.PROMOTION_TARGETS)
        );
        assertThat(e.getMessage()).contains("NAMESPACE", "PROMOTION_TARGETS");
    }

    @Test
    void shouldSupportPrefixOpsOnFlowNamespaceAndParentIdOnAsset() {
        assertThat(QueryFilter.Field.FLOW_NAMESPACE.supportedOp()).contains(QueryFilter.Op.STARTS_WITH, QueryFilter.Op.PREFIX);
        assertThat(QueryFilter.Resource.ASSET.supportedField()).contains(QueryFilter.Field.PARENT_ID);
    }

    static Stream<Arguments> validOperationFilters() {
        return Stream.of(
            buildQueryFiltersForOperations(
                Field.QUERY, Resource.FLOW,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.SCOPE, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.FLOW,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.LABELS, Resource.FLOW,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.CONTAINS,
                    Op.NOT_CONTAINS,
                    Op.IS_NULL,
                    Op.IS_NOT_NULL
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.START_DATE, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.END_DATE, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.STATE, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.TRIGGER_EXECUTION_ID, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TRIGGER_ID, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TRIGGER_ID, Resource.LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_ID, Resource.LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.KIND, Resource.LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.CHILD_FILTER, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.OPERATION_ID, Resource.EXECUTION,
                Set.of(
                    Op.EQUALS
                )
            ),

            // OPERATION_OUTCOME is intentionally not exercised here: a standalone OPERATION_OUTCOME
            // filter always fails validation (it requires a sibling OPERATION_ID leaf), so it cannot
            // be tested through this single-field harness — see shouldNotThrowWhenOperationOutcomeIsFilteredWithOperationId.

            buildQueryFiltersForOperations(
                Field.WORKER_ID, Resource.TRIGGER,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.NAMESPACE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.LEVEL, Resource.LOG,
                Set.of(
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.CREATED, Resource.ASSET_USAGE,
                Set.of(
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN,
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.UPDATED, Resource.KV_METADATA,
                Set.of(
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN,
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXPIRATION_DATE, Resource.KV_METADATA,
                Set.of(
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN,
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.ASSET,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.CREDENTIALS,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.ASSET_ID, Resource.ASSET_USAGE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.ASSET,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.LOCKED, Resource.ASSET,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.CREDENTIALS,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PROMOTION_TARGETS,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.PROMOTION_TARGETS,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PLUGIN,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.ARTIFACT_ID, Resource.PLUGIN,
                Set.of(
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.WORKER_GROUP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.WORKER_GROUP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.BANNER,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.SERVICE_INSTANCE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.BANNER,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.INSTANCE_OWNER, Resource.USER,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.CREATED, Resource.SERVICE_INSTANCE,
                Set.of(
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN,
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.USER,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.USERNAME, Resource.USER,
                Set.of(
                    Op.EQUALS, Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.GROUP, Resource.USER,
                Set.of(
                    Op.EQUALS,
                    Op.IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.USER,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.EMAIL, Resource.INVITATION,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                // STATUS is virtual for Invitation (ACCEPTED/PENDING map to the status column,
                // EXPIRED is computed from expired_at), so unlike Case it can't support IN/NOT_IN
                // even though Field.STATUS.supportedOp() offers it globally — see Resource.supportedOp().
                Field.STATUS, Resource.INVITATION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.SEVERITY, Resource.CASE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.ASSIGNEE, Resource.CASE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_KIND, Resource.CASE,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.EFFECT, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.RESOURCES, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.EQUALS,
                    Op.IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.ENABLED, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXPIRED_AT, Resource.INVITATION,
                Set.of()
            ),

            buildQueryFiltersForOperations(
                Field.INSTANCE_OWNER, Resource.INVITATION,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.ENABLED, Resource.SECURITY_INTEGRATION,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.ROLE,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.GROUP,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.BINDING,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )

            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.BINDING,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXTERNAL_ID, Resource.BINDING,
                Set.of(
                    Op.EQUALS,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.TAGS, Resource.APP,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.APP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.APP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.APP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ENABLED, Resource.APP,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.BLUEPRINT,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TAGS, Resource.BLUEPRINT,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.TENANT,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.CONTAINS,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.IN,
                    Op.NOT_IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.USER_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.RESOURCES, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.DETAILS, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.START_DATE, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.END_DATE, Resource.AUDIT_LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            )
        ).flatMap(s -> s);
    }

    @Test
    void shouldBuildLeafWhenFieldAndOperationProvided() {
        assertDoesNotThrow(
            () -> QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value("RUNNING").build()
        );
    }

    @Test
    void shouldBuildNodeWhenLogicalAndChildrenProvided() {
        QueryFilter leaf = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value("X").build();
        assertDoesNotThrow(
            () -> QueryFilter.builder().logical(Logical.OR).children(List.of(leaf)).build()
        );
    }

    @Test
    void shouldThrowExceptionWhenMixingLeafAndNodeShape() {
        QueryFilter leaf = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value("X").build();
        assertThrows(
            IllegalArgumentException.class, () -> QueryFilter.builder()
                .field(Field.STATE)
                .operation(Op.EQUALS)
                .logical(Logical.OR)
                .children(List.of(leaf))
                .build()
        );
    }

    @Test
    void shouldThrowExceptionWhenNodeHasEmptyChildren() {
        assertThrows(
            IllegalArgumentException.class, () -> QueryFilter.builder().logical(Logical.OR).children(List.of()).build()
        );
    }

    @Test
    void shouldThrowExceptionWhenLeafMissingOperation() {
        assertThrows(
            IllegalArgumentException.class, () -> QueryFilter.builder().field(Field.STATE).build()
        );
    }

    @Test
    void shouldValidateRecursivelyWhenNodeHasChildren() {
        QueryFilter invalidLeaf = QueryFilter.builder()
            .field(Field.START_DATE)
            .operation(Op.IN)
            .build();
        QueryFilter node = QueryFilter.builder()
            .logical(Logical.OR)
            .children(List.of(invalidLeaf))
            .build();
        assertThrows(
            InvalidQueryFiltersException.class, () -> QueryFilter.validateQueryFilters(List.of(node), Resource.EXECUTION)
        );
    }

    @Test
    void shouldThrowExceptionWhenRegexIsCatastrophic() {
        // Given a REGEX filter prone to catastrophic backtracking
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.REGEX)
            .value("(a+)+")
            .build();

        // When / Then — it must be rejected before reaching any repository backend
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), Resource.EXECUTION)
        );
        assertThat(e.getMessage()).contains("catastrophic backtracking");
    }

    @ParameterizedTest
    @MethodSource("invalidSyntaxRegex")
    void shouldThrowExceptionWhenRegexSyntaxIsInvalid(String pattern) {
        // Given a REGEX filter that is not a syntactically valid regular expression
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.REGEX)
            .value(pattern)
            .build();

        // When / Then — it must be rejected before reaching any repository backend
        InvalidQueryFiltersException e = assertThrows(
            InvalidQueryFiltersException.class,
            () -> QueryFilter.validateQueryFilters(List.of(filter), Resource.EXECUTION)
        );
        assertThat(e.getMessage()).contains("is not a valid regular expression");
        assertThat(e.getMessage()).contains(pattern);
        assertThat(e.getMessage()).doesNotContain("catastrophic backtracking");
    }

    static Stream<Arguments> invalidSyntaxRegex() {
        return Stream.of(
            Arguments.of("[a-"),
            Arguments.of("*abc")
        );
    }

    @Test
    void shouldNotThrowExceptionWhenRegexIsSafe() {
        // Given a safe REGEX filter
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.REGEX)
            .value("io\\.kestra\\..*")
            .build();

        // When / Then
        assertDoesNotThrow(() -> QueryFilter.validateQueryFilters(List.of(filter), Resource.EXECUTION));
    }

    @Test
    void shouldReturnPrefixFilterWhenOperationIsPrefix() {
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.PREFIX)
            .value("io.kestra.tests")
            .build();

        enum TestField {
            NAMESPACE
        }
        AbstractFilter<TestField> result = filter.toDashboardFilterBuilder(TestField.NAMESPACE, filter.value());

        assertThat(result).isInstanceOf(Prefix.class);
        Prefix<TestField> prefix = (Prefix<TestField>) result;
        assertThat(prefix.getValue()).isEqualTo("io.kestra.tests");
        assertThat(prefix.getField()).isEqualTo(TestField.NAMESPACE);
    }

    @Test
    void shouldReturnEqualToFilterWhenOperationIsEquals() {
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.EQUALS)
            .value("io.kestra.tests")
            .build();

        enum TestField {
            NAMESPACE
        }
        AbstractFilter<TestField> result = filter.toDashboardFilterBuilder(TestField.NAMESPACE, filter.value());

        assertThat(result).isInstanceOf(EqualTo.class);
    }

    @Test
    void shouldReturnStartsWithFilterWhenOperationIsStartsWith() {
        QueryFilter filter = QueryFilter.builder()
            .field(Field.NAMESPACE)
            .operation(Op.STARTS_WITH)
            .value("io.kestra")
            .build();

        enum TestField {
            NAMESPACE
        }
        AbstractFilter<TestField> result = filter.toDashboardFilterBuilder(TestField.NAMESPACE, filter.value());

        assertThat(result).isInstanceOf(StartsWith.class);
    }

    static Stream<Arguments> invalidOperationFilters() {
        return Stream.of(
            buildQueryFiltersForOperations(
                Field.QUERY, Resource.FLOW,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.SCOPE, Resource.EXECUTION,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.FLOW,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.LABELS, Resource.FLOW,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.EXECUTION,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.START_DATE, Resource.EXECUTION,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.END_DATE, Resource.EXECUTION,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.STATE, Resource.EXECUTION,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.TRIGGER_EXECUTION_ID, Resource.EXECUTION,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.TRIGGER_ID, Resource.LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_ID, Resource.LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.KIND, Resource.LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.CHILD_FILTER, Resource.EXECUTION,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.OPERATION_ID, Resource.EXECUTION,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.OPERATION_OUTCOME, Resource.EXECUTION,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.WORKER_ID, Resource.TRIGGER,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.NAMESPACE,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.LEVEL, Resource.LOG,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.CREATED, Resource.ASSET_USAGE,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.UPDATED, Resource.KV_METADATA,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXPIRATION_DATE, Resource.KV_METADATA,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.ASSET,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.CREDENTIALS,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.ASSET_ID, Resource.ASSET_USAGE,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.ASSET,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.LOCKED, Resource.ASSET,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.CREDENTIALS,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PROMOTION_TARGETS,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.PROMOTION_TARGETS,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PLUGIN,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.USER,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.USERNAME, Resource.USER,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.PREFIX,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.GROUP, Resource.USER,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.CONTAINS,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.PREFIX,
                    Op.NOT_EQUALS
                )
            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.USER,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.ROLE,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.CONTAINS,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.PREFIX,
                    Op.NOT_EQUALS,
                    Op.IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.EMAIL, Resource.INVITATION,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.STATUS, Resource.INVITATION,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.SEVERITY, Resource.CASE,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ASSIGNEE, Resource.CASE,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_KIND, Resource.CASE,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EFFECT, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.RESOURCES, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ENABLED, Resource.PLATFORM_MCP_TOOL,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXPIRED_AT, Resource.INVITATION,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.INSTANCE_OWNER, Resource.INVITATION,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ENABLED, Resource.SECURITY_INTEGRATION,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAME, Resource.GROUP,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.CONTAINS,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.REGEX,
                    Op.PREFIX,
                    Op.NOT_EQUALS,
                    Op.IN
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.BINDING,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )

            ),

            buildQueryFiltersForOperations(
                Field.TYPE, Resource.BINDING,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXTERNAL_ID, Resource.BINDING,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.TENANT,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.TAGS, Resource.APP,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.APP,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.APP,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.APP,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.BLUEPRINT,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.TAGS, Resource.BLUEPRINT,
                Set.of(
                    Op.EQUALS,
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX
                )
            ),

            buildQueryFiltersForOperations(
                Field.QUERY, Resource.AUDIT_LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.NAMESPACE, Resource.AUDIT_LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.FLOW_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.EXECUTION_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.PREFIX,
                    Op.LESS_THAN,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.GREATER_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO
                )
            ),

            buildQueryFiltersForOperations(
                Field.USER_ID, Resource.AUDIT_LOG,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.RESOURCES, Resource.AUDIT_LOG,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.DETAILS, Resource.AUDIT_LOG,
                Set.of(
                    Op.NOT_EQUALS,
                    Op.GREATER_THAN,
                    Op.LESS_THAN,
                    Op.GREATER_THAN_OR_EQUAL_TO,
                    Op.LESS_THAN_OR_EQUAL_TO,
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.START_DATE, Resource.AUDIT_LOG,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            ),

            buildQueryFiltersForOperations(
                Field.END_DATE, Resource.AUDIT_LOG,
                Set.of(
                    Op.IN,
                    Op.NOT_IN,
                    Op.STARTS_WITH,
                    Op.ENDS_WITH,
                    Op.CONTAINS,
                    Op.REGEX,
                    Op.PREFIX
                )
            )
        ).flatMap(s -> s);
    }

    // The @JsonProperty added on each Field/Logical constant aligns the generated OpenAPI schema
    // with the @JsonValue wire form; these guard that the actual Jackson wire form is still driven
    // by @JsonValue/@JsonCreator (i.e. the enum wire values), not the constant names.
    @Test
    void shouldSerializeFieldUsingItsWireValue() throws Exception {
        // Given
        ObjectMapper mapper = JacksonMapper.ofJson();
        QueryFilter filter = QueryFilter.builder()
            .field(Field.TIME_RANGE)
            .operation(Op.EQUALS)
            .value("PT24H")
            .build();

        // When
        String json = mapper.writeValueAsString(filter);

        // Then
        assertThat(json).contains("\"field\":\"timeRange\"");
        assertThat(json).doesNotContain("TIME_RANGE");
    }

    @Test
    void shouldDeserializeFieldFromItsWireValue() throws Exception {
        // Given
        ObjectMapper mapper = JacksonMapper.ofJson();

        // When
        QueryFilter filter = mapper.readValue(
            "{\"field\":\"flowId\",\"operation\":\"EQUALS\",\"value\":\"my-flow\"}",
            QueryFilter.class
        );

        // Then
        assertThat(filter.field()).isEqualTo(Field.FLOW_ID);
    }

    @Test
    void shouldDeclareJsonPropertyMatchingWireValueForEveryField() throws Exception {
        for (Field field : Field.values()) {
            JsonProperty annotation = Field.class.getField(field.name()).getAnnotation(JsonProperty.class);

            assertThat(annotation)
                .as("Field.%s must carry @JsonProperty so that the OpenAPI enum lists its wire value", field.name())
                .isNotNull();
            assertThat(annotation.value()).isEqualTo(field.value());
            assertThat(Field.fromString(annotation.value())).isEqualTo(field);
        }
    }

    @Test
    void shouldRoundTripLogicalNodeUsingWireValues() throws Exception {
        // Given
        ObjectMapper mapper = JacksonMapper.ofJson();
        QueryFilter leaf = QueryFilter.builder().field(Field.STATE).operation(Op.EQUALS).value("RUNNING").build();
        QueryFilter node = QueryFilter.builder().logical(Logical.OR).children(List.of(leaf)).build();

        // When
        String json = mapper.writeValueAsString(node);
        QueryFilter roundTripped = mapper.readValue(json, QueryFilter.class);

        // Then
        assertThat(json).contains("\"logical\":\"or\"");
        assertThat(roundTripped.logical()).isEqualTo(Logical.OR);
        assertThat(roundTripped.children().getFirst().field()).isEqualTo(Field.STATE);
    }

    private static Stream<Arguments> buildQueryFiltersForOperations(Field field, Resource resource, Set<Op> operations) {
        return operations.stream().map(operation -> Arguments.of(QueryFilter.builder().field(field).operation(operation).build(), resource));
    }

}
