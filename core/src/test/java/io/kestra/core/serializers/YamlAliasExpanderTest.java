package io.kestra.core.serializers;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class YamlAliasExpanderTest {
    private static final ObjectMapper YAML = JacksonMapper.ofYaml();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(String source) throws JsonProcessingException {
        return YAML.readValue(source, Map.class);
    }

    @Test
    void shouldResolveAliasWhenAnchorIsDefined() throws JsonProcessingException {
        // Given
        String source = """
            x: &pg {url: u}
            t:
              conf: *pg
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result).containsEntry("x", Map.of("url", "u"));
        assertThat(result).containsEntry("t", Map.of("conf", Map.of("url", "u")));
    }

    @Test
    void shouldResolveScalarAliasWhenAnchorIsOnScalar() throws JsonProcessingException {
        // Given
        String source = """
            a: &v hello
            b: *v
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result).containsEntry("b", "hello");
    }

    @Test
    void shouldMergeMappingWhenMergeKeyIsUsed() throws JsonProcessingException {
        // Given
        String source = """
            base: &base
              url: u
              retries: 3
            t:
              <<: *base
              retries: 5
              extra: x
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("url", "u", "retries", 5, "extra", "x"));
        assertThat(result.get("t")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).doesNotContainKey("<<");
    }

    @Test
    void shouldMergeSequenceWithEarlierSourceWinningWhenMergeKeyIsSequence() throws JsonProcessingException {
        // Given
        String source = """
            a: &a {k: from-a, only-a: 1}
            b: &b {k: from-b, only-b: 2}
            t:
              <<: [*a, *b]
              own: 3
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("k", "from-a", "only-a", 1, "only-b", 2, "own", 3));
    }

    @Test
    void shouldReturnSameTextWhenThereIsNoAnchor() throws IOException {
        // Given
        String source = """
            id: test
            cron: "0 */5 * * *"
            other: 0 */5 * * *
            """;

        // When
        String result = YamlAliasExpander.expand(source);

        // Then
        assertThat(result).isSameAs(source);
    }

    @Test
    void shouldReturnOriginalTextWhenAnchorIsNeverAliased() throws IOException {
        // Given
        String source = """
            a: &unused {k: v}
            b: 1
            """;

        // When
        String result = YamlAliasExpander.expand(source);

        // Then
        assertThat(result).isSameAs(source);
    }

    @Test
    void shouldReturnOriginalTextWhenSyntaxIsInvalid() throws IOException {
        // Given
        String source = "a: &x [unclosed\n";

        // When
        String result = YamlAliasExpander.expand(source);

        // Then
        assertThat(result).isSameAs(source);
    }

    @Test
    void shouldFailFastWhenBillionLaughsPayload() {
        // Given
        String source = """
            a: &a ["lol","lol","lol","lol","lol","lol","lol","lol","lol"]
            b: &b [*a,*a,*a,*a,*a,*a,*a,*a,*a]
            c: &c [*b,*b,*b,*b,*b,*b,*b,*b,*b]
            d: &d [*c,*c,*c,*c,*c,*c,*c,*c,*c]
            e: &e [*d,*d,*d,*d,*d,*d,*d,*d,*d]
            f: &f [*e,*e,*e,*e,*e,*e,*e,*e,*e]
            g: &g [*f,*f,*f,*f,*f,*f,*f,*f,*f]
            h: &h [*g,*g,*g,*g,*g,*g,*g,*g,*g]
            i: &i [*h,*h,*h,*h,*h,*h,*h,*h,*h]
            """;

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageNotContaining("snakeyaml")
            .hasMessageContaining("limit"));
    }

    @Test
    void shouldFailOnNodeBudgetWhenAliasDoublingStaysUnderAliasCap() {
        // Given
        StringBuilder source = new StringBuilder("l0: &l0 [x, x]\n");
        IntStream.rangeClosed(1, 25).forEach(i -> source.append("l%d: &l%d [*l%d, *l%d]\n".formatted(i, i, i - 1, i - 1)));

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source.toString()))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nodes"));
    }

    @Test
    void shouldFailWhenSequenceAliasIsRecursive() {
        // Given
        String source = "a: &a [*a]\n";

        // When / Then
        assertThatThrownBy(() -> read(source))
            .isInstanceOf(JsonProcessingException.class)
            .hasMessageContaining("'a'")
            .hasMessageContaining("recursive");
    }

    @Test
    void shouldFailWhenMappingAliasIsRecursive() {
        // Given
        String source = "a: &a {b: *a}\n";

        // When / Then
        assertThatThrownBy(() -> read(source))
            .isInstanceOf(JsonProcessingException.class)
            .hasMessageContaining("'a'")
            .hasMessageContaining("recursive");
    }

    @Test
    void shouldFailFastWhenMergeKeysAmplifyWork() {
        // Given
        StringBuilder source = new StringBuilder("l0: &l0 {k: v}\n");
        IntStream.rangeClosed(1, 22).forEach(i -> source.append("l%d: &l%d {<<: [*l%d, *l%d]}\n".formatted(i, i, i - 1, i - 1)));

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source.toString()))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nodes"));
    }

    @Test
    void shouldFailWhenAliasesNestBeyondMaxDepth() {
        // Given
        StringBuilder source = new StringBuilder("l0: &l0 [x]\n");
        IntStream.rangeClosed(1, 45).forEach(i -> source.append("l%d: &l%d %s*l%d%s\n".formatted(i, i, "[".repeat(12), i - 1, "]".repeat(12))));

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source.toString()))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nesting depth"));
    }

    @Test
    void shouldFailWhenScalarContentIsAmplified() {
        // Given
        String big = "x".repeat(1_000_000);
        String source = """
            a: &a "%s"
            b: &b [*a, *a, *a, *a]
            c: &c [*b, *b, *b, *b]
            """.formatted(big);

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("characters"));
    }

    @Test
    void shouldNotInstantiateCustomTagWhenAnchoredDocumentUsesIt() throws JsonProcessingException {
        // Given
        String source = """
            a: &a !foo {k: v}
            b: !java.lang.ProcessBuilder [calc]
            c: *a
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("c")).isEqualTo(Map.of("k", "v"));
        assertThat(result.get("b")).isEqualTo(List.of("calc"));
    }

    @Test
    void shouldExpandEveryDocumentWhenInputHasMultipleDocuments() throws IOException {
        // Given
        String source = """
            a: &a {k: 1}
            b: *a
            ---
            c: &c [1, 2]
            d: *c
            """;

        // When
        List<Map<String, Object>> documents;
        try (MappingIterator<Map<String, Object>> it = YAML.readerFor(Map.class).readValues(source)) {
            documents = it.readAll();
        }

        // Then
        assertThat(documents).hasSize(2);
        assertThat(documents.get(0)).containsEntry("b", Map.of("k", 1));
        assertThat(documents.get(1)).containsEntry("d", List.of(1, 2));
    }

    @Test
    void shouldTreatQuotedMergeKeyAsPlainKeyWhenKeyIsQuoted() throws JsonProcessingException {
        // Given
        String source = """
            base: &base {k: v}
            t:
              "<<": *base
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("<<", Map.of("k", "v")));
    }

    @Test
    void shouldFailWhenAliasIsUndefined() {
        // Given
        String source = "a: *missing\n";

        // When / Then
        assertThatThrownBy(() -> read(source))
            .isInstanceOf(JsonProcessingException.class)
            .hasMessageContaining("missing");
    }

    @Test
    void shouldFailWhenMergeValueIsNotAMapping() {
        // Given
        String source = """
            a: &a [1, 2]
            t:
              <<: *a
            """;

        // When / Then
        assertThatThrownBy(() -> read(source))
            .isInstanceOf(JsonProcessingException.class)
            .hasMessageContaining("merge");
    }

    @Test
    void shouldKeepDuplicateExplicitKeysWhenDocumentIsExpanded() throws IOException {
        // Given
        String source = """
            base: &base {k: v}
            t:
              <<: *base
              dup: 1
              dup: 2
            """;

        // When
        String result = YamlAliasExpander.expand(source);

        // Then
        assertThat(result).contains("dup: 1").contains("dup: 2");
    }

    @Test
    void shouldKeepScalarTypesWhenDocumentIsExpanded() throws JsonProcessingException {
        // Given
        String source = """
            base: &base
              str: "123"
              num: 123
              flag: true
              text: |
                line1
                line2
            t: *base
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("str", "123", "num", 123, "flag", true, "text", "line1\nline2\n"));
    }

    @Test
    void shouldScanInLinearTimeWhenInputIsAdversarialForPrefilter() {
        // Given
        String bangs = "a: " + "!".repeat(2_000_000) + "\n";
        String dashes = "a: " + "-".repeat(1_000_000) + " ".repeat(1_000_000) + "x\n";

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(YamlAliasExpander.expand(bangs)).isSameAs(bangs);
            assertThat(YamlAliasExpander.expand(dashes)).isSameAs(dashes);
        });
    }

    @Test
    void shouldResolveAliasWhenAnchorFollowsTag() throws JsonProcessingException {
        // Given
        String source = """
            a: !!map &a {k: v}
            b: *a
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result).containsEntry("b", Map.of("k", "v"));
    }

    @Test
    void shouldIgnoreAnchorNamesInPlainAndQuotedText() throws JsonProcessingException {
        // Given
        String names = IntStream.range(0, 3).mapToObj(i -> "- item &" + i).collect(Collectors.joining("\n"));

        // When
        Map<String, Object> result = read("list:\n" + names.replace("- ", "  - ") + "\n");

        // Then
        assertThat(result.get("list")).isEqualTo(List.of("item &0", "item &1", "item &2"));
    }
}
