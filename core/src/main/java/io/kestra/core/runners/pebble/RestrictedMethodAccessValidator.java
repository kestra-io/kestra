package io.kestra.core.runners.pebble;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Path;
import java.util.Locale;

import io.pebbletemplates.pebble.attributes.methodaccess.BlacklistMethodAccessValidator;
import io.pebbletemplates.pebble.attributes.methodaccess.MethodAccessValidator;
import io.pebbletemplates.pebble.template.PebbleTemplate;

/**
 * Denies the methods denied by Pebble's {@link BlacklistMethodAccessValidator}, and the methods that would let an
 * expression do I/O without going through Kestra's functions, reach Pebble's internals or change the state of the JVM.
 */
final class RestrictedMethodAccessValidator implements MethodAccessValidator {
    private final MethodAccessValidator delegate = new BlacklistMethodAccessValidator();

    @Override
    public boolean isMethodAccessAllowed(Object object, Method method) {
        boolean denied = switch (object) {
            case URL ignored -> true;
            case URLConnection ignored -> true;
            case InputStream ignored -> true;
            case OutputStream ignored -> true;
            case Reader ignored -> true;
            case Writer ignored -> true;
            case File ignored -> true;
            case Path ignored -> true;
            case ClassLoader ignored -> true;
            case PebbleTemplate ignored -> true;
            case Locale ignored -> "setDefault".equals(method.getName());
            case URI ignored -> "toURL".equals(method.getName());
            default -> false;
        };
        return !denied && delegate.isMethodAccessAllowed(object, method);
    }
}
