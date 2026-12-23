package io.kestra.core.runners.configuration;

import java.util.List;

import io.micronaut.context.annotation.ConfigurationProperties;
import lombok.Getter;

@Getter
@ConfigurationProperties("kestra.variables")
public class VariableConfiguration {
    public static final int DEFAULT_MAX_RENDER_DEPTH = 16;
    public static final long DEFAULT_MAX_OUTPUT_SIZE = 10 * 1024 * 1024L; // 10 MiB
    public static final long DEFAULT_MAX_COMPUTED_SIZE = 100 * 1024 * 1024L;

    public VariableConfiguration() {
        this.cacheEnabled = true;
        this.cacheSize = 1000;
        this.recursiveRendering = false;
        this.maxRenderDepth = DEFAULT_MAX_RENDER_DEPTH;
        this.maxOutputSize = DEFAULT_MAX_OUTPUT_SIZE;
        this.maxComputedSize = DEFAULT_MAX_COMPUTED_SIZE;
        this.maxComputedSizeAction = RenderLimitAction.FAIL;
        this.redactedEnvVars = List.of(
            "KESTRA_PLUGINS_PATH", "KESTRA_CONFIGURATION_PATH", "KESTRA_CONFIGURATION", "KESTRA_JAVA_OPTS"
        );
    }

    Boolean cacheEnabled;
    Integer cacheSize;
    Boolean recursiveRendering;
    Integer maxRenderDepth;
    Long maxOutputSize;
    Long maxComputedSize;
    RenderLimitAction maxComputedSizeAction;
    List<String> redactedEnvVars;
}
