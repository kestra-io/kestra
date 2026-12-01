package io.kestra.core.serializers;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.error.Mark;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.ObjectCodec;
import com.fasterxml.jackson.core.io.IOContext;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactoryBuilder;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;

final class AliasExpandingYamlFactory extends YAMLFactory {
    private static final long serialVersionUID = 1L;

    AliasExpandingYamlFactory(YAMLFactoryBuilder builder) {
        super(builder);
    }

    private AliasExpandingYamlFactory(AliasExpandingYamlFactory source) {
        super(source, null);
    }

    @Override
    public YAMLFactory copy() {
        return new AliasExpandingYamlFactory(this);
    }

    @Override
    public YAMLParser createParser(String content) throws IOException {
        if (_inputDecorator != null) {
            return super.createParser(content);
        }
        YamlAliasExpander.ExpandedYaml expanded = YamlAliasExpander.expand(content);
        return newParser(expanded, _createContext(_createContentReference(new StringReader(content)), true));
    }

    @Override
    protected YAMLParser _createParser(InputStream in, IOContext ctxt) throws IOException {
        return newParser(YamlAliasExpander.expand(_createReader(in, null, ctxt), shouldCloseSource(ctxt)), ctxt);
    }

    @Override
    protected YAMLParser _createParser(Reader r, IOContext ctxt) throws IOException {
        return newParser(YamlAliasExpander.expand(r, shouldCloseSource(ctxt)), ctxt);
    }

    @Override
    protected YAMLParser _createParser(char[] data, int offset, int len, IOContext ctxt, boolean recyclable) throws IOException {
        return newParser(YamlAliasExpander.expand(new String(data, offset, len)), ctxt);
    }

    @Override
    protected YAMLParser _createParser(byte[] data, int offset, int len, IOContext ctxt) throws IOException {
        return newParser(YamlAliasExpander.expand(_createReader(data, offset, len, null, ctxt), false), ctxt);
    }

    private YAMLParser newParser(YamlAliasExpander.ExpandedYaml expanded, IOContext ctxt) throws IOException {
        if (expanded.sourceLocations() == null) {
            return super._createParser(expanded.reader(), ctxt);
        }
        return new SourceMappedYamlParser(ctxt, _parserFeatures, _yamlParserFeatures, _loaderOptions, _objectCodec, expanded.reader(), expanded.sourceLocations());
    }

    private boolean shouldCloseSource(IOContext ctxt) {
        return ctxt.isResourceManaged() || isEnabled(JsonParser.Feature.AUTO_CLOSE_SOURCE);
    }

    private static final class SourceMappedYamlParser extends YAMLParser {
        private final YamlAliasExpander.SourceLocations sourceLocations;

        SourceMappedYamlParser(IOContext ctxt, int parserFeatures, int yamlFeatures, LoaderOptions loaderOptions, ObjectCodec codec, Reader reader, YamlAliasExpander.SourceLocations sourceLocations) {
            super(ctxt, parserFeatures, yamlFeatures, loaderOptions, codec, reader);
            this.sourceLocations = sourceLocations;
        }

        @Override
        protected JsonLocation _locationFor(Mark mark) {
            return super._locationFor(mark == null ? null : sourceLocations.toSource(mark));
        }
    }
}
