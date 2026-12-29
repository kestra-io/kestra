package io.kestra.core.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

public class PathUtil {
    public static String checkLeadingSlash(String path) {
        if (!path.startsWith("/")) {
            return "/" + path;
        }
        return path;

    }

    /**
     * Whether {@code path}, resolved against {@code baseDir}, stays inside it both lexically and once the
     * symbolic links of its existing part are followed. A missing {@code baseDir} or a dangling link is outside.
     */
    public static boolean isInside(Path baseDir, Path path) {
        Path base = baseDir.toAbsolutePath().normalize();
        Path target = base.resolve(path).toAbsolutePath().normalize();
        if (!target.startsWith(base)) {
            return false;
        }

        Path existing = target;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return false;
        }

        try {
            return existing.toRealPath().startsWith(base.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }
}
