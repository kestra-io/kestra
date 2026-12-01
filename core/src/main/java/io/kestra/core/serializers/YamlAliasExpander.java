package io.kestra.core.serializers;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.io.input.SequenceReader;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.emitter.Emitter;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.parser.ParserException;
import org.yaml.snakeyaml.reader.ReaderException;
import org.yaml.snakeyaml.resolver.Resolver;
import org.yaml.snakeyaml.scanner.ScannerException;
import org.yaml.snakeyaml.serializer.Serializer;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;

import jakarta.annotation.Nullable;

final class YamlAliasExpander {
    static final int MAX_ALIASES_FOR_COLLECTIONS = 50;
    static final int MAX_DEPTH = 500;
    static final int MAX_CODE_POINTS = 3 * 1024 * 1024;
    static final int MAX_NODES = 100_000;

    private static final Pattern ANCHOR_OR_ALIAS = Pattern.compile(
        "(?m)(?:^[ \\t]*+|[:?,\\[{-][ \\t]++|[\\[{,:]|![^\\s\\[\\]{},!]*+[ \\t]++)[&*][^\\s\\[\\]{},]"
    );

    private YamlAliasExpander() {
    }

    static ExpandedYaml expand(Reader reader, boolean closeSource) throws IOException {
        boolean passThrough = false;
        try {
            String head = readAtMost(reader, MAX_CODE_POINTS + 1);
            if (head.length() <= MAX_CODE_POINTS) {
                ExpandedText expanded = expandText(head);
                return new ExpandedYaml(new StringReader(expanded.text()), expanded.sourceLocations());
            }
            if (ANCHOR_OR_ALIAS.matcher(head).find()) {
                throw new StreamConstraintsException(
                    "The YAML document uses anchors or aliases and is longer than %d characters. Reduce the size of the document.".formatted(MAX_CODE_POINTS)
                );
            }
            passThrough = true;
            return new ExpandedYaml(new SequenceReader(new StringReader(head), reader), null);
        } finally {
            if (closeSource && !passThrough) {
                reader.close();
            }
        }
    }

    private static String readAtMost(Reader reader, int limit) throws IOException {
        StringBuilder head = new StringBuilder();
        char[] buffer = new char[8192];
        int read;
        while (head.length() < limit && (read = reader.read(buffer, 0, Math.min(buffer.length, limit - head.length()))) != -1) {
            head.append(buffer, 0, read);
        }
        return head.toString();
    }

    static String expand(String source) throws JsonProcessingException {
        return expandText(source).text();
    }

    private static ExpandedText expandText(String source) throws JsonProcessingException {
        if (!ANCHOR_OR_ALIAS.matcher(source).find()) {
            return new ExpandedText(source, null);
        }

        Expansion expansion = new Expansion();
        List<Node> documents = new ArrayList<>();
        try {
            for (Node document : new Yaml(loaderOptions()).composeAll(new StringReader(source))) {
                documents.add(expansion.copy(document, 1, false));
            }
        } catch (ScannerException | ParserException | ReaderException e) {
            if (documents.isEmpty()) {
                return new ExpandedText(source, null);
            }
            throw invalidYaml(e);
        } catch (MarkedYAMLException e) {
            throw invalidYaml(e);
        } catch (YAMLException e) {
            StreamConstraintsException exception = new StreamConstraintsException(
                "The YAML document exceeds a size or complexity limit (at most %d aliases to collections, a nesting depth of %d and %d characters). Simplify the document or reduce the use of anchors and aliases."
                    .formatted(MAX_ALIASES_FOR_COLLECTIONS, MAX_DEPTH, MAX_CODE_POINTS)
            );
            exception.initCause(e);
            throw exception;
        }

        if (!expansion.expanded) {
            return new ExpandedText(source, null);
        }

        String text = emit(documents);
        return new ExpandedText(text, new SourceLocations(text, documents));
    }

    private static JsonParseException invalidYaml(YAMLException e) {
        int line = e instanceof MarkedYAMLException marked && marked.getProblemMark() != null ? marked.getProblemMark().getLine() + 1 : 0;
        String problem = e instanceof MarkedYAMLException marked ? marked.getProblem() : e.getMessage();
        return new JsonParseException(
            (JsonParser) null,
            "Invalid YAML at line %d: %s".formatted(line, Objects.requireNonNullElse(problem, "the document cannot be composed")),
            e
        );
    }

    private static LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(MAX_ALIASES_FOR_COLLECTIONS);
        options.setNestingDepthLimit(MAX_DEPTH);
        options.setCodePointLimit(MAX_CODE_POINTS);
        options.setAllowRecursiveKeys(false);
        options.setProcessComments(false);
        options.setMergeOnCompose(false);
        return options;
    }

    private static String emit(List<Node> documents) throws JsonProcessingException {
        DumperOptions options = new DumperOptions();
        options.setSplitLines(false);
        options.setWidth(Integer.MAX_VALUE);
        options.setMaxSimpleKeyLength(1024);
        options.setAllowUnicode(true);

        BoundedWriter writer = new BoundedWriter(MAX_CODE_POINTS);
        try {
            Serializer serializer = new Serializer(new Emitter(writer, options), new Resolver(), options, null);
            serializer.open();
            for (Node document : documents) {
                serializer.serialize(document);
            }
            serializer.close();
        } catch (StreamConstraintsException e) {
            throw e;
        } catch (IOException | YAMLException e) {
            throw new JsonParseException((JsonParser) null, "Unable to expand YAML anchors and aliases: %s".formatted(e.getMessage()), e);
        }
        return writer.toString();
    }

    record ExpandedYaml(Reader reader, @Nullable SourceLocations sourceLocations) {
    }

    private record ExpandedText(String text, @Nullable SourceLocations sourceLocations) {
    }

    static final class SourceLocations {
        private final String text;
        private final List<Node> documents;
        private int[] emittedIndexes;
        private Mark[] sourceMarks;

        private SourceLocations(String text, List<Node> documents) {
            this.text = text;
            this.documents = documents;
        }

        Mark toSource(Mark emitted) {
            if (sourceMarks == null) {
                index();
            }
            int position = Arrays.binarySearch(emittedIndexes, emitted.getIndex());
            int floor = position >= 0 ? lastWithIndex(position) : -position - 2;
            return floor < 0 ? emitted : sourceMarks[floor];
        }

        private int lastWithIndex(int position) {
            int last = position;
            while (last + 1 < emittedIndexes.length && emittedIndexes[last + 1] == emittedIndexes[position]) {
                last++;
            }
            return last;
        }

        private void index() {
            List<Node> nodes = new ArrayList<>();
            List<Boolean> closings = new ArrayList<>();
            documents.forEach(document -> walk(document, nodes, closings));

            List<Integer> indexes = new ArrayList<>();
            List<Mark> marks = new ArrayList<>();
            int position = 0;
            for (Event event : new Yaml(loaderOptions()).parse(new StringReader(text))) {
                if (!(event instanceof ScalarEvent || event instanceof CollectionStartEvent || event instanceof CollectionEndEvent)) {
                    continue;
                }
                if (position >= nodes.size()) {
                    break;
                }
                Node node = nodes.get(position);
                boolean closing = closings.get(position++);
                if (!closing) {
                    indexes.add(event.getStartMark().getIndex());
                    marks.add(node.getStartMark());
                }
                if (closing || event instanceof ScalarEvent) {
                    indexes.add(event.getEndMark().getIndex());
                    marks.add(node.getEndMark());
                }
            }
            if (position != nodes.size()) {
                indexes.clear();
                marks.clear();
            }
            emittedIndexes = indexes.stream().mapToInt(Integer::intValue).toArray();
            sourceMarks = marks.toArray(Mark[]::new);
        }

        private static void walk(Node node, List<Node> nodes, List<Boolean> closings) {
            nodes.add(node);
            closings.add(false);
            if (node instanceof SequenceNode sequence) {
                sequence.getValue().forEach(item -> walk(item, nodes, closings));
            } else if (node instanceof MappingNode mapping) {
                mapping.getValue().forEach(tuple -> {
                    walk(tuple.getKeyNode(), nodes, closings);
                    walk(tuple.getValueNode(), nodes, closings);
                });
            } else {
                return;
            }
            nodes.add(node);
            closings.add(true);
        }
    }

    private static final class BoundedWriter extends Writer {
        private final StringBuilder buffer = new StringBuilder();
        private final int limit;

        BoundedWriter(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(char[] chars, int offset, int length) throws IOException {
            if (buffer.length() + length > limit) {
                throw new StreamConstraintsException(
                    "The YAML document expands to more than %d characters of YAML text after resolving aliases and merge keys. Reduce the nesting of aliased content or the use of anchors and aliases.".formatted(limit)
                );
            }
            buffer.append(chars, offset, length);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        @Override
        public String toString() {
            return buffer.toString();
        }
    }

    private static final class Expansion {
        private final Set<Node> inProgress = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private int nodes;
        private long codePoints;
        private boolean expanded;

        Node copy(Node node, int depth, boolean viaAlias) throws JsonProcessingException {
            boolean aliased = !seen.add(node);
            boolean counted = viaAlias || aliased;
            expanded |= aliased;
            if (counted && ++nodes > MAX_NODES) {
                throw new StreamConstraintsException(
                    "The YAML document expands to more than %d nodes after resolving aliases and merge keys. Reduce the use of anchors, aliases and merge keys.".formatted(MAX_NODES)
                );
            }
            if (node instanceof ScalarNode scalar) {
                return copyScalar(scalar, counted);
            }
            if (depth > MAX_DEPTH) {
                throw new StreamConstraintsException(
                    "The YAML document exceeds the maximum nesting depth of %d after resolving aliases and merge keys. Reduce the nesting of the document.".formatted(MAX_DEPTH)
                );
            }
            if (!inProgress.add(node)) {
                throw new JsonParseException(
                    (JsonParser) null,
                    "The YAML anchor '%s' references itself: recursive aliases are not supported.".formatted(node.getAnchor())
                );
            }
            try {
                if (node instanceof SequenceNode sequence) {
                    List<Node> items = new ArrayList<>(sequence.getValue().size());
                    for (Node item : sequence.getValue()) {
                        items.add(copy(item, depth + 1, counted));
                    }
                    return new SequenceNode(sequence.getTag(), true, items, sequence.getStartMark(), sequence.getEndMark(), sequence.getFlowStyle());
                }
                MappingNode mapping = (MappingNode) node;
                return new MappingNode(mapping.getTag(), true, copyTuples(mapping, depth, counted), mapping.getStartMark(), mapping.getEndMark(), mapping.getFlowStyle());
            } finally {
                inProgress.remove(node);
            }
        }

        private Node copyScalar(ScalarNode scalar, boolean counted) throws JsonProcessingException {
            if (counted) {
                codePoints += scalar.getValue().codePointCount(0, scalar.getValue().length());
                if (codePoints > MAX_CODE_POINTS) {
                    throw new StreamConstraintsException(
                        "The YAML document expands to more than %d characters of scalar content after resolving aliases and merge keys. Reduce the use of anchors, aliases and merge keys.".formatted(MAX_CODE_POINTS)
                    );
                }
            }
            return new ScalarNode(scalar.getTag(), scalar.getValue(), scalar.getStartMark(), scalar.getEndMark(), scalar.getScalarStyle());
        }

        private List<NodeTuple> copyTuples(MappingNode mapping, int depth, boolean viaAlias) throws JsonProcessingException {
            List<NodeTuple> own = new ArrayList<>(mapping.getValue().size());
            List<MappingNode> mergeSources = new ArrayList<>();
            for (NodeTuple tuple : mapping.getValue()) {
                Node key = tuple.getKeyNode();
                if (key instanceof ScalarNode && Tag.MERGE.equals(key.getTag())) {
                    expanded = true;
                    collectMergeSources(tuple.getValueNode(), depth, viaAlias, mergeSources);
                } else {
                    Node copiedKey = copy(key, depth + 1, viaAlias);
                    own.add(new NodeTuple(copiedKey, copy(tuple.getValueNode(), depth + 1, viaAlias)));
                }
            }
            if (mergeSources.isEmpty()) {
                return own;
            }

            Set<String> taken = new HashSet<>();
            own.forEach(tuple -> addKeyIdentity(taken, tuple));
            List<NodeTuple> result = new ArrayList<>();
            for (MappingNode source : mergeSources) {
                for (NodeTuple tuple : source.getValue()) {
                    if (isDuplicate(taken, tuple)) {
                        continue;
                    }
                    result.add(tuple);
                }
            }
            result.addAll(own);
            return result;
        }

        private void collectMergeSources(Node value, int depth, boolean viaAlias, List<MappingNode> sources) throws JsonProcessingException {
            if (value instanceof MappingNode) {
                sources.add((MappingNode) copy(value, depth + 1, viaAlias));
            } else if (value instanceof SequenceNode sequence) {
                for (Node item : sequence.getValue()) {
                    if (!(item instanceof MappingNode)) {
                        throw invalidMerge(item);
                    }
                    sources.add((MappingNode) copy(item, depth + 1, viaAlias));
                }
            } else {
                throw invalidMerge(value);
            }
        }

        private static boolean isDuplicate(Set<String> taken, NodeTuple tuple) {
            if (!(tuple.getKeyNode() instanceof ScalarNode scalar)) {
                return false;
            }
            return !taken.add(identity(scalar));
        }

        private static void addKeyIdentity(Set<String> taken, NodeTuple tuple) {
            if (tuple.getKeyNode() instanceof ScalarNode scalar) {
                taken.add(identity(scalar));
            }
        }

        private static String identity(ScalarNode scalar) {
            return scalar.getTag().getValue() + "\u0000" + scalar.getValue();
        }

        private static JsonProcessingException invalidMerge(Node node) {
            int line = node.getStartMark() == null ? 0 : node.getStartMark().getLine() + 1;
            return new JsonParseException(
                (JsonParser) null,
                "Invalid merge key '<<' at line %d: it must reference a mapping or a sequence of mappings.".formatted(line)
            );
        }
    }
}
