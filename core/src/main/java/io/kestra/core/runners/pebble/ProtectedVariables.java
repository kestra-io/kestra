package io.kestra.core.runners.pebble;

import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.kestra.core.runners.RunVariables;
import io.kestra.core.runners.VariableRenderer;

import io.pebbletemplates.pebble.error.ParserException;
import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.extension.NodeVisitor;
import io.pebbletemplates.pebble.lexer.Token;
import io.pebbletemplates.pebble.node.ForNode;
import io.pebbletemplates.pebble.node.MacroNode;
import io.pebbletemplates.pebble.node.NamedArgumentNode;
import io.pebbletemplates.pebble.node.RenderableNode;
import io.pebbletemplates.pebble.node.SetNode;
import io.pebbletemplates.pebble.node.expression.Expression;
import io.pebbletemplates.pebble.parser.Parser;
import io.pebbletemplates.pebble.template.EvaluationContextImpl;
import io.pebbletemplates.pebble.template.Macro;
import io.pebbletemplates.pebble.template.PebbleTemplateImpl;
import io.pebbletemplates.pebble.tokenParser.ForTokenParser;
import io.pebbletemplates.pebble.tokenParser.MacroTokenParser;
import io.pebbletemplates.pebble.tokenParser.SetTokenParser;

/**
 * Variables that describe the execution context: functions trust them to know which tenant, namespace, flow or
 * execution they act for, so an expression must never redefine them with a {@code for}, {@code set} or {@code macro}.
 */
public final class ProtectedVariables {
    static final Set<String> NAMES = Set.of(
        "flow",
        "execution",
        "task",
        "taskrun",
        "trigger",
        "inputs",
        "outputs",
        "tasks",
        "labels",
        "files",
        "envs",
        "globals",
        "kestra",
        RunVariables.SECRET_CONSUMER_VARIABLE_NAME,
        VariableRenderer.RENDER_DEPTH_VAR
    );

    private ProtectedVariables() {
    }

    private static void checkNotProtected(String name, Token token, Parser parser) {
        if (NAMES.contains(name)) {
            throw new ParserException(null, errorMessage(name), token.getLineNumber(), parser.getStream().getFilename());
        }
    }

    private static String errorMessage(String name) {
        return "The variable '%s' is provided by Kestra and cannot be redefined in an expression.".formatted(name);
    }

    static final class ProtectedForTokenParser extends ForTokenParser {
        @Override
        public RenderableNode parse(Token token, Parser parser) {
            ForNode node = (ForNode) super.parse(token, parser);
            checkNotProtected(node.getIterationVariable(), token, parser);
            return new BudgetedForNode(node);
        }
    }

    static final class ProtectedSetTokenParser extends SetTokenParser {
        @Override
        public RenderableNode parse(Token token, Parser parser) {
            SetNode node = (SetNode) super.parse(token, parser);
            checkNotProtected(node.getName(), token, parser);
            // String interpolation builds its concatenation directly, outside the operators charged by RenderBudgetExtension.
            return new SetNode(node.getLineNumber(), node.getName(), new ChargedExpression(node.getValue()));
        }
    }

    static final class ProtectedMacroTokenParser extends MacroTokenParser {
        @Override
        public RenderableNode parse(Token token, Parser parser) {
            MacroNode node = (MacroNode) super.parse(token, parser);
            for (NamedArgumentNode argument : node.getArgs().getNamedArgs()) {
                checkNotProtected(argument.getName(), token, parser);
            }
            return new ProtectedMacroNode(node);
        }
    }

    // A macro declared without arguments accepts any named argument at the call site, so the call is checked too.
    private static final class ProtectedMacroNode extends MacroNode {
        private ProtectedMacroNode(MacroNode node) {
            super(node.getName(), node.getArgs(), node.getBody());
        }

        @Override
        public Macro getMacro() {
            Macro macro = super.getMacro();
            return new Macro() {
                @Override
                public List<String> getArgumentNames() {
                    return macro.getArgumentNames();
                }

                @Override
                public String getName() {
                    return macro.getName();
                }

                @Override
                public String call(PebbleTemplateImpl self, EvaluationContextImpl context, Map<String, Object> args) {
                    args.keySet().stream()
                        .filter(NAMES::contains)
                        .findFirst()
                        .ifPresent(name -> {
                            throw new PebbleException(null, errorMessage(name), null, self.getName());
                        });
                    // A macro builds its output in a writer of its own, and its arguments may come from string interpolation.
                    RenderBudget.chargeAllIfNotJustCharged(args.values());
                    return RenderBudget.charge(macro.call(self, context, args));
                }
            };
        }
    }

    private record ChargedExpression(Expression<?> delegate) implements Expression<Object> {
        @Override
        public Object evaluate(PebbleTemplateImpl self, EvaluationContextImpl context) {
            return RenderBudget.chargeIfNotJustCharged(delegate.evaluate(self, context));
        }

        @Override
        public int getLineNumber() {
            return delegate.getLineNumber();
        }

        @Override
        public void accept(NodeVisitor visitor) {
            delegate.accept(visitor);
        }
    }

    // Only the buffer of a macro or a filter tag is charged: the output of the render itself has no size limit on this branch.
    private static final class BudgetedForNode extends ForNode {
        private BudgetedForNode(ForNode node) {
            super(node.getLineNumber(), node.getIterationVariable(), node.getIterable(), node.getBody(), node.getElseBody());
        }

        @Override
        public void render(PebbleTemplateImpl self, Writer writer, EvaluationContextImpl context) throws IOException {
            boolean bounded = writer instanceof OutputWriter || writer instanceof ChargingWriter;
            super.render(self, bounded ? writer : new ChargingWriter(writer), context);
        }
    }

    private static final class ChargingWriter extends Writer {
        private final Writer delegate;

        private ChargingWriter(Writer delegate) {
            this.delegate = delegate;
        }

        @Override
        public void write(char[] buffer, int offset, int length) throws IOException {
            RenderBudget.chargeSize(length);
            delegate.write(buffer, offset, length);
        }

        @Override
        public void write(String value, int offset, int length) throws IOException {
            RenderBudget.chargeSize(length);
            delegate.write(value, offset, length);
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
