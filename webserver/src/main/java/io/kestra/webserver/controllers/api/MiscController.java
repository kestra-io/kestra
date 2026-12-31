package io.kestra.webserver.controllers.api;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.contexts.configuration.SystemFlowsConfiguration;
import io.kestra.core.exceptions.ValidationErrorException;
import io.kestra.core.models.collectors.ExecutionUsage;
import io.kestra.core.models.collectors.FlowUsage;
import io.kestra.core.plugins.PluginAutoInstallService;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.reporter.Reportable;
import io.kestra.core.reporter.UsageReportConfig;
import io.kestra.core.reporter.reports.FeatureUsageReport;
import io.kestra.core.runners.pebble.PebbleExpressionService;
import io.kestra.core.runners.pebble.PebbleFunction;
import io.kestra.core.services.InstanceService;
import io.kestra.core.services.VersionService;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.EditionProvider;
import io.kestra.core.utils.VersionProvider;
import io.kestra.mcp.PlatformMcpServerProvider;
import io.kestra.webserver.annotation.PreAuthRoute;
import io.kestra.webserver.configuration.CookiesConfiguration;
import io.kestra.webserver.services.BasicAuthCredentials;
import io.kestra.webserver.services.BasicAuthService;
import io.kestra.webserver.services.NamespaceTreeService;
import io.kestra.webserver.services.ai.AiServiceManager;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.SameSite;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Value;
import lombok.experimental.SuperBuilder;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Controller("/api/v1")
public class MiscController {
    /** The longest rolling window, in days, the usage figures can cover. */
    public static final int MAX_USAGE_DAYS = 30;

    @Inject
    protected ApplicationContext applicationContext;

    @Inject
    VersionProvider versionProvider;

    @Inject
    InstanceService instanceService;

    @Inject
    VersionService versionService;

    @Inject
    FeatureUsageReport featureUsageReport;

    @Inject
    TenantService tenantService;

    @Inject
    NamespaceTreeService namespaceTreeService;

    @Inject
    Optional<BasicAuthService> basicAuthService = Optional.empty();

    @Inject
    Optional<AiServiceManager> aiServiceManager = Optional.empty();

    @Inject
    SystemFlowsConfiguration systemFlowsConfiguration;

    @Inject
    CookiesConfiguration cookiesConfiguration;

    @io.micronaut.context.annotation.Value("${kestra.ui.charts.default-duration:P30D}")
    private String chartDefaultDuration;

    @io.micronaut.context.annotation.Value("${kestra.flowTemplate:}")
    private String flowTemplate;

    @Inject
    private UsageReportConfig usageReportConfig;

    @io.micronaut.context.annotation.Value("${kestra.ui-anonymous-usage-report.enabled:false}")
    protected Boolean isUiAnonymousUsageEnabled;

    @io.micronaut.context.annotation.Value("${kestra.environment.name}")
    @Nullable
    protected String environmentName;

    @io.micronaut.context.annotation.Value("${kestra.environment.color}")
    @Nullable
    protected String environmentColor;

    @io.micronaut.context.annotation.Value("${kestra.url}")
    @Nullable
    protected String kestraUrl;

    @io.micronaut.context.annotation.Value("${kestra.server.preview.initial-rows:100}")
    private Integer initialPreviewRows;

    @io.micronaut.context.annotation.Value("${kestra.server.preview.max-rows:5000}")
    private Integer maxPreviewRows;

    @io.micronaut.context.annotation.Value("${kestra.hidden-labels.prefixes:}")
    private List<String> hiddenLabelsPrefixes;

    @io.micronaut.context.annotation.Value("${kestra.queue.type}")
    @Nullable
    protected String queueType;

    @Inject
    private PluginRegistry pluginRegistry;

    @Inject
    private PluginAutoInstallService pluginAutoInstallService;

    @Inject
    private PebbleExpressionService pebbleExpressionService;

    @Inject
    protected EditionProvider editionProvider;

    @Get("/configs")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(
        tags = { "Misc" }, summary = "Retrieve the instance configuration.",
        description = "Requires authentication; see /configs/login for the public, unauthenticated subset used by the login page."
    )
    public Configuration getConfiguration() throws JsonProcessingException { // JsonProcessingException might be thrown in EE
        Configuration.ConfigurationBuilder<?, ?> builder = Configuration
            .builder()
            .uuid(instanceService.fetch())
            .edition(editionProvider.get())
            .version(versionProvider.getVersion())
            .commitId(versionProvider.getRevision())
            .commitDate(versionProvider.getDate())
            .versionUpgrade(versionService.pendingUpgradeNotice().orElse(null))
            .isCustomDashboardsEnabled(this.isCustomDashboardsEnabled())
            .isAnonymousUsageEnabled(this.usageReportConfig.enabled())
            .isUiAnonymousUsageEnabled(this.isUiAnonymousUsageEnabled)
            .preview(
                Preview.builder()
                    .initial(this.initialPreviewRows)
                    .max(this.maxPreviewRows)
                    .build()
            )
            .isAiEnabled(applicationContext.containsBean(AiController.class))
            .isPluginEndpointsEnabled(applicationContext.containsBean(PluginEndpointController.class))
            .isMcpServerEnabled(applicationContext.containsBean(PlatformMcpServerProvider.class))
            .isAiApiKeyConfigured(aiServiceManager.map(AiServiceManager::hasConfiguredProvider).orElse(false))
            .isBasicAuthInitialized(isBasicAuthInitialized())
            .isBasicAuthManagedByConfig(basicAuthService.map(BasicAuthService::isManagedByConfig).orElse(false))
            .systemNamespace(systemFlowsConfiguration.namespace())
            .hiddenLabelsPrefixes(hiddenLabelsPrefixes)
            .url(kestraUrl)
            .pluginsHash(pluginRegistry.hash())
            .chartDefaultDuration(this.chartDefaultDuration)
            .flowTemplate(this.flowTemplate)
            .isPluginAutoInstallEnabled(pluginAutoInstallService.isEnabled());

        if (this.environmentName != null || this.environmentColor != null) {
            builder.environment(
                Environment.builder()
                    .name(this.environmentName)
                    .color(this.environmentColor)
                    .build()
            );
        }

        return builder.build();
    }

    @Get("/configs/login")
    @ExecuteOn(TaskExecutors.IO)
    @PreAuthRoute
    @Operation(
        tags = { "Misc" }, summary = "Retrieve the configuration required by the login page.",
        description = "Public endpoint available to unauthenticated users; exposes only what the login/setup UI needs."
    )
    public LoginConfiguration getLoginConfiguration() {
        return new LoginConfiguration(isBasicAuthInitialized());
    }

    private boolean isBasicAuthInitialized() {
        return basicAuthService.map(BasicAuthService::isBasicAuthInitialized).orElse(false);
    }

    /**
     * Whether the instance can store dashboards of the user's own. Enterprise-only, so this edition
     * always answers {@code false} and the UI falls back to the dashboards bundled with it.
     */
    protected boolean isCustomDashboardsEnabled() {
        return false;
    }

    @Get("/{tenant}/usages/all")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Misc" }, summary = "Retrieve instance usage information")
    public ApiUsage getUsages(
        @Parameter(description = "The rolling window, in days, the execution figures cover") @QueryValue(defaultValue = "1") @Min(1) @Max(MAX_USAGE_DAYS) int days) {
        String tenantId = tenantService.resolveTenant();
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        ZonedDateTime firstDay = now.truncatedTo(ChronoUnit.DAYS).minusDays(days - 1L);
        FeatureUsageReport.UsageEvent event = featureUsageReport.report(now.toInstant(), Reportable.TimeInterval.of(firstDay, now), tenantId);
        return ApiUsage.builder()
            .flows(event.getFlows())
            .executions(event.getExecutions())
            .namespacesTreeCount(namespaceTreeService.countUserNamespaces(tenantId))
            .build();
    }

    @Post(uri = "/{tenant}/basicAuth")
    @ExecuteOn(TaskExecutors.IO)
    @PreAuthRoute
    @Operation(
        tags = { "Misc" }, summary = "Configure basic authentication for the instance.",
        description = "Sets up basic authentication credentials. Once credentials already exist, the request must also carry the current password. Rejected when the credentials are set in the configuration file."
    )
    public MutableHttpResponse<?> createBasicAuth(
        HttpRequest<?> request,
        @RequestBody @Valid @Body BasicAuthCredentials basicAuthCredentials) {
        BasicAuthService service = basicAuthService
            .orElseThrow(() -> new IllegalStateException("basicAuthService bean is required in OSS"));

        if (service.isManagedByConfig()) {
            throw new ValidationErrorException(List.of(
                "Basic Authentication credentials are managed in the configuration file and cannot be changed from the API."
            ));
        }

        // Being authenticated is not enough to prove the caller still knows the *current*
        // password: isAuthenticated() caches verified tokens, so a password already rotated on
        // another webserver node sharing this settings store can still pass it here. Re-checking
        // directly against the stored credentials closes that window.
        if (service.isBasicAuthInitialized() && !service.validateCurrentPassword(basicAuthCredentials.getCurrentPassword())) {
            throw new ValidationErrorException(List.of(
                "The current password is required and must be correct to change Basic Authentication credentials."
            ));
        }

        service.save(basicAuthCredentials);

        // Log the caller in immediately: they just proved they know these credentials by submitting them.
        return HttpResponse.noContent()
            .cookie(authCookie(request, basicAuthCredentials.getUsername(), basicAuthCredentials.getPassword()))
            .cookie(authFlagCookie(request));
    }

    @Get("/basicAuthValidationErrors")
    @ExecuteOn(TaskExecutors.IO)
    @PreAuthRoute
    @Operation(tags = { "Misc" }, summary = "Retrieve the instance configuration.", description = "Global endpoint available to all users.")
    public List<String> getBasicAuthConfigErrors() {
        return basicAuthService
            .orElseThrow(() -> new IllegalStateException("basicAuthService bean is required in OSS"))
            .validationErrors();
    }

    @Post("/login")
    @ExecuteOn(TaskExecutors.IO)
    @PreAuthRoute
    @Operation(
        tags = { "Misc" }, summary = "Authenticate with basic auth credentials.",
        description = "On success, issues an HttpOnly session cookie holding the credentials, plus a non-HttpOnly flag cookie the UI reads to know it is logged in."
    )
    public MutableHttpResponse<?> login(HttpRequest<?> request, @Body LoginRequest loginRequest) {
        BasicAuthService service = basicAuthService
            .orElseThrow(() -> new IllegalStateException("basicAuthService bean is required in OSS"));

        String username = loginRequest.username() == null ? null : loginRequest.username().trim();
        if (!service.validateCredentials(username, loginRequest.password())) {
            return HttpResponse.unauthorized();
        }

        return HttpResponse.noContent()
            .cookie(authCookie(request, username, loginRequest.password()))
            .cookie(authFlagCookie(request));
    }

    @Post("/logout")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Misc" }, summary = "Clear the basic auth session cookie.")
    public MutableHttpResponse<?> logout(HttpRequest<?> request) {
        boolean secure = cookiesConfiguration.isSecure(request);

        Cookie cookie = Cookie.of(BasicAuthService.BASIC_AUTH_COOKIE_NAME, "")
            .path("/")
            .httpOnly(true)
            .secure(secure)
            .sameSite(SameSite.Strict)
            .maxAge(0);

        Cookie flagCookie = Cookie.of(BasicAuthService.BASIC_AUTH_FLAG_COOKIE_NAME, "")
            .path("/")
            .httpOnly(false)
            .secure(secure)
            .sameSite(SameSite.Strict)
            .maxAge(0);

        return HttpResponse.noContent().cookie(cookie).cookie(flagCookie);
    }

    private Cookie authCookie(HttpRequest<?> request, String username, String password) {
        return Cookie.of(BasicAuthService.BASIC_AUTH_COOKIE_NAME, BasicAuthService.encodeToken(username, password))
            .path("/")
            .httpOnly(true)
            .secure(cookiesConfiguration.isSecure(request))
            .sameSite(SameSite.Strict);
    }

    private Cookie authFlagCookie(HttpRequest<?> request) {
        return Cookie.of(BasicAuthService.BASIC_AUTH_FLAG_COOKIE_NAME, "true")
            .path("/")
            .httpOnly(false)
            .secure(cookiesConfiguration.isSecure(request))
            .sameSite(SameSite.Strict);
    }

    public record LoginRequest(String username, String password) {
    }

    @Get("/pebble/filters")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Misc" }, summary = "Retrieve the list of available Pebble expression filters.")
    public List<String> getExpressionFilters() {
        return pebbleExpressionService.filters();
    }

    @Get("/pebble/functions")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Misc" }, summary = "Retrieve the available Pebble expression functions with their arguments and defaults.")
    public List<PebbleFunction> getExpressionFunctions() {
        return pebbleExpressionService.functions();
    }

    @Getter
    @NoArgsConstructor
    @SuperBuilder(toBuilder = true)
    public static class Configuration {
        String uuid;

        String version;

        EditionProvider.Edition edition;

        String commitId;

        String chartDefaultDuration;

        String flowTemplate;

        ZonedDateTime commitDate;

        VersionService.VersionUpgrade versionUpgrade;

        @JsonInclude
        Boolean isCustomDashboardsEnabled;

        @JsonInclude
        Boolean isAnonymousUsageEnabled;

        @JsonInclude
        Boolean isUiAnonymousUsageEnabled;

        Environment environment;

        String url;

        Preview preview;

        String systemNamespace;

        List<String> hiddenLabelsPrefixes;

        Boolean isAiEnabled;

        Boolean isAiApiKeyConfigured;

        Boolean isBasicAuthInitialized;

        Boolean isBasicAuthManagedByConfig;

        Long pluginsHash;

        Boolean isPluginAutoInstallEnabled;

        @JsonInclude
        Boolean isPluginEndpointsEnabled;

        Boolean isMcpServerEnabled;
    }

    @Value
    @Builder(toBuilder = true)
    public static class Environment {
        String name;
        String color;
    }

    @Value
    @Builder(toBuilder = true)
    public static class Preview {
        Integer initial;
        Integer max;
    }

    @SuperBuilder(toBuilder = true)
    @Getter
    public static class ApiUsage {
        private FlowUsage flows;
        private ExecutionUsage executions;
        private Long namespacesTreeCount;
    }

    /**
     * Minimal configuration exposed to unauthenticated callers for the login/setup UI.
     */
    public record LoginConfiguration(@JsonInclude Boolean isBasicAuthInitialized) {
    }
}
