package io.kestra.core.utils;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.kestra.core.exceptions.InvalidSourceSearchQueryException;
import io.kestra.core.models.SourceMatch;
import io.kestra.core.models.flows.SourceSearchScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SourceSearchMatcherTest {

    private static final String SOURCE = """
        id: my-flow
        namespace: company.team
        tasks:
          - id: query
            type: io.kestra.plugin.gcp.bigquery.Query
            projectId: analytics-prod
          - id: reload
            type: io.kestra.plugin.gcp.bigquery.Query
            projectId: analytics-prod
        """;

    private static final String SCOPED_SOURCE = """
        id: my-flow
        namespace: company.team
        description: marker outside
        tasks:
          - id: t1
            type: io.kestra.plugin.core.debug.Return
            format: marker inside
        triggers:
          - id: trg
            type: io.kestra.plugin.core.trigger.Schedule
            cron: marker-trigger
        """;

    @Test
    void shouldFindEveryLiteralMatchCaseInsensitiveByDefault() {
        List<SourceMatch> matches = SourceSearchMatcher.findMatches(SOURCE, "BIGQUERY.QUERY", false, false, false);

        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).line()).isEqualTo(5);
        assertThat(matches.get(0).snippet()).contains("[mark]bigquery.Query[/mark]");
        assertThat(matches.get(1).line()).isEqualTo(8);
    }

    @Test
    void shouldNotMatchWhenCaseSensitiveAndCaseDiffers() {
        List<SourceMatch> matches = SourceSearchMatcher.findMatches(SOURCE, "BIGQUERY.QUERY", true, false, false);

        assertThat(matches).isEmpty();
    }

    @Test
    void shouldRespectWholeWordOption() {
        String text = "id: query\nid: queryable\nid: my_query\n";

        List<SourceMatch> wholeWord = SourceSearchMatcher.findMatches(text, "query", false, true, false);
        List<SourceMatch> substring = SourceSearchMatcher.findMatches(text, "query", false, false, false);

        assertThat(wholeWord).hasSize(1);
        assertThat(wholeWord.getFirst().line()).isEqualTo(1);
        assertThat(substring).hasSize(3);
    }

    @Test
    void shouldMatchAcrossLinesWhenRegexEnabled() {
        String multiline = "concurrency:\n  limit: 4\n";

        List<SourceMatch> matches = SourceSearchMatcher.findMatches(multiline, "concurrency:\\s*\\n\\s*limit:", false, false, true);

        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().line()).isEqualTo(1);
    }

    @Test
    void shouldThrowInvalidSourceSearchQueryExceptionForInvalidRegex() {
        assertThatThrownBy(() -> SourceSearchMatcher.findMatches(SOURCE, "concurrency:(\\s*limit:", false, false, true))
            .isInstanceOf(InvalidSourceSearchQueryException.class)
            .hasMessageContaining("Unclosed group");
    }

    @Test
    void shouldRejectRegexProneToCatastrophicBacktracking() {
        assertThatThrownBy(() -> SourceSearchMatcher.ensureSafeQuery("(a+)+$", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class)
            .hasMessageContaining("unsafe");
        assertThatThrownBy(() -> SourceSearchMatcher.ensureSafeQuery("(id|id)*", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
        assertThatThrownBy(() -> SourceSearchMatcher.ensureSafeQuery("a".repeat(RegexUtils.MAX_USER_REGEX_LENGTH + 1), true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
    }

    @Test
    void shouldAcceptUnsafeRegexShapesWhenSearchedAsALiteral() {
        assertThatNoException().isThrownBy(() -> SourceSearchMatcher.ensureSafeQuery("(a+)+$", false));
        assertThat(SourceSearchMatcher.findMatches("description: (a+)+$", "(a+)+$", false, false, false)).hasSize(1);
    }

    @Test
    void shouldRejectReplacementReferencingAnUndeclaredGroup() {
        Pattern pattern = SourceSearchMatcher.toPattern("(a)(b)", false, false, true);

        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "$9", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class)
            .hasMessageContaining("only 2");
        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "${missing}", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class)
            .hasMessageContaining("missing");
        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "${unclosed", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "trailing\\", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "dangling$", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
        assertThatThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(pattern, "$x", true))
            .isInstanceOf(InvalidSourceSearchQueryException.class);
    }

    @Test
    void shouldAcceptReplacementReferencingDeclaredGroups() {
        Pattern named = SourceSearchMatcher.toPattern("(?<prefix>a)(b)", false, false, true);

        assertThatNoException().isThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(named, "${prefix}-$2", true));
        assertThatNoException().isThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(named, "escaped \\$ and \\\\", true));
        assertThatNoException().isThrownBy(() -> SourceSearchMatcher.ensureValidReplacement(named, "$9 is fine as a literal", false));
    }

    @Test
    void shouldReturnEmptyListForBlankQuery() {
        assertThat(SourceSearchMatcher.findMatches(SOURCE, "", false, false, false)).isEmpty();
        assertThat(SourceSearchMatcher.findMatches(SOURCE, null, false, false, false)).isEmpty();
    }

    @Test
    void shouldExtractPlainLineText() {
        assertThat(SourceSearchMatcher.extractLine(SOURCE, 1)).isEqualTo("id: my-flow");
        assertThat(SourceSearchMatcher.extractLine(SOURCE, 999)).isEmpty();
    }

    @Test
    void shouldRestrictMatchesToTopLevelScope() {
        List<SourceMatch> all = SourceSearchMatcher.findMatches(SCOPED_SOURCE, "marker", false, false, false, SourceSearchScope.ALL);
        List<SourceMatch> tasksOnly = SourceSearchMatcher.findMatches(SCOPED_SOURCE, "marker", false, false, false, SourceSearchScope.TASKS);
        List<SourceMatch> triggersOnly = SourceSearchMatcher.findMatches(SCOPED_SOURCE, "marker", false, false, false, SourceSearchScope.TRIGGERS);
        List<SourceMatch> inputsOnly = SourceSearchMatcher.findMatches(SCOPED_SOURCE, "marker", false, false, false, SourceSearchScope.INPUTS);

        assertThat(all).hasSize(3);
        assertThat(tasksOnly).hasSize(1);
        assertThat(tasksOnly.getFirst().snippet()).contains("format: [mark]marker[/mark] inside");
        assertThat(triggersOnly).hasSize(1);
        assertThat(triggersOnly.getFirst().snippet()).contains("cron: [mark]marker[/mark]-trigger");
        assertThat(inputsOnly).isEmpty();
    }

    @Test
    void shouldFindScopedMatchWhenMatchesOutsideTheScopeExceedTheLimit() {
        String source = "id: scoped\nnamespace: company.team\ndescription: " + "needle ".repeat(501)
            + "\ntasks:\n  - id: log\n    type: io.kestra.plugin.core.log.Log\n    message: needle\n"
            + "triggers:\n  - id: needle\n";

        List<SourceMatch> tasksOnly = SourceSearchMatcher.findMatches(source, "needle", false, false, false, SourceSearchScope.TASKS);

        assertThat(tasksOnly).containsExactly(new SourceMatch(7, 13, "    message: [mark]needle[/mark]"));
    }

    @Test
    void shouldReplaceOnlyWithinScope() {
        Pattern pattern = SourceSearchMatcher.toPattern("marker", false, false, false);

        String replaced = SourceSearchMatcher.replaceWithinScope(SCOPED_SOURCE, pattern, "changed", SourceSearchScope.TASKS);

        assertThat(replaced).contains("description: marker outside");
        assertThat(replaced).contains("format: changed inside");
        assertThat(replaced).contains("cron: marker-trigger");
    }

    @ParameterizedTest
    @MethodSource("scopeKeyFormats")
    void shouldFindAndReplaceWithinQuotedOrSpacedScope(SourceSearchScope scope, String keyFormat, String lineEnding) {
        String key = scope.name().toLowerCase(Locale.ROOT);
        String source = """
            id: scoped_flow
            namespace: company.team
            inputs:
              - id: input
                defaults: marker-inputs
            tasks:
              - id: log
                message: marker-tasks
            triggers:
              - id: marker-triggers
            outputs:
              - id: marker-outputs
            """.replace(key + ":", keyFormat.formatted(key) + ":").replace("\n", lineEnding);
        int expectedLine = switch (scope) {
            case INPUTS -> 5;
            case TASKS -> 8;
            case TRIGGERS -> 10;
            default -> throw new IllegalArgumentException("Unexpected scope '%s'.".formatted(scope));
        };
        int expectedColumn = switch (scope) {
            case INPUTS -> 14;
            case TASKS -> 13;
            case TRIGGERS -> 8;
            default -> throw new IllegalArgumentException("Unexpected scope '%s'.".formatted(scope));
        };
        String expectedSnippet = SourceSearchMatcher.extractLine(source, expectedLine).replace("marker", "[mark]marker[/mark]");

        List<SourceMatch> matches = SourceSearchMatcher.findMatches(source, "marker", true, false, false, scope);
        String replaced = SourceSearchMatcher.replaceWithinScope(source, Pattern.compile("marker"), "changed", scope);

        assertThat(matches).containsExactly(new SourceMatch(expectedLine, expectedColumn, expectedSnippet));
        assertThat(replaced).isEqualTo(source.replace("marker-" + key, "changed-" + key));
    }

    static Stream<Arguments> scopeKeyFormats() {
        return Stream.of(SourceSearchScope.INPUTS, SourceSearchScope.TASKS, SourceSearchScope.TRIGGERS)
            .flatMap(
                scope -> keyFormats().flatMap(
                    format -> Stream.of("\n", "\r\n")
                        .map(lineEnding -> Arguments.of(scope, format, lineEnding))
                )
            );
    }

    @ParameterizedTest
    @MethodSource("boundaryKeyFormats")
    void shouldStopSearchAndReplacementAtQuotedOrSpacedBoundary(String keyFormat, String lineEnding) {
        String source = SCOPED_SOURCE.replace("triggers:", keyFormat.formatted("triggers") + ":").replace("\n", lineEnding);

        List<SourceMatch> matches = SourceSearchMatcher.findMatches(source, "marker", true, false, false, SourceSearchScope.TASKS);
        String replaced = SourceSearchMatcher.replaceWithinScope(source, Pattern.compile("marker"), "changed", SourceSearchScope.TASKS);

        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().line()).isEqualTo(7);
        assertThat(replaced).isEqualTo(source.replace("marker inside", "changed inside"));
    }

    static Stream<Arguments> boundaryKeyFormats() {
        return keyFormats().flatMap(format -> Stream.of("\n", "\r\n").map(lineEnding -> Arguments.of(format, lineEnding)));
    }

    private static Stream<String> keyFormats() {
        return Stream.of("%s", "'%s'", "\"%s\"", "%s ", "'%s' ", "\"%s\"\t");
    }

    @Test
    void shouldIgnoreNestedKeysAndCommentsWhenDeterminingScope() {
        String source = """
            description: |
              'tasks':
                marker-description
            tasks:
              - id: log
                message: |
                  "triggers":
                    marker-task
            # 'triggers':
            triggers:
              - id: marker-trigger
            """;

        List<SourceMatch> matches = SourceSearchMatcher.findMatches(source, "marker", true, false, false, SourceSearchScope.TASKS);
        String replaced = SourceSearchMatcher.replaceWithinScope(source, Pattern.compile("marker"), "changed", SourceSearchScope.TASKS);

        assertThat(matches).containsExactly(new SourceMatch(8, 8, "        [mark]marker[/mark]-task"));
        assertThat(replaced).isEqualTo(source.replace("marker-task", "changed-task"));
    }
}
