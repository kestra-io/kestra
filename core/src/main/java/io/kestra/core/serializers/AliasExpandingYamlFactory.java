package io.kestra.core.serializers;

import java.io.CharArrayReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;

import com.fasterxml.jackson.core.JsonParser;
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
    protected YAMLParser _createParser(InputStream in, IOContext ctxt) throws IOException {
        return super._createParser(YamlAliasExpander.expand(_createReader(in, null, ctxt), shouldCloseSource(ctxt)), ctxt);
    }

    @Override
    protected YAMLParser _createParser(Reader r, IOContext ctxt) throws IOException {
        return super._createParser(YamlAliasExpander.expand(r, shouldCloseSource(ctxt)), ctxt);
    }

    @Override
    protected YAMLParser _createParser(char[] data, int offset, int len, IOContext ctxt, boolean recyclable) throws IOException {
        return super._createParser(YamlAliasExpander.expand(new CharArrayReader(data, offset, len), false), ctxt);
    }

    @Override
    protected YAMLParser _createParser(byte[] data, int offset, int len, IOContext ctxt) throws IOException {
        return super._createParser(YamlAliasExpander.expand(_createReader(data, offset, len, null, ctxt), false), ctxt);
    }

    private boolean shouldCloseSource(IOContext ctxt) {
        return ctxt.isResourceManaged() || isEnabled(JsonParser.Feature.AUTO_CLOSE_SOURCE);
    }
}
