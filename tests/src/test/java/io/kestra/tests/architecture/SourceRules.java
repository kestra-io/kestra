package io.kestra.tests.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rules that read {@code .java} and {@code .sql} source text, for what bytecode no longer shows (string concatenation, imports).
 *
 * <p>Shared by the OSS and EE architecture tests. Paths are reported relative to the repository root, with {@code /} separators.
 */
public final class SourceRules {

    private static final String EXCEPTION_CONCAT = "exception-concat";
    private static final String FQN_REPEATED = "fqn-repeated";
    private static final String BASELINE_HEADER = "# Format: <rule>\\t<path>\\t<count>, one line per file, sorted by rule then path; rules are exception-concat and fqn-repeated.\n";

    private static final Pattern EXCEPTION_CREATION = Pattern.compile("\\bnew\\s+(?:\\w+\\.)*\\w*(?:Exception|Error)\\s*\\(");
    private static final Pattern STRING_CONCAT = Pattern.compile("\"\\s*\\+|\\+\\s*\"");
    private static final Pattern FQN = Pattern.compile("(?<![\\w.])(?:[a-z_][a-z0-9_]*\\.){2,}[A-Z][A-Za-z0-9_]*");
    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?[\\w.]*?(\\w+)\\s*;", Pattern.MULTILINE);
    private static final Pattern DECLARED_TYPE = Pattern.compile("\\b(?:class|record|interface|enum)\\s+(\\w+)");
    private static final Pattern SQL_MIGRATION = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)-.*\\.sql$");
    private static final Pattern JAVA_MIGRATION = Pattern.compile("^V(\\d+)_(\\d+)_(\\d+)\\w*Migration\\.java$");

    private SourceRules() {
    }

    /**
     * Fails when a main Java file under {@code root} has more {@code exception-concat} or {@code fqn-repeated} violations than {@code baseline} allows.
     *
     * <p>Fewer violations pass. {@code loweredOut} always receives the baseline with every count lowered to the actual one: it never gains a
     * file or a higher count, so it can be copied over {@code baseline} whether the assertion passed or not.
     */
    public static void assertWithinBaseline(Path root, Path baseline, Path loweredOut) throws IOException {
        Map<String, Integer> actual = computeCounts(root);
        Map<String, Integer> allowed = readBaseline(baseline);

        Map<String, Integer> lowered = new TreeMap<>();
        allowed.forEach((key, base) -> {
            int found = Math.min(base, actual.getOrDefault(key, 0));
            if (found > 0) {
                lowered.put(key, found);
            }
        });
        Files.createDirectories(loweredOut.getParent());
        Files.writeString(loweredOut, format(lowered), StandardCharsets.UTF_8);

        List<String> differences = new ArrayList<>();
        actual.forEach((key, found) -> {
            int base = allowed.getOrDefault(key, 0);
            if (found > base) {
                String[] parts = key.split("\t", 2);
                differences.add("%s: %d %s violations, the baseline allows %d. Fix the new ones.".formatted(parts[1], found, parts[0], base));
            }
        });

        assertThat(differences).withFailMessage(() -> String.join("\n", differences)).isEmpty();
    }

    /**
     * Asserts that, for every {@code major.minor} from {@code fromMajorMinor} on, the migration patch numbers are exactly {@code 1..max}.
     *
     * <p>Versions are read from the SQL files of {@code src/main/resources/migrations} and from the {@code V<major>_<minor>_<patch>*Migration} classes.
     * Duplicate versions are allowed.
     */
    public static void assertMigrationsWithoutGaps(Path root, String fromMajorMinor) {
        String[] threshold = fromMajorMinor.split("\\.");
        int fromMajor = Integer.parseInt(threshold[0]);
        int fromMinor = Integer.parseInt(threshold[1]);

        Map<String, Set<Integer>> patches = new TreeMap<>();
        for (String relative : listFiles(root)) {
            int slash = relative.lastIndexOf('/');
            String directory = relative.substring(0, slash + 1);
            String name = relative.substring(slash + 1);

            Matcher matcher = null;
            if (directory.endsWith("src/main/resources/migrations/")) {
                matcher = SQL_MIGRATION.matcher(name);
            } else if (directory.contains("/src/main/java/") && directory.contains("/migration/")) {
                matcher = JAVA_MIGRATION.matcher(name);
            }
            if (matcher == null || !matcher.matches()) {
                continue;
            }

            int major = Integer.parseInt(matcher.group(1));
            int minor = Integer.parseInt(matcher.group(2));
            if (major > fromMajor || (major == fromMajor && minor >= fromMinor)) {
                patches.computeIfAbsent(major + "." + minor, key -> new TreeSet<>()).add(Integer.parseInt(matcher.group(3)));
            }
        }

        assertThat(patches).withFailMessage("No migration from %s on was found under %s.", fromMajorMinor, root).isNotEmpty();

        List<String> violations = new ArrayList<>();
        patches.forEach((majorMinor, found) -> {
            int max = found.stream().mapToInt(Integer::intValue).max().orElse(0);
            for (int patch = 1; patch <= max; patch++) {
                if (!found.contains(patch)) {
                    violations.add("Migration versions %s skip %s.%02d: number the next migration %s.%02d instead."
                        .formatted(majorMinor, majorMinor, patch, majorMinor, patch));
                }
            }
        });

        assertThat(violations).withFailMessage(() -> String.join("\n", violations)).isEmpty();
    }

    private static Map<String, Integer> computeCounts(Path root) {
        Map<String, Integer> counts = new TreeMap<>();
        for (String relative : listFiles(root)) {
            if (!relative.endsWith(".java") || !("/" + relative).contains("/src/main/java/")) {
                continue;
            }
            String source;
            try {
                source = Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read the source file '%s'.".formatted(relative), e);
            }
            String masked = mask(source);

            int concatenations = countExceptionConcatenations(masked);
            if (concatenations > 0) {
                counts.put(EXCEPTION_CONCAT + "\t" + relative, concatenations);
            }
            int repeated = countRepeatedFqns(source, masked, relative);
            if (repeated > 0) {
                counts.put(FQN_REPEATED + "\t" + relative, repeated);
            }
        }
        return counts;
    }

    private static int countExceptionConcatenations(String masked) {
        int count = 0;
        Matcher matcher = EXCEPTION_CREATION.matcher(masked);
        while (matcher.find()) {
            int open = matcher.end() - 1;
            int depth = 0;
            int close = open;
            for (; close < masked.length(); close++) {
                char c = masked.charAt(close);
                if (c == '(') {
                    depth++;
                } else if (c == ')' && --depth == 0) {
                    break;
                }
            }
            if (STRING_CONCAT.matcher(masked.substring(open + 1, Math.min(close, masked.length()))).find()) {
                count++;
            }
        }
        return count;
    }

    private static int countRepeatedFqns(String source, String masked, String relative) {
        Set<String> taken = new HashSet<>();
        Matcher imports = IMPORT.matcher(source);
        while (imports.find()) {
            taken.add(imports.group(1));
        }
        Matcher declared = DECLARED_TYPE.matcher(masked);
        while (declared.find()) {
            taken.add(declared.group(1));
        }
        String fileName = relative.substring(relative.lastIndexOf('/') + 1);
        taken.add(fileName.substring(0, fileName.length() - ".java".length()));

        Map<String, Integer> occurrences = new HashMap<>();
        for (String line : masked.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("package ") || trimmed.startsWith("import ")) {
                continue;
            }
            Matcher matcher = FQN.matcher(line);
            while (matcher.find()) {
                String name = matcher.group();
                if (!taken.contains(name.substring(name.lastIndexOf('.') + 1))) {
                    occurrences.merge(name, 1, Integer::sum);
                }
            }
        }
        return (int) occurrences.values().stream().filter(occurrence -> occurrence >= 2).count();
    }

    /**
     * Blanks comments and the content of string and char literals, keeping the quotes, the length and the line breaks.
     */
    private static String mask(String source) {
        int length = source.length();
        StringBuilder out = new StringBuilder(length);
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) {
                int end = i;
                while (end < length && source.charAt(end) != '\n') {
                    end++;
                }
                blank(out, source, i, end);
                i = end;
            } else if (source.startsWith("/*", i)) {
                int close = source.indexOf("*/", i + 2);
                int end = close < 0 ? length : close + 2;
                blank(out, source, i, end);
                i = end;
            } else if (source.startsWith("\"\"\"", i)) {
                int j = i + 3;
                while (j < length && !source.startsWith("\"\"\"", j)) {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                int end = Math.min(length, j + 3);
                quoted(out, source, i, end, '"');
                i = end;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < length && source.charAt(j) != c && source.charAt(j) != '\n') {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                int end = j < length && source.charAt(j) == c ? j + 1 : Math.min(j, length);
                quoted(out, source, i, end, c);
                i = end;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void quoted(StringBuilder out, String source, int from, int to, char quote) {
        boolean closed = to - from >= 2 && source.charAt(to - 1) == quote;
        out.append(quote);
        blank(out, source, from + 1, closed ? to - 1 : to);
        if (closed) {
            out.append(quote);
        }
    }

    private static void blank(StringBuilder out, String source, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = source.charAt(i);
            out.append(c == '\n' || c == '\r' ? c : ' ');
        }
    }

    private static List<String> listFiles(Path root) {
        List<String> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (!dir.equals(root) && (name.startsWith(".") || Set.of("node_modules", "build", "out", "bin").contains(name) || Files.exists(dir.resolve(".git")))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    files.add(root.relativize(file).toString().replace('\\', '/'));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot walk the source tree '%s'.".formatted(root), e);
        }
        return files;
    }

    private static Map<String, Integer> readBaseline(Path baseline) throws IOException {
        Map<String, Integer> entries = new TreeMap<>();
        for (String line : Files.readAllLines(baseline, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            entries.put(parts[0] + "\t" + parts[1], Integer.parseInt(parts[2].trim()));
        }
        return entries;
    }

    private static String format(Map<String, Integer> counts) {
        StringBuilder out = new StringBuilder(BASELINE_HEADER);
        counts.forEach((key, count) -> out.append(key).append('\t').append(count).append('\n'));
        return out.toString();
    }
}
