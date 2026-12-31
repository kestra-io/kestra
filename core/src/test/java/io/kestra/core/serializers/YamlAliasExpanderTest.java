package io.kestra.core.serializers;

import java.io.ByteArrayInputStream;
import java.io.CharArrayWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class YamlAliasExpanderTest {
    private static final int LARGE_LIST_SIZE = 110_000;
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
        String result = expandedText(source);

        // Then
        assertThat(result).isEqualTo(source);
    }

    @Test
    void shouldReturnOriginalTextWhenAnchorIsNeverAliased() throws IOException {
        // Given
        String source = """
            a: &unused {k: v}
            b: 1
            """;

        // When
        String result = expandedText(source);

        // Then
        assertThat(result).isEqualTo(source);
    }

    @Test
    void shouldReportProblemPositionWhenAnchoredSyntaxIsInvalid() {
        // Given
        String source = "a: &x [unclosed\n";

        // When
        JsonProcessingException failure = catchThrowableOfType(JsonProcessingException.class, () -> read(source));

        // Then
        assertThat(failure).hasMessageContaining("Invalid YAML");
        assertThat(failure.getLocation().getLineNr()).isEqualTo(2);
        assertThat(failure.getLocation().getColumnNr()).isEqualTo(1);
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
            .hasMessageContaining("nodes"));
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
    void shouldFailFastWhenAnchoredContentNestsBeyondMaxDepthBeforeExpansion() {
        // Given
        String source = "a: &x 1\nb: " + "[".repeat(YamlAliasExpander.MAX_DEPTH * 2_000) + "\n";

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nesting depth of %d".formatted(YamlAliasExpander.MAX_DEPTH)));
    }

    @Test
    void shouldReportAliasedContentNestedBeyondMaxDepthWithoutParserDetails() {
        // Given
        String source = "a: &x 1\nb: *x\nc: " + "[".repeat(YamlAliasExpander.MAX_DEPTH + 1) + "]".repeat(YamlAliasExpander.MAX_DEPTH + 1) + "\n";

        // When / Then
        assertThatThrownBy(() -> read(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nesting depth of %d".formatted(YamlAliasExpander.MAX_DEPTH))
            .hasMessageNotContaining("cannot be expanded");
    }

    @Test
    void shouldReportInvalidYamlWhenAnchoredContentHasControlCharacter() {
        // Given
        String source = "a: &x 1\nb: *x\nc: \"\u0001\"\n";

        // When
        Throwable failure = catchThrowable(() -> read(source));

        // Then
        assertThat(failure)
            .isInstanceOf(JsonProcessingException.class)
            .isNotInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("Invalid YAML");
    }

    @Test
    void shouldFailWhenExpandedTextExceedsMaxSize() {
        // Given
        int depth = 440;
        StringBuilder source = new StringBuilder();
        for (int level = 0; level < depth; level++) {
            source.append("  ".repeat(level)).append("n:\n");
        }
        String indent = "  ".repeat(depth);
        source.append(indent).append("l0: &l0\n");
        source.append(indent).append("  a: 1\n").append(indent).append("  b: 2\n").append(indent).append("  c: 3\n");
        for (int level = 1; level <= 4; level++) {
            source.append(indent).append("l%d: &l%d\n".formatted(level, level));
            for (int item = 0; item < 8; item++) {
                source.append(indent).append("  - *l%d\n".formatted(level - 1));
            }
        }

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source.toString()))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("characters of YAML text"));
    }

    @Test
    void shouldReadFirstDocumentWhenLaterDocumentIsInvalidAndAnchorsAreUsed() throws JsonProcessingException {
        // Given
        String source = """
            a: &a {k: v}
            b: *a
            ---
            c: [unclosed
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result).containsEntry("b", Map.of("k", "v"));
    }

    @Test
    void shouldReportSourceLineWhenLaterDocumentIsInvalidAndAnchorsAreUsed() {
        // Given
        String anchored = """
            a: &a {k: v}
            b: *a
            ---
            c: [unclosed
            d: 1
            """;
        String plain = anchored.replace("&a ", "").replace("*a", "{k: v}");

        // When
        JsonProcessingException anchoredFailure = catchThrowableOfType(JsonProcessingException.class, () -> readAll(anchored));
        JsonProcessingException plainFailure = catchThrowableOfType(JsonProcessingException.class, () -> readAll(plain));

        // Then
        assertThat(plainFailure.getLocation().getLineNr()).isGreaterThan(3);
        assertThat(anchoredFailure.getLocation().getLineNr()).isEqualTo(plainFailure.getLocation().getLineNr());
        assertThat(anchoredFailure.getLocation().getColumnNr()).isEqualTo(plainFailure.getLocation().getColumnNr());
    }

    @Test
    void shouldFailWhenDocumentUsingAliasesHasTooManyNodes() {
        // Given
        String source = "base: &base {k: v}\ncopy: *base\nitems:\n" + "  - 1\n".repeat(YamlAliasExpander.MAX_ANCHORED_DOCUMENT_NODES);

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatThrownBy(() -> read(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("nodes"));
    }

    @Test
    void shouldResolveAliasWhenFlowValueFollowsColonWithoutSpace() throws JsonProcessingException {
        // When
        Map<String, Object> result = read("{\"x\":&n prod, \"y\":*n}\n");

        // Then
        assertThat(result).containsEntry("y", "prod");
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
    void shouldReadTaggedNodesAsPlainDataWhenAnchoredDocumentUsesTags() throws JsonProcessingException {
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
        String result = expandedText(source);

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
    void shouldCloseSourceStreamWhenAnchoredDocumentIsRead() throws IOException {
        // Given
        AtomicBoolean closed = new AtomicBoolean();
        InputStream stream = new ByteArrayInputStream("a: &a {k: v}\nb: *a\n".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };

        // When
        Map<?, ?> result = YAML.readValue(stream, Map.class);

        // Then
        assertThat(result.get("b")).isEqualTo(Map.of("k", "v"));
        assertThat(closed).isTrue();
    }

    @Test
    void shouldScanInLinearTimeWhenInputIsAdversarialForPrefilter() {
        // Given
        String bangs = "a: " + "!".repeat(2_000_000) + "\n";
        String dashes = "a: " + "-".repeat(1_000_000) + " ".repeat(1_000_000) + "x\n";

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(expandedText(bangs)).isEqualTo(bangs);
            assertThat(expandedText(dashes)).isEqualTo(dashes);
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
        String source = """
            list:
              - item &0
              - "&1"
              - '*2'
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("list")).isEqualTo(List.of("item &0", "&1", "*2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"- **note**", "SELECT a, *count FROM t", "- &bullet text"})
    void shouldReturnSameTextWhenLargeDocumentOnlyLooksLikeItUsesAnchors(String line) throws IOException {
        // Given
        String source = largeList() + "description: |\n  " + line + "\n";

        // When
        String result = expandedText(source);

        // Then
        assertThat(result).isEqualTo(source);
        assertThat((List<?>) read(source).get("items")).hasSize(LARGE_LIST_SIZE);
    }

    @Test
    void shouldExpandAliasWhenLargeDocumentUsesFewAliases() throws JsonProcessingException {
        // Given
        String source = largeList() + "base: &base {k: v}\ncopy: *base\n";

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("copy")).isEqualTo(Map.of("k", "v"));
        assertThat((List<?>) result.get("items")).hasSize(LARGE_LIST_SIZE);
    }

    @Test
    void shouldReportSourceLocationWhenAnchoredDocumentHasInvalidValue() {
        // Given
        String source = """
            # shared settings
            # reused below

            defaults: &defaults
              timeout: 10
            copy: *defaults
            retries: many
            """;

        // When / Then
        assertThatThrownBy(() -> YAML.readValue(source, Retries.class))
            .isInstanceOfSatisfying(JsonProcessingException.class, e -> {
                assertThat(e.getLocation().getLineNr()).isEqualTo(7);
                assertThat(e.getLocation().getColumnNr()).isEqualTo(10);
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"x: 1\na: *missing\n", "a: &a [1]\nt:\n  <<: *a\n", "x: 1\na: &a [*a]\n"})
    void shouldReportSourceLocationWhenAliasOrMergeCannotBeResolved(String source) {
        // When
        JsonProcessingException failure = catchThrowableOfType(JsonProcessingException.class, () -> read(source));

        // Then
        assertThat(failure.getLocation()).isNotNull();
        assertThat(failure.getLocation().getLineNr()).isEqualTo((int) source.lines().count());
        assertThat(failure.getOriginalMessage()).doesNotContain("at line");
    }

    @Test
    void shouldKeepOnlyOwnKeyWhenMergedKeyDiffersOnlyByQuoting() throws IOException {
        // Given
        String source = """
            base: &base {'1': merged}
            t:
              <<: *base
              1: own
            """;

        // When
        String result = expandedText(source);

        // Then
        assertThat(result).contains("own");
        assertThat(result.lines().filter(line -> line.contains("merged"))).hasSize(1);
    }

    @Test
    void shouldKeepDuplicateKeysWhenSingleMergeSourceRepeatsKey() throws IOException {
        // Given
        String source = """
            a: &a 1
            b: *a
            t:
              <<: {k: 1, k: 2}
              own: 3
            """;

        // When
        String result = expandedText(source);

        // Then
        assertThat(result).contains("k: 1").contains("k: 2");
    }

    @Test
    void shouldResolveAliasesWhenManyMappingsReuseSameDefaults() throws JsonProcessingException {
        // Given
        StringBuilder source = new StringBuilder("defaults: &defaults {retries: 3}\n");
        IntStream.range(0, 120).forEach(i -> source.append("t%d: {<<: *defaults, id: t%d}\n".formatted(i, i)));

        // When
        Map<String, Object> result = read(source.toString());

        // Then
        assertThat(result.get("t119")).isEqualTo(Map.of("retries", 3, "id", "t119"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"t:\n  <<: {a: 1}\n  b: 2\n", "t: {<<: {a: 1}, b: 2}\n", "t:\n  <<: [{a: 1}, {b: 2}]\n"})
    void shouldMergeMappingWhenMergeKeyIsUsedWithoutAlias(String source) throws JsonProcessingException {
        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("a", 1, "b", 2));
    }

    @Test
    void shouldFailWhenMappingHasSeveralMergeKeys() {
        // Given
        String source = """
            a: &a {k: 1}
            b: &b {k: 2}
            t:
              <<: *a
              <<: *b
            """;

        // When
        JsonProcessingException failure = catchThrowableOfType(JsonProcessingException.class, () -> read(source));

        // Then
        assertThat(failure).hasMessageContaining("merge key");
        assertThat(failure.getLocation().getLineNr()).isEqualTo(5);
    }

    @Test
    void shouldFailWhenStreamExceedsMaxSizeAndFirstDocumentUsesAliases() {
        // Given
        String source = "a: &a {k: v}\nb: *a\n---\nc: " + "x".repeat(YamlAliasExpander.MAX_CODE_POINTS) + "\n";

        // When / Then
        assertThatThrownBy(() -> YAML.readValue(new StringReader(source), Map.class))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("anchor");
    }

    @Test
    void shouldFailWhenSingleAnchoredDocumentExceedsMaxSize() {
        // Given
        String source = "a: &a {k: v}\nb: *a\nc: " + "x".repeat(YamlAliasExpander.MAX_CODE_POINTS) + "\n";

        // When / Then
        assertThatThrownBy(() -> YAML.readValue(new StringReader(source), Map.class))
            .isInstanceOf(StreamConstraintsException.class);
    }

    @Test
    void shouldKeepExplicitTagWhenQuotedScalarIsReEmitted() throws JsonProcessingException {
        // Given
        String source = """
            a: &a 1
            b: *a
            n: !!int "12"
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("n")).isEqualTo(12);
    }

    @Test
    void shouldKeepMergedKeysAtMergeKeyPositionWhenMergeKeyIsBetweenOwnKeys() throws JsonProcessingException {
        // Given
        String source = """
            base: &base {a: 1, b: 2}
            t: {id: x, <<: *base, type: y}
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        @SuppressWarnings("unchecked")
        Map<String, Object> merged = (Map<String, Object>) result.get("t");
        assertThat(merged.keySet()).containsExactly("id", "a", "b", "type");
    }

    @Test
    void shouldLetOwnKeyWinWhenOwnKeyFollowsMergeKey() throws JsonProcessingException {
        // Given
        String source = """
            base: &base {a: 1, b: 2}
            t: {<<: *base, a: 3}
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        @SuppressWarnings("unchecked")
        Map<String, Object> merged = (Map<String, Object>) result.get("t");
        assertThat(merged).containsExactly(Map.entry("b", 2), Map.entry("a", 3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{k: , j: 1}", "{k: ~, j: 1}", "{k: null, j: 1}", "{k, j: 1}"})
    void shouldKeepNullWhenAliasedFlowMappingHasNullValue(String mapping) throws JsonProcessingException {
        // Given
        String source = "a: &a " + mapping + "\nb: *a\n";

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("b")).isEqualTo(result.get("a"));
        assertThat((Map<String, Object>) result.get("b")).containsEntry("k", null).containsEntry("j", 1);
    }

    @Test
    void shouldKeepNullWhenAliasedFlowSequenceHasEmptyValue() throws JsonProcessingException {
        // Given
        String source = """
            a: &a [{k: }, x]
            b: *a
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("b")).isEqualTo(result.get("a"));
        assertThat((List<?>) result.get("b")).first().isEqualTo(Collections.singletonMap("k", null));
    }

    @Test
    void shouldLetOwnKeyOverrideMergedKeyWhenKeysHaveSameText() throws JsonProcessingException {
        // Given
        String source = """
            base: &base {1: a}
            t: {<<: *base, "1": b}
            """;

        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result.get("t")).isEqualTo(Map.of("1", "b"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "t:\n  ? <<\n  : {k: v}\n",
        "t:\n  ?\n    <<\n  : {k: v}\n",
        "t:\n  !<tag:yaml.org,2002:merge> <<: {k: v}\n",
        "t:\n  !!m%65rge <<: {k: v}\n",
        "%TAG !m! tag:yaml.org,2002:\n---\nt:\n  !m!merge <<: {k: v}\n"
    })
    void shouldMergeWhenPlainMergeKeyUsesExplicitKeyOrTagSyntax(String source) throws JsonProcessingException {
        // When
        Map<String, Object> result = read(source);

        // Then
        assertThat(result).containsEntry("t", Map.of("k", "v"));
    }

    @Test
    void shouldPassThroughWhenOversizedContentHasNoAnchorSyntax() throws IOException {
        // Given
        String source = "k: v\n".repeat(YamlAliasExpander.MAX_CODE_POINTS / 5 + 10);

        // When
        String passedThrough;
        try (Reader reader = YamlAliasExpander.expand(new StringReader(source), true).reader()) {
            passedThrough = new String(readFully(reader));
        }

        // Then
        assertThat(passedThrough).isEqualTo(source);
    }

    @Test
    void shouldExplainPossibleAnchorSyntaxWhenOversizedContentIsRejected() {
        // Given
        String source = "a: &a {k: v}\nb: *a\nc: " + "x".repeat(YamlAliasExpander.MAX_CODE_POINTS) + "\n";

        // When / Then
        assertThatThrownBy(() -> YamlAliasExpander.expand(new StringReader(source), true))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("may contain anchor, alias or merge key syntax");
    }

    @ParameterizedTest
    @ValueSource(strings = {"!!merge m", "!!m%65rge m", "!<tag:yaml.org,2002:merge> m", "!!merge \"<<\""})
    void shouldReadSameKeyWithOrWithoutAliasesWhenTaggedKeyIsNotPlainMergeKey(String key) throws JsonProcessingException {
        // Given
        String plain = "t:\n  " + key + ": {k: v}\n";
        String withAliases = "a: &a 1\nb: *a\n" + plain;

        // When
        Map<String, Object> plainResult = read(plain);
        Map<String, Object> aliasedResult = read(withAliases);

        // Then
        assertThat(aliasedResult.get("t")).isEqualTo(plainResult.get("t"));
        assertThat(((Map<?, ?>) aliasedResult.get("t")).containsKey("k")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"labels: {? : v}", "labels:\n  ? \n  : v"})
    void shouldKeepEmptyKeyWhenDocumentIsExpanded(String mapping) throws JsonProcessingException {
        // Given
        String plain = mapping + "\n";
        String withAliases = "a: &a 1\nb: *a\n" + plain;

        // When
        Map<String, Object> plainResult = read(plain);
        Map<String, Object> aliasedResult = read(withAliases);

        // Then
        assertThat(aliasedResult.get("labels")).isEqualTo(plainResult.get("labels"));
    }

    @Test
    void shouldFailWhenOversizedReaderContentHasAliasAfterBufferedHead() {
        // Given
        String source = "k: v\n".repeat(YamlAliasExpander.MAX_CODE_POINTS / 5 + 10) + "a: &a 1\nb: *a\n";

        // When / Then
        assertThatThrownBy(() -> {
            try (Reader reader = YamlAliasExpander.expand(new StringReader(source), true).reader()) {
                readFully(reader);
            }
        })
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("may contain anchor, alias or merge key syntax");
    }

    @Test
    void shouldFailWhenOversizedStringContentHasAliasAfterBufferedHead() {
        // Given
        String source = "k: v\n".repeat(YamlAliasExpander.MAX_CODE_POINTS / 5 + 10) + "a: &a 1\nb: *a\n";

        // When / Then
        assertThatThrownBy(() -> YamlAliasExpander.expand(source))
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("may contain anchor, alias or merge key syntax");
    }

    @Test
    void shouldFailWhenOversizedContentHasLineLongerThanLimit() {
        // Given
        String source = "c: " + "x".repeat(YamlAliasExpander.MAX_CODE_POINTS) + "\n";

        // When / Then
        assertThatThrownBy(() -> {
            try (Reader reader = YamlAliasExpander.expand(new StringReader(source), true).reader()) {
                readFully(reader);
            }
        })
            .isInstanceOf(StreamConstraintsException.class)
            .hasMessageContaining("line longer than");
    }

    @Test
    void shouldReportSourceLineWhenMultiLineAnchoredDocumentPrecedesInvalidDocument() {
        // Given
        String anchored = """
            a: &a
              x: 1
              y: 2
            b: *a
            ---
            c: [unclosed
            d: 1
            """;
        String plain = """
            a:
              x: 1
              y: 2
            b:
              x: 1
              y: 2
            ---
            c: [unclosed
            d: 1
            """;

        // When
        JsonProcessingException anchoredFailure = catchThrowableOfType(JsonProcessingException.class, () -> readAll(anchored));
        JsonProcessingException plainFailure = catchThrowableOfType(JsonProcessingException.class, () -> readAll(plain));

        // Then
        assertThat(anchoredFailure.getLocation().getLineNr()).isEqualTo(plainFailure.getLocation().getLineNr() - 2);
        assertThat(anchoredFailure.getLocation().getColumnNr()).isEqualTo(plainFailure.getLocation().getColumnNr());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\n  a: &x {k: v},\n  b: *x\n}\n@\n",
        "{\n  base: &b {k: v},\n  t: {<<: *b}\n}\n@\n"
    })
    void shouldReportTrailingInvalidContentWhenDocumentUsesAliases(String source) {
        // When
        JsonProcessingException failure = catchThrowableOfType(JsonProcessingException.class, () -> read(source));

        // Then
        assertThat(failure.getLocation().getLineNr()).isEqualTo(5);
    }

    @Test
    void shouldReportTrailingInvalidContentWhenDocumentAfterLastCompleteDocumentUsesAliases() {
        // Given
        String source = "a: &x 1\nb: *x\n---\n{ c: &y {k: v}, d: *y }\n@\n";

        // When
        JsonProcessingException failure = catchThrowableOfType(JsonProcessingException.class, () -> readAll(source));

        // Then
        assertThat(failure.getLocation().getLineNr()).isEqualTo(5);
    }

    @Test
    void shouldNotReleaseOversizedContentLineBeforeCheckingItForAliases() {
        // Given
        String aliasLine = "b: *x # " + "y".repeat(100_000) + "\n";
        String source = "k: v\n".repeat(YamlAliasExpander.MAX_CODE_POINTS / 5 + 10) + aliasLine;
        StringBuilder released = new StringBuilder();

        // When
        Throwable failure = catchThrowable(() -> {
            try (Reader reader = YamlAliasExpander.expand(new StringReader(source), true).reader()) {
                char[] chunk = new char[4096];
                int read;
                while ((read = reader.read(chunk)) != -1) {
                    released.append(chunk, 0, read);
                }
            }
        });

        // Then
        assertThat(failure).isInstanceOf(StreamConstraintsException.class);
        assertThat(released.indexOf("b: *x")).isEqualTo(-1);
    }

    private static String expandedText(String source) throws IOException {
        try (Reader reader = YamlAliasExpander.expand(source).reader()) {
            return new String(readFully(reader));
        }
    }

    private static char[] readFully(Reader reader) throws IOException {
        CharArrayWriter writer = new CharArrayWriter();
        reader.transferTo(writer);
        return writer.toCharArray();
    }

    private static List<Map<String, Object>> readAll(String source) throws IOException {
        try (MappingIterator<Map<String, Object>> it = YAML.readerFor(Map.class).readValues(source)) {
            return it.readAll();
        }
    }

    private static String largeList() {
        StringBuilder source = new StringBuilder("items:\n");
        IntStream.range(0, LARGE_LIST_SIZE).forEach(i -> source.append("  - ").append(i).append('\n'));
        return source.toString();
    }

    private record Retries(Map<String, Object> defaults, Map<String, Object> copy, int retries) {
    }
}
