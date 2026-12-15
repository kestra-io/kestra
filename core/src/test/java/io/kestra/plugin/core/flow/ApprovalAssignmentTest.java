package io.kestra.plugin.core.flow;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class ApprovalAssignmentTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldRenderAnExpressionReturningAListToEveryItem() throws Exception {
        Approval.Assignment assignment = parse("""
            users: "{{ inputs.users }}"
            groups: "{{ inputs.groups }}"
            """);

        Approval.Assignees rendered = assignment.render(runContext(Map.of("users", List.of("a@example.com", "b@example.com"), "groups", List.of("ops"))));

        assertThat(rendered).isEqualTo(new Approval.Assignees(List.of("a@example.com", "b@example.com"), List.of("ops")));
    }

    @Test
    void shouldRenderEachItemAndDropTheOnesRenderingToABlankValue() throws Exception {
        Approval.Assignment assignment = parse("""
            users: ["{{ inputs.user }}@example.com", "{{ inputs.empty }}", " "]
            groups: [2024]
            """);

        Approval.Assignees rendered = assignment.render(runContext(Map.of("user", "a", "empty", "")));

        assertThat(rendered).isEqualTo(new Approval.Assignees(List.of("a@example.com"), List.of("2024")));
    }

    @Test
    void shouldLeaveOutTheListsAndItemsThatAreExpressionsWhenReadLiterally() throws Exception {
        Approval.Assignment assignment = parse("""
            users: "{{ inputs.users }}"
            groups: [ops, "{{ inputs.group }}"]
            """);

        assertThat(assignment.literal()).isEqualTo(new Approval.Assignees(List.of(), List.of("ops")));
    }

    @Test
    void shouldHaveNoAssigneesOnlyWhenBothListsAreUnsetOrLiterallyEmpty() throws Exception {
        assertThat(parse("users: []").hasAssignees()).isFalse();
        assertThat(parse("groups: []").hasAssignees()).isFalse();
        assertThat(parse("users: \"{{ inputs.users }}\"").hasAssignees()).isTrue();
        assertThat(parse("groups: [ops]").hasAssignees()).isTrue();
    }

    private static Approval.Assignment parse(String yaml) throws JsonProcessingException {
        return JacksonMapper.ofYaml().readValue(yaml, Approval.Assignment.class);
    }

    private RunContext runContext(Map<String, Object> inputs) {
        return runContextFactory.of(Map.of("inputs", inputs));
    }
}
