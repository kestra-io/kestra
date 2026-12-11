package io.kestra.core.serializers;

import java.io.ByteArrayOutputStream;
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
import java.util.stream.IntStream;

import org.apache.commons.io.input.SequenceReader;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.emitter.Emitter;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.DocumentEndEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.StreamEndEvent;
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

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.core.io.ContentReference;

import jakarta.annotation.Nullable;

final class YamlAliasExpander {
    static final int MAX_ALIASES_FOR_COLLECTIONS = 100_000;
    static final int MAX_DEPTH = 500;
    static final int MAX_CODE_POINTS = 3 * 1024 * 1024;
    static final int MAX_EXPANDED_NODES = 100_000;
    static final int MAX_ANCHORED_DOCUMENT_NODES = 250_000;

    private static final String MERGE_KEY = "<<";
    private static final String NULL_VALUE = "null";

    private static final Pattern ANCHOR_OR_ALIAS = Pattern.compile(
        "(?m)(?:^[ \\t]*+|[:?,\\[{-][ \\t]++|[\\[{,:]|![^\\s\\[\\]{},!]*+[ \\t]++)[&*][^\\s\\[\\]{},]|<<[ \\t]*+(?:[:#]|$)"
    );

    private YamlAliasExpander() {
    }

    static ExpandedYaml expand(Reader reader, boolean closeSource) throws IOException {
        boolean passThrough = false;
        try {
            String head = readCodePointsAtMost(reader, MAX_CODE_POINTS + 1);
            if (head.codePointCount(0, head.length()) <= MAX_CODE_POINTS) {
                return expandFitting(head);
            }
            rejectAnchorSyntax(head);
            passThrough = true;
            int partialLineStart = Math.max(head.lastIndexOf('\n'), head.lastIndexOf('\r')) + 1;
            Reader guarded = new AnchorSyntaxGuard(reader, head.substring(partialLineStart));
            return new ExpandedYaml(new SequenceReader(new StringReader(head.substring(0, partialLineStart)), guarded), null);
        } finally {
            if (closeSource && !passThrough) {
                reader.close();
            }
        }
    }

    static ExpandedYaml expand(String source) throws JsonProcessingException {
        if (source.codePointCount(0, source.length()) <= MAX_CODE_POINTS) {
            return expandFitting(source);
        }
        rejectAnchorSyntax(source);
        return new ExpandedYaml(new StringReader(source), null);
    }

    private static ExpandedYaml expandFitting(String source) throws JsonProcessingException {
        ExpandedText expanded = expandText(source);
        return new ExpandedYaml(new StringReader(expanded.text()), expanded.sourceLocations());
    }

    private static void rejectAnchorSyntax(CharSequence oversized) throws StreamConstraintsException {
        if (ANCHOR_OR_ALIAS.matcher(oversized).find()) {
            throw new StreamConstraintsException(
                "The YAML content is longer than %d characters and may contain anchor, alias or merge key syntax, which is only supported below this size. Reduce the size of the content.".formatted(MAX_CODE_POINTS)
            );
        }
    }

    private static String readCodePointsAtMost(Reader reader, int limit) throws IOException {
        StringBuilder head = new StringBuilder();
        char[] buffer = new char[8192];
        int codePoints = 0;
        char previous = 0;
        int read;
        while (codePoints < limit && (read = reader.read(buffer, 0, Math.min(buffer.length, limit - codePoints))) != -1) {
            for (int i = 0; i < read; i++) {
                if (!Character.isSurrogatePair(previous, buffer[i])) {
                    codePoints++;
                }
                previous = buffer[i];
            }
            head.append(buffer, 0, read);
        }
        return head.toString();
    }

    private static ExpandedText expandText(String source) throws JsonProcessingException {
        ExpandedText unchanged = new ExpandedText(source, null);
        if (!ANCHOR_OR_ALIAS.matcher(source).find()) {
            return unchanged;
        }

        try {
            Scan scan = scan(source);
            if (!scan.usesAliases()) {
                return unchanged;
            }

            Expansion expansion = new Expansion();
            List<Node> documents = new ArrayList<>();
            for (Node document : new Yaml(loaderOptions()).composeAll(new StringReader(source.substring(0, scan.expandableEnd())))) {
                documents.add(expansion.copy(document, 1, false));
            }
            if (!expansion.expanded) {
                return unchanged;
            }

            String tail = source.substring(scan.expandableEnd());
            String emitted = emit(documents, MAX_CODE_POINTS - tail.codePointCount(0, tail.length()));
            return new ExpandedText(emitted + tail, new SourceLocations(emitted, documents, scan.tailStart()));
        } catch (MarkedYAMLException e) {
            throw invalidYaml(e);
        } catch (ReaderException e) {
            throw parseException("Invalid YAML: %s.".formatted(e.getMessage()), null, e);
        } catch (YAMLException e) {
            StreamConstraintsException exception = new StreamConstraintsException(
                "The YAML document cannot be expanded: %s. Simplify the document or reduce the use of anchors and aliases.".formatted(e.getMessage())
            );
            exception.initCause(e);
            throw exception;
        }
    }

    private static Scan scan(String source) throws StreamConstraintsException {
        int nodes = 0;
        int depth = 0;
        boolean usesAliases = false;
        boolean expandableUsesAliases = false;
        Mark lastDocumentEnd = null;
        try {
            for (Event event : new Yaml(loaderOptions()).parse(new StringReader(source))) {
                if (event instanceof NodeEvent) {
                    nodes++;
                    usesAliases |= event instanceof AliasEvent || isMergeKey(event);
                }
                if (usesAliases && nodes > MAX_ANCHORED_DOCUMENT_NODES) {
                    throw new StreamConstraintsException(
                        "The YAML content uses anchors, aliases or merge keys and has more than %d nodes in total. Reduce the size of the content or stop using anchors and aliases.".formatted(MAX_ANCHORED_DOCUMENT_NODES)
                    );
                }
                if (event instanceof CollectionStartEvent && ++depth > MAX_DEPTH) {
                    throw new StreamConstraintsException(
                        "The YAML content uses anchor syntax and exceeds the maximum nesting depth of %d. Reduce the nesting of the document.".formatted(MAX_DEPTH)
                    );
                }
                if (event instanceof CollectionEndEvent) {
                    depth--;
                }
                if (event instanceof DocumentEndEvent) {
                    lastDocumentEnd = event.getStartMark();
                    expandableUsesAliases = usesAliases;
                }
            }
            return new Scan(usesAliases, source.length(), null);
        } catch (ScannerException | ParserException | ReaderException e) {
            int invalidSegmentStart = lastDocumentEnd == null ? 0 : source.offsetByCodePoints(0, lastDocumentEnd.getIndex());
            if (ANCHOR_OR_ALIAS.matcher(source).region(invalidSegmentStart, source.length()).find()) {
                throw e;
            }
            if (lastDocumentEnd == null || !expandableUsesAliases) {
                return new Scan(false, 0, null);
            }
            return new Scan(true, source.offsetByCodePoints(0, lastDocumentEnd.getIndex()), Position.of(lastDocumentEnd));
        }
    }

    private static boolean isMergeKey(Event event) {
        return event instanceof ScalarEvent scalar
            && MERGE_KEY.equals(scalar.getValue())
            && scalar.getScalarStyle() == DumperOptions.ScalarStyle.PLAIN
            && (scalar.getImplicit().canOmitTagInPlainScalar() || Tag.MERGE.getValue().equals(scalar.getTag()));
    }

    private static JsonParseException invalidYaml(MarkedYAMLException e) {
        String problem = Objects.requireNonNullElse(e.getProblem(), "the document cannot be composed");
        return parseException("Invalid YAML: %s.".formatted(problem), e.getProblemMark(), e);
    }

    private static JsonParseException parseException(String message, @Nullable Mark mark, @Nullable Throwable cause) {
        JsonLocation location = mark == null
            ? null
            : new JsonLocation(ContentReference.unknown(), -1L, mark.getIndex(), mark.getLine() + 1, mark.getColumn() + 1);
        return new JsonParseException((JsonParser) null, message, location, cause);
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

    private static String emit(List<Node> documents, int limit) throws JsonProcessingException {
        DumperOptions options = new DumperOptions();
        options.setSplitLines(false);
        options.setWidth(Integer.MAX_VALUE);
        options.setMaxSimpleKeyLength(1024);
        options.setAllowUnicode(true);

        BoundedWriter writer = new BoundedWriter(limit);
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
            throw new JsonParseException((JsonParser) null, "Unable to expand YAML anchors and aliases: %s.".formatted(e.getMessage()), e);
        }
        return writer.toString();
    }

    record ExpandedYaml(Reader reader, @Nullable SourceLocations sourceLocations) {
    }

    private record ExpandedText(String text, @Nullable SourceLocations sourceLocations) {
    }

    private record Scan(boolean usesAliases, int expandableEnd, @Nullable Position tailStart) {
    }

    private record Position(int index, int line, int column) {
        private static final int[] NO_BUFFER = new int[0];

        static Position of(Mark mark) {
            return new Position(mark.getIndex(), mark.getLine(), mark.getColumn());
        }

        Mark toMark() {
            return new Mark("", index, line, column, NO_BUFFER, 0);
        }
    }

    static final class SourceLocations {
        private static final byte OPENING = 0;
        private static final byte SCALAR = 1;
        private static final byte CLOSING = 2;

        private @Nullable String emitted;
        private final byte[] kinds;
        private final int[] sourcePoints;
        private final @Nullable Position sourceTail;
        private int[] emittedIndexes;
        private @Nullable Position emittedTail;

        private SourceLocations(String emitted, List<Node> documents, @Nullable Position sourceTail) {
            ByteArrayOutputStream kindsBuilder = new ByteArrayOutputStream();
            IntStream.Builder pointsBuilder = IntStream.builder();
            documents.forEach(document -> walk(document, kindsBuilder, pointsBuilder));
            this.emitted = emitted;
            this.kinds = kindsBuilder.toByteArray();
            this.sourcePoints = pointsBuilder.build().toArray();
            this.sourceTail = sourceTail;
        }

        Mark toSource(Mark emittedMark) {
            if (emittedIndexes == null) {
                index();
            }
            if (sourceTail != null && emittedTail != null && emittedMark.getIndex() >= emittedTail.index()) {
                return inTail(emittedMark);
            }
            int position = Arrays.binarySearch(emittedIndexes, emittedMark.getIndex());
            int floor = position >= 0 ? lastWithIndex(position) : -position - 2;
            if (floor < 0) {
                return emittedMark;
            }
            return new Position(sourcePoints[floor * 3], sourcePoints[floor * 3 + 1], sourcePoints[floor * 3 + 2]).toMark();
        }

        private Mark inTail(Mark emittedMark) {
            boolean firstTailLine = emittedMark.getLine() == emittedTail.line();
            return new Position(
                sourceTail.index() + emittedMark.getIndex() - emittedTail.index(),
                sourceTail.line() + emittedMark.getLine() - emittedTail.line(),
                firstTailLine ? sourceTail.column() + emittedMark.getColumn() - emittedTail.column() : emittedMark.getColumn()
            ).toMark();
        }

        private int lastWithIndex(int position) {
            int last = position;
            while (last + 1 < emittedIndexes.length && emittedIndexes[last + 1] == emittedIndexes[position]) {
                last++;
            }
            return last;
        }

        private void index() {
            String text = emitted;
            emitted = null;
            IntStream.Builder indexes = IntStream.builder();
            int entry = 0;
            try {
                for (Event event : new Yaml(loaderOptions()).parse(new StringReader(text))) {
                    if (event instanceof StreamEndEvent) {
                        emittedTail = Position.of(event.getStartMark());
                    }
                    byte kind = kindOf(event);
                    if (kind < 0) {
                        continue;
                    }
                    if (entry >= kinds.length || kinds[entry++] != kind) {
                        emittedIndexes = new int[0];
                        return;
                    }
                    if (kind != CLOSING) {
                        indexes.add(event.getStartMark().getIndex());
                    }
                    if (kind != OPENING) {
                        indexes.add(event.getEndMark().getIndex());
                    }
                }
            } catch (YAMLException e) {
                emittedIndexes = new int[0];
                return;
            }
            emittedIndexes = entry == kinds.length ? indexes.build().toArray() : new int[0];
        }

        private static byte kindOf(Event event) {
            if (event instanceof ScalarEvent) {
                return SCALAR;
            }
            if (event instanceof CollectionStartEvent) {
                return OPENING;
            }
            if (event instanceof CollectionEndEvent) {
                return CLOSING;
            }
            return -1;
        }

        private static void walk(Node node, ByteArrayOutputStream kinds, IntStream.Builder points) {
            if (node instanceof ScalarNode) {
                kinds.write(SCALAR);
                addPoint(points, node.getStartMark());
                addPoint(points, node.getEndMark());
                return;
            }
            kinds.write(OPENING);
            addPoint(points, node.getStartMark());
            if (node instanceof SequenceNode sequence) {
                sequence.getValue().forEach(item -> walk(item, kinds, points));
            } else if (node instanceof MappingNode mapping) {
                mapping.getValue().forEach(tuple -> {
                    walk(tuple.getKeyNode(), kinds, points);
                    walk(tuple.getValueNode(), kinds, points);
                });
            }
            kinds.write(CLOSING);
            addPoint(points, node.getEndMark());
        }

        private static void addPoint(IntStream.Builder points, Mark mark) {
            points.add(mark.getIndex()).add(mark.getLine()).add(mark.getColumn());
        }
    }

    private static final class AnchorSyntaxGuard extends Reader {
        private final Reader delegate;
        private final char[] buffer = new char[8192];
        private final StringBuilder line = new StringBuilder();
        private final StringBuilder checked = new StringBuilder();
        private int served;
        private boolean ended;

        AnchorSyntaxGuard(Reader delegate, String partialLine) {
            this.delegate = delegate;
            line.append(partialLine);
        }

        @Override
        public int read(char[] chars, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            while (served == checked.length()) {
                checked.setLength(0);
                served = 0;
                if (ended) {
                    return -1;
                }
                fill();
            }
            int count = Math.min(length, checked.length() - served);
            checked.getChars(served, served + count, chars, offset);
            served += count;
            return count;
        }

        private void fill() throws IOException {
            int read = delegate.read(buffer);
            if (read == -1) {
                release();
                ended = true;
                return;
            }
            for (int i = 0; i < read; i++) {
                char c = buffer[i];
                line.append(c);
                if (c == '\n' || c == '\r') {
                    release();
                } else if (line.length() > MAX_CODE_POINTS) {
                    throw new StreamConstraintsException(
                        "The YAML content has a line longer than %d characters. Reduce the size of the content.".formatted(MAX_CODE_POINTS)
                    );
                }
            }
        }

        private void release() throws StreamConstraintsException {
            rejectAnchorSyntax(line);
            checked.append(line);
            line.setLength(0);
        }

        @Override
        public void close() throws IOException {
            delegate.close();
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
            if (counted && ++nodes > MAX_EXPANDED_NODES) {
                throw new StreamConstraintsException(
                    "The YAML document expands to more than %d nodes after resolving aliases and merge keys. Reduce the use of anchors, aliases and merge keys.".formatted(MAX_EXPANDED_NODES)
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
                throw parseException(
                    "The YAML anchor '%s' references itself: recursive aliases are not supported.".formatted(node.getAnchor()),
                    node.getStartMark(),
                    null
                );
            }
            try {
                if (node instanceof SequenceNode sequence) {
                    List<Node> items = new ArrayList<>(sequence.getValue().size());
                    for (Node item : sequence.getValue()) {
                        items.add(asValue(copy(item, depth + 1, counted)));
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
            int mergePosition = -1;
            for (NodeTuple tuple : mapping.getValue()) {
                Node key = tuple.getKeyNode();
                if (isMergeKey(key)) {
                    if (mergePosition >= 0) {
                        throw parseException(
                            "The mapping has more than one merge key '<<'. Use a single merge key with a sequence of mappings.",
                            key.getStartMark(),
                            null
                        );
                    }
                    mergePosition = own.size();
                    expanded = true;
                    collectMergeSources(key, tuple.getValueNode(), depth, viaAlias, mergeSources);
                } else {
                    Node copiedKey = copy(key, depth + 1, viaAlias);
                    own.add(new NodeTuple(copiedKey, asValue(copy(tuple.getValueNode(), depth + 1, viaAlias))));
                }
            }
            if (mergeSources.isEmpty()) {
                return own;
            }

            Set<String> taken = new HashSet<>();
            own.forEach(tuple -> addKeyIdentity(taken, tuple));
            List<NodeTuple> result = new ArrayList<>(own.subList(0, mergePosition));
            for (MappingNode source : mergeSources) {
                Set<String> sourceKeys = new HashSet<>();
                for (NodeTuple tuple : source.getValue()) {
                    if (isTaken(taken, tuple)) {
                        continue;
                    }
                    addKeyIdentity(sourceKeys, tuple);
                    result.add(tuple);
                }
                taken.addAll(sourceKeys);
            }
            result.addAll(own.subList(mergePosition, own.size()));
            return result;
        }

        private void collectMergeSources(Node key, Node value, int depth, boolean viaAlias, List<MappingNode> sources) throws JsonProcessingException {
            if (value instanceof MappingNode) {
                sources.add((MappingNode) copy(value, depth + 1, viaAlias));
            } else if (value instanceof SequenceNode sequence) {
                for (Node item : sequence.getValue()) {
                    if (!(item instanceof MappingNode)) {
                        throw invalidMerge(key);
                    }
                    sources.add((MappingNode) copy(item, depth + 1, viaAlias));
                }
            } else {
                throw invalidMerge(key);
            }
        }

        private static boolean isMergeKey(Node key) {
            return key instanceof ScalarNode scalar
                && Tag.MERGE.equals(scalar.getTag())
                && MERGE_KEY.equals(scalar.getValue())
                && scalar.getScalarStyle() == DumperOptions.ScalarStyle.PLAIN;
        }

        private static Node asValue(Node node) {
            if (node instanceof ScalarNode scalar && Tag.NULL.equals(scalar.getTag()) && scalar.getValue().isEmpty()) {
                return new ScalarNode(Tag.NULL, NULL_VALUE, scalar.getStartMark(), scalar.getEndMark(), DumperOptions.ScalarStyle.PLAIN);
            }
            return node;
        }

        private static boolean isTaken(Set<String> taken, NodeTuple tuple) {
            return tuple.getKeyNode() instanceof ScalarNode scalar && taken.contains(scalar.getValue());
        }

        private static void addKeyIdentity(Set<String> taken, NodeTuple tuple) {
            if (tuple.getKeyNode() instanceof ScalarNode scalar) {
                taken.add(scalar.getValue());
            }
        }

        private static JsonProcessingException invalidMerge(Node key) {
            return parseException("Invalid merge key '<<': it must reference a mapping or a sequence of mappings.", key.getStartMark(), null);
        }
    }
}
