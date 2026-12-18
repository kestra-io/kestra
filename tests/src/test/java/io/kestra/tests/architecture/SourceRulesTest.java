package io.kestra.tests.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SourceRulesTest {

    private static final String SOURCE = "core/src/main/java/io/kestra/core/Sample.java";

    @TempDir
    Path root;

    @Test
    void shouldCountConcatenatedExceptionMessagesWhenNotInCommentsOrLiterals() throws IOException {
        write(SOURCE, """
            package io.kestra.core;

            class Sample {
                // throw new IllegalStateException("commented " + out);
                /* throw new IllegalStateException("block " + out); */
                String literal = "new IllegalStateException(\\"literal \\" + out)";
                char quote = '"';
                String block = \"""
                    new IllegalStateException("text block " + out)
                    \""";

                void run(String id) {
                    throw new IllegalStateException("Cannot run '%s'.".formatted(id));
                }

                void fail(String id) {
                    if (id == null) {
                        throw new IllegalArgumentException("Missing " + id);
                    }
                    throw new Outer.SampleException(id + " is " + "invalid");
                }
            }
            """);

        assertThatThrownBy(() -> SourceRules.assertWithinBaseline(root, baseline(""), root.resolve("actual.tsv")))
            .hasMessageContaining("%s: 2 exception-concat violations, the baseline allows 0.".formatted(SOURCE));
    }

    @Test
    void shouldCountFullyQualifiedNameWhenUsedTwiceWithoutImport() throws IOException {
        write(SOURCE, """
            package io.kestra.core;

            import java.util.Map;

            class Sample {
                java.util.List<String> first;
                java.util.List<String> second;
                java.util.Set<String> once;
                Map<String, String> imported;
            }
            """);

        assertThatThrownBy(() -> SourceRules.assertWithinBaseline(root, baseline(""), root.resolve("actual.tsv")))
            .hasMessageContaining("%s: 1 fqn-repeated violations, the baseline allows 0.".formatted(SOURCE));
    }

    @Test
    void shouldPassAndWriteLoweredBaselineWhenAFileHasFewerViolations() throws IOException {
        write(SOURCE, """
            class Sample {
                void fail(String id) {
                    throw new IllegalArgumentException("Missing " + id);
                }
            }
            """);
        String gone = "core/src/main/java/io/kestra/core/Deleted.java";
        Path actual = root.resolve("actual.tsv");

        SourceRules.assertWithinBaseline(root, baseline("exception-concat\t%s\t3\nexception-concat\t%s\t1\n".formatted(SOURCE, gone)), actual);

        assertThat(Files.readString(actual)).startsWith("# Format:").endsWith("\nexception-concat\t" + SOURCE + "\t1\n").doesNotContain(gone);
    }

    @Test
    void shouldKeepBaselineWhenAFileHasMoreViolations() throws IOException {
        write(SOURCE, """
            class Sample {
                void fail(String id) {
                    throw new IllegalArgumentException("Missing " + id);
                }

                void other(String id) {
                    throw new IllegalStateException("Other " + id);
                }
            }
            """);
        write("core/src/main/java/io/kestra/core/Added.java", """
            class Added {
                void fail(String id) {
                    throw new IllegalArgumentException("Added " + id);
                }
            }
            """);
        Path actual = root.resolve("actual.tsv");

        assertThatThrownBy(() -> SourceRules.assertWithinBaseline(root, baseline("exception-concat\t" + SOURCE + "\t1\n"), actual))
            .hasMessageContaining("%s: 2 exception-concat violations, the baseline allows 1.".formatted(SOURCE));

        assertThat(Files.readString(actual)).endsWith("\nexception-concat\t" + SOURCE + "\t1\n").doesNotContain("Added.java");
    }

    @Test
    void shouldPassAndWriteHeaderWhenCountsMatchBaseline() throws IOException {
        write(SOURCE, """
            class Sample {
                void fail(String id) {
                    throw new IllegalArgumentException("Missing " + id);
                }
            }
            """);
        Path actual = root.resolve("actual.tsv");

        SourceRules.assertWithinBaseline(root, baseline("exception-concat\t" + SOURCE + "\t1\n"), actual);

        assertThat(Files.readString(actual)).startsWith("# Format:").endsWith("exception-concat\t" + SOURCE + "\t1\n");
    }

    @Test
    void shouldFailWhenAMigrationVersionIsSkipped() throws IOException {
        write("jdbc-h2/src/main/resources/migrations/2.1.01-first-h2.sql", "");
        write("jdbc-h2/src/main/resources/migrations/2.1.03-third-h2.sql", "");

        assertThatThrownBy(() -> SourceRules.assertMigrationsWithoutGaps(root, "2.1"))
            .hasMessageContaining("Migration versions 2.1 skip 2.1.02");
    }

    @Test
    void shouldPassWhenMigrationsShareAVersionAcrossSqlAndJava() throws IOException {
        write("jdbc-h2/src/main/resources/migrations/2.0.01-old-h2.sql", "");
        write("jdbc-h2/src/main/resources/migrations/2.0.05-old-h2.sql", "");
        write("jdbc-h2/src/main/resources/migrations/2.1.01-first-h2.sql", "");
        write("jdbc-postgres/src/main/resources/migrations/2.1.01-other-postgres.sql", "");
        write("core/src/main/java/io/kestra/core/migration/V2_1_02SecondMigration.java", "");
        write("jdbc-h2/src/main/resources/migrations/2.1.03-third-h2.sql", "");

        assertThatCode(() -> SourceRules.assertMigrationsWithoutGaps(root, "2.1")).doesNotThrowAnyException();
    }

    private Path baseline(String content) throws IOException {
        Path baseline = root.resolve("baseline.tsv");
        Files.writeString(baseline, "# header\n" + content);
        return baseline;
    }

    private void write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
