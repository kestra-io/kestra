package io.kestra.core.http.client;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.client5.http.ContextBuilder;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.auth.*;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.ChainElement;
import org.apache.hc.client5.http.impl.DefaultAuthenticationStrategy;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.Timeout;

import com.fasterxml.jackson.core.type.TypeReference;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.HttpService;
import io.kestra.core.http.HttpSseEvent;
import io.kestra.core.http.client.apache.*;
import io.kestra.core.http.client.configurations.DigestAuthConfiguration;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.RetryUtils;

import io.micrometer.common.KeyValues;
import io.micrometer.core.instrument.binder.httpcomponents.hc5.ApacheHttpClientContext;
import io.micrometer.core.instrument.binder.httpcomponents.hc5.DefaultApacheHttpClientObservationConvention;
import io.micrometer.core.instrument.binder.httpcomponents.hc5.ObservationExecChainHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micronaut.http.MediaType;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class HttpClient implements Closeable {
    /**
     * Matches a {@code network/prefixLength} allow/deny-list entry, e.g. {@code 169.254.0.0/16}.
     */
    private static final Pattern CIDR_ENTRY = Pattern.compile("^(?:(https?)://)?([^/]+)/(\\d{1,3})$");
    private static final Pattern HOST_FORBIDDEN_CHARACTERS = Pattern.compile("[@/?#\\\\\\s]");
    private static final byte[] NAT64_PREFIX = {0, 0x64, (byte) 0xff, (byte) 0x9b, 0, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] IPV4_COMPATIBLE_PREFIX = new byte[12];
    private static final byte[] SIX_TO_FOUR_PREFIX = {0x20, 0x02};

    private transient CloseableHttpClient client;
    private transient BasicCredentialsProvider defaultCredentialsProvider;
    private boolean hasProxy;
    private final Set<String> systemProxyHosts = new HashSet<>();
    private final RunContext runContext;
    private final HttpConfiguration configuration;
    private ObservationRegistry observationRegistry;
    private static final Set<String> IDEMPOTENT_METHODS = Set.of("GET", "HEAD");

    @Builder
    public HttpClient(RunContext runContext, @Nullable HttpConfiguration configuration) throws IllegalVariableEvaluationException {
        this.runContext = runContext;
        this.configuration = configuration == null ? HttpConfiguration.builder().build() : configuration;
        if (runContext instanceof DefaultRunContext defaultRunContext) {
            this.observationRegistry = defaultRunContext.services().observationRegistry().orElse(null);
        }

        this.client = this.createClient();
    }

    private CloseableHttpClient createClient() throws IllegalVariableEvaluationException {
        if (this.client != null) {
            throw new IllegalStateException("Client has already been created");
        }

        org.apache.hc.client5.http.impl.classic.HttpClientBuilder builder = HttpClients.custom()
            .disableDefaultUserAgent()
            .setUserAgent("Kestra");

        // Advertise only gzip/deflate so the client never negotiates Brotli (Accept-Encoding: br).
        // HttpClient5 auto-detects brotli4j on the classpath (e.g. brought in by a plugin) and would
        // otherwise offer `br`, then fail with UnsatisfiedLinkError when the matching native artifact
        // is missing. Setting the header explicitly wins: ContentCompressionExec only adds its own
        // Accept-Encoding when the request has none, so gzip/deflate responses are still auto-decoded.
        builder.addRequestInterceptorFirst((request, entity, context) -> request.setHeader(HttpHeaders.ACCEPT_ENCODING, "gzip, x-gzip, deflate"));

        // Positioned right after REDIRECT so it re-runs on every hop RedirectExec follows, unlike a request interceptor which only runs once before the redirect loop starts.
        builder.addExecInterceptorAfter(
            ChainElement.REDIRECT.name(), "ssrf-guard",
            (request, scope, chain) -> {
                validateUri(HttpService.safeURI(request));
                validateHostHeader(request);
                return chain.proceed(request, scope);
            }
        );

        if (observationRegistry != null) {
            // micrometer, must be placed before the retry strategy (see https://docs.micrometer.io/micrometer/reference/reference/httpcomponents.html#_retry_strategy_considerations)
            builder.addExecInterceptorAfter(
                ChainElement.RETRY.name(), "micrometer",
                new ObservationExecChainHandler(observationRegistry, new CustomApacheHttpClientObservationConvention())
            );
        }

        // logger
        if (this.configuration.getLogs() != null && this.configuration.getLogs().length > 0) {
            if (
                ArrayUtils.contains(this.configuration.getLogs(), HttpConfiguration.LoggingType.REQUEST_HEADERS) ||
                    ArrayUtils.contains(this.configuration.getLogs(), HttpConfiguration.LoggingType.REQUEST_BODY)
            ) {
                builder.addRequestInterceptorLast(new LoggingRequestInterceptor(runContext.logger(), this.configuration.getLogs()));
            }

            if (
                ArrayUtils.contains(this.configuration.getLogs(), HttpConfiguration.LoggingType.RESPONSE_HEADERS) ||
                    ArrayUtils.contains(this.configuration.getLogs(), HttpConfiguration.LoggingType.RESPONSE_BODY)
            ) {
                builder.addResponseInterceptorLast(new LoggingResponseInterceptor(runContext.logger(), this.configuration.getLogs()));
            }
        }

        // Object dependencies
        PoolingHttpClientConnectionManagerBuilder connectionManagerBuilder = PoolingHttpClientConnectionManagerBuilder.create();
        ConnectionConfig.Builder connectionConfig = ConnectionConfig.custom();
        this.defaultCredentialsProvider = new BasicCredentialsProvider();

        // Timeout
        if (this.configuration.getTimeout() != null) {
            var connectTimeout = runContext.render(this.configuration.getTimeout().getConnectTimeout()).as(Duration.class);
            connectTimeout.ifPresent(duration -> connectionConfig.setConnectTimeout(Timeout.of(duration)));

            var readIdleTimeout = runContext.render(this.configuration.getTimeout().getReadIdleTimeout()).as(Duration.class);
            readIdleTimeout.ifPresent(duration -> connectionConfig.setSocketTimeout(Timeout.of(duration)));
        }

        // proxy
        if (this.configuration.getProxy() != null && configuration.getProxy().getAddress() != null) {
            String proxyAddress = runContext.render(configuration.getProxy().getAddress()).as(String.class).orElse(null);

            if (StringUtils.isNotEmpty(proxyAddress)) {
                this.hasProxy = true;
                int port = runContext.render(configuration.getProxy().getPort()).as(Integer.class)
                    .orElseThrow(() -> new IllegalArgumentException("A proxy port is required when a proxy address is set (options.proxy.port)."));
                validateProxy(proxyAddress, port);
                // Unresolved, so the name is resolved when connecting and goes through DeniedAddressDnsResolver.
                SocketAddress proxyAddr = InetSocketAddress.createUnresolved(proxyAddress, port);

                Proxy proxy = new Proxy(runContext.render(configuration.getProxy().getType()).as(Proxy.Type.class).orElse(null), proxyAddr);

                builder.setProxySelector(new ProxySelector() {
                    @Override
                    public void connectFailed(URI uri, SocketAddress sa, IOException e) {
                        /* ignore */
                    }

                    @Override
                    public List<Proxy> select(URI uri) {
                        return List.of(proxy);
                    }
                });

                if (this.configuration.getProxy().getUsername() != null && this.configuration.getProxy().getPassword() != null) {
                    builder.setProxyAuthenticationStrategy(new DefaultAuthenticationStrategy());

                    this.defaultCredentialsProvider.setCredentials(
                        new AuthScope(proxyAddress, port),
                        new UsernamePasswordCredentials(
                            runContext.render(this.configuration.getProxy().getUsername()).as(String.class).orElseThrow(),
                            runContext.render(this.configuration.getProxy().getPassword()).as(String.class).orElseThrow().toCharArray()
                        )
                    );
                }
            }
        }

        if (!this.hasProxy) {
            ProxySelector systemProxySelector = this.systemProxySelector();
            if (systemProxySelector != null) {
                builder.setProxySelector(systemProxySelector);
            }
        }

        connectionManagerBuilder.setDnsResolver(new DeniedAddressDnsResolver());

        // ssl
        if (this.configuration.getSsl() != null) {
            if (runContext.render(this.configuration.getSsl().getInsecureTrustAllCertificates()).as(Boolean.class).orElse(false)) {
                connectionManagerBuilder.setSSLSocketFactory(this.selfSignedConnectionSocketFactory());
            }
        }

        // auth
        if (this.configuration.getAuth() != null) {
            this.configuration.getAuth().configure(builder, runContext);
        }

        // root options
        if (!runContext.render(this.configuration.getFollowRedirects()).as(Boolean.class).orElseThrow()) {
            builder.disableRedirectHandling();
        }

        builder.addResponseInterceptorLast(new RunContextResponseInterceptor(this.runContext));

        // TCP Keep-Alive extended socket options (disabled for Windows compatibility)
        if (!runContext.render(this.configuration.getEnabledTcpExtendedKeepAlive()).as(Boolean.class).orElse(true)) {
            connectionManagerBuilder.setDefaultSocketConfig(
                SocketConfig.custom()
                    .setTcpKeepIdle(0)
                    .setTcpKeepInterval(0)
                    .setTcpKeepCount(0)
                    .build()
            );
        }

        // builder object
        connectionManagerBuilder.setDefaultConnectionConfig(connectionConfig.build());
        builder.setConnectionManager(connectionManagerBuilder.build());
        builder.setDefaultCredentialsProvider(this.defaultCredentialsProvider);

        this.client = builder.build();

        return client;
    }

    private SSLConnectionSocketFactory selfSignedConnectionSocketFactory() {
        try {
            SSLContext sslContext = SSLContexts
                .custom()
                .loadTrustMaterial(null, (chain, authType) -> true)
                .build();

            return new SSLConnectionSocketFactory(sslContext, new String[] {"TLSv1.3", "TLSv1.2"}, null, NoopHostnameVerifier.INSTANCE);
        } catch (NoSuchAlgorithmException | KeyStoreException | KeyManagementException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Send a request
     *
     * @param request the request
     * @param cls the class of the response
     * @param <T> the type of response expected
     * @return the response
     */
    public <T> HttpResponse<T> request(HttpRequest request, Class<T> cls) throws HttpClientException, IllegalVariableEvaluationException {
        boolean allowFailed = runContext.render(this.configuration.getAllowFailed()).as(Boolean.class).orElseThrow();
        List<Integer> allowedResponseCodes = this.configuration.getAllowedResponseCodes() != null ? runContext.render(this.configuration.getAllowedResponseCodes()).asList(Integer.class)
            : null;
        HttpClientContext httpClientContext = this.clientContext(request);

        return this.request(request, httpClientContext, r ->
        {
            this.throwIfResponseNotAllowed(r, httpClientContext, allowFailed, allowedResponseCodes);
            T body = bodyHandler(cls, r.getEntity());

            return HttpResponse.from(r, body, request, httpClientContext);
        });
    }

    /**
     * Send a request, getting the response with body as input stream
     *
     * @param request the request
     * @param consumer the consumer of the response
     * @return the response without the body
     */
    public HttpResponse<Void> request(HttpRequest request, Consumer<HttpResponse<InputStream>> consumer) throws HttpClientException, IllegalVariableEvaluationException {
        boolean allowFailed = runContext.render(this.configuration.getAllowFailed()).as(Boolean.class).orElseThrow();
        List<Integer> allowedResponseCodes = this.configuration.getAllowedResponseCodes() != null ? runContext.render(this.configuration.getAllowedResponseCodes()).asList(Integer.class)
            : null;
        HttpClientContext httpClientContext = this.clientContext(request);

        return this.request(request, httpClientContext, r ->
        {
            this.throwIfResponseNotAllowed(r, httpClientContext, allowFailed, allowedResponseCodes);
            HttpResponse<InputStream> from = HttpResponse.from(
                r,
                r.getEntity() != null ? r.getEntity().getContent() : null,
                request,
                httpClientContext
            );

            consumer.accept(from);

            return HttpResponse.from(r, null, request, httpClientContext);
        });
    }

    /**
     * Send a request and expect a json response
     *
     * @param request the request
     * @param <T> the type of response expected
     * @return the response
     */
    public <T> HttpResponse<T> request(HttpRequest request) throws HttpClientException, IllegalVariableEvaluationException {
        boolean allowFailed = runContext.render(this.configuration.getAllowFailed()).as(Boolean.class).orElseThrow();
        List<Integer> allowedResponseCodes = this.configuration.getAllowedResponseCodes() != null ? runContext.render(this.configuration.getAllowedResponseCodes()).asList(Integer.class)
            : null;
        HttpClientContext httpClientContext = this.clientContext(request);

        return this.request(request, httpClientContext, response ->
        {
            this.throwIfResponseNotAllowed(response, httpClientContext, allowFailed, allowedResponseCodes);
            T body = JacksonMapper.ofJson().readValue(response.getEntity().getContent(), new TypeReference<>() {
            });

            return HttpResponse.from(response, body, request, httpClientContext);
        });
    }

    /**
     * Send an SSE (Server-Sent Events) request and consume events with typed data.
     *
     * @param request the HTTP request
     * @param cls the class type for deserializing event data
     * @param eventConsumer consumer that processes each SSE event with typed data
     * @param <T> the type of data in the SSE events
     * @return the HTTP response without the body, as events are consumed through the eventConsumer
     */
    public <T> HttpResponse<Void> sseRequest(
        HttpRequest request,
        Class<T> cls,
        Consumer<HttpSseEvent<T>> eventConsumer) throws HttpClientException, IllegalVariableEvaluationException {
        HttpClientContext httpClientContext = this.clientContext(request);

        HttpClientResponseHandler<HttpResponse<Void>> responseHandler = response ->
        {

            parseSse(response.getEntity().getContent(), cls, eventConsumer);

            return HttpResponse.from(response, null, request, httpClientContext);
        };

        return this.request(request, httpClientContext, responseHandler);
    }

    private <T> void parseSse(InputStream inputStream, Class<T> cls, Consumer<HttpSseEvent<T>> eventConsumer) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            StringBuilder dataBuffer = new StringBuilder();
            boolean hasData = false;
            String eventId = null;
            String eventName = null;
            String comment = null;
            Duration retry = null;

            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    // Empty line: dispatch event if data was provided
                    if (hasData) {
                        // Per spec: remove the trailing newline from the data buffer
                        if (!dataBuffer.isEmpty() && dataBuffer.charAt(dataBuffer.length() - 1) == '\n') {
                            dataBuffer.setLength(dataBuffer.length() - 1);
                        }
                        sendSseData(cls, eventConsumer, dataBuffer, eventId, eventName, comment, retry);
                    }

                    // Reset for next event (even if no data was present)
                    dataBuffer.setLength(0);
                    hasData = false;
                    eventId = null;
                    eventName = null;
                    comment = null;
                    retry = null;
                    continue;
                }

                if (line.startsWith(":")) {
                    // Comment line - entire line starts with colon
                    comment = stripLeadingSpace(line.substring(1));
                    continue;
                }

                // Parse field name and value
                String fieldName;
                String fieldValue;
                int colonIndex = line.indexOf(':');
                if (colonIndex >= 0) {
                    fieldName = line.substring(0, colonIndex);
                    // Per spec: strip only a single leading space after the colon
                    fieldValue = stripLeadingSpace(line.substring(colonIndex + 1));
                } else {
                    // No colon: entire line is the field name, value is empty string
                    fieldName = line;
                    fieldValue = "";
                }

                switch (fieldName) {
                    case "data" -> {
                        hasData = true;
                        // Per spec: append value + newline to data buffer
                        dataBuffer.append(fieldValue).append('\n');
                    }
                    case "id" -> {
                        // Per spec: ignore if value contains NULL character
                        if (!fieldValue.contains("\0")) {
                            eventId = fieldValue;
                        }
                    }
                    case "event" -> eventName = fieldValue;
                    case "retry" -> {
                        // Per spec: only accept if value consists entirely of ASCII digits
                        if (!fieldValue.isEmpty() && fieldValue.chars().allMatch(c -> c >= '0' && c <= '9')) {
                            try {
                                retry = Duration.ofMillis(Long.parseLong(fieldValue));
                            } catch (NumberFormatException e) {
                                // Value overflows, ignore
                            }
                        }
                    }
                    default -> {
                        // Unknown field names are ignored per spec
                    }
                }
            }

            // Per spec: end of stream does NOT dispatch pending events
        }
    }

    /**
     * Strip a single leading U+0020 SPACE character, per SSE spec.
     */
    private static String stripLeadingSpace(String value) {
        if (!value.isEmpty() && value.charAt(0) == ' ') {
            return value.substring(1);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private <T> void sendSseData(
        Class<T> cls,
        Consumer<HttpSseEvent<T>> eventConsumer,
        StringBuilder dataBuffer,
        String eventId,
        String eventName,
        String comment,
        Duration retry) {
        String dataStr = dataBuffer.toString();
        T parsedData = null;

        if (!dataStr.isEmpty()) {
            try {
                StringEntity tempEntity = new StringEntity(dataStr, ContentType.APPLICATION_JSON);

                parsedData = bodyHandler(cls, tempEntity);
            } catch (Exception e) {
                if (String.class.isAssignableFrom(cls)) {
                    parsedData = (T) dataStr;
                } else {
                    runContext.logger().warn("Failed to parse SSE event data: {}", dataStr, e);
                }
            }
        }

        HttpSseEvent<T> event = HttpSseEvent.<T> builder()
            .data(parsedData)
            .id(eventId)
            .name(eventName)
            .comment(comment)
            .retry(retry)
            .build();

        if (eventConsumer != null) {
            eventConsumer.accept(event);
        }
    }

    private HttpClientContext clientContext(HttpRequest request) throws IllegalVariableEvaluationException {
        HttpClientContext httpClientContext = ContextBuilder.create().build();

        if (this.configuration.getAuth() instanceof DigestAuthConfiguration digestAuthConfiguration) {
            String username = runContext.render(digestAuthConfiguration.getUsername()).as(String.class).orElse(null);
            String password = runContext.render(digestAuthConfiguration.getPassword()).as(String.class).orElse(null);

            if (StringUtils.isEmpty(username) || password == null) {
                throw new IllegalArgumentException("Digest authentication requires both `username` and `password`.");
            }

            URI uri = request.getUri();
            if (uri == null || uri.getHost() == null) {
                throw new IllegalArgumentException("Digest authentication requires an absolute URI with a host.");
            }

            int port = uri.getPort() != -1 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
            AuthScope digestScope = new AuthScope(uri.getHost(), port);
            UsernamePasswordCredentials digestCredentials = new UsernamePasswordCredentials(username, password.toCharArray());

            httpClientContext.setCredentialsProvider((authScope, context) ->
            {
                if (digestScope.match(authScope) >= 0) {
                    return digestCredentials;
                }
                return this.defaultCredentialsProvider.getCredentials(authScope, context);
            });
        }

        return httpClientContext;
    }

    private void throwIfResponseNotAllowed(
        org.apache.hc.core5.http.HttpResponse response,
        HttpClientContext context,
        boolean allowFailed,
        List<Integer> allowedResponseCodes) throws IOException {
        if (isAllowedStatusCode(response.getCode(), allowFailed, allowedResponseCodes)) {
            return;
        }

        throw new IOException(HttpResponseFailure.exception(response, context));
    }

    private static boolean isAllowedStatusCode(int statusCode, boolean allowFailed, List<Integer> allowedResponseCodes) {
        if (allowedResponseCodes != null && !allowedResponseCodes.isEmpty()) {
            return allowedResponseCodes.contains(statusCode);
        }

        if (allowFailed) {
            return true;
        }

        return statusCode < 400;
    }

    private <T> HttpResponse<T> request(
        HttpRequest request,
        HttpClientContext httpClientContext,
        HttpClientResponseHandler<HttpResponse<T>> responseHandler) throws HttpClientException, IllegalVariableEvaluationException {
        validateUri(request.getUri());

        String method = request.getMethod();
        List<Integer> retryableCodes = resolveRetryableStatusCodes(method);
        boolean retryTransportFailures = isMethodEligibleForTransportRetry(method);

        return RetryUtils.<HttpResponse<T>, HttpClientException> of(
            configuration.getRetry(),
            retryFailed ->
            {
                if (retryFailed.getCause() instanceof HttpClientException ex) {
                    return ex;
                }

                throw new IllegalStateException(
                    "Retry failed with an unexpected exception type",
                    retryFailed.getCause()
                );
            }
        ).run(
            (res, throwable) ->
            {
                if (throwable instanceof HttpClientResponseException ex) {
                    return retryableCodes.contains(
                        ex.getResponse().getStatus().getCode()
                    );
                }

                if (throwable instanceof HttpClientRequestException httpEx) {
                    // ConnectException means the request never reached the server, so any method is safe to retry.
                    Throwable cause = httpEx.getCause();
                    if (cause instanceof SSLHandshakeException) {
                        return false;
                    }
                    return cause instanceof ConnectException || retryTransportFailures;
                }

                return false;
            },
            () ->
            {
                try {
                    return this.client.execute(
                        request.to(runContext),
                        httpClientContext,
                        responseHandler
                    );
                } catch (SocketException | SSLHandshakeException e) {
                    throw new HttpClientRequestException(
                        e.getMessage(),
                        request,
                        e
                    );
                } catch (IOException e) {
                    if (e.getCause() instanceof HttpClientException ex) {
                        throw ex;
                    }
                    throw new RuntimeException(e);
                }
            }
        );
    }

    /**
     * Resolves the retryable status codes for a given HTTP method: the method's entry in
     * {@code retryOnStatusCodesByMethod} if one is configured (matched case-insensitively), otherwise the
     * global {@code retryOnStatusCodes} for GET/HEAD methods only.
     */
    @SuppressWarnings("unchecked")
    private List<Integer> resolveRetryableStatusCodes(String method) throws IllegalVariableEvaluationException {
        if (configuration.getRetryOnStatusCodesByMethod() != null) {
            Map<String, List<Integer>> byMethod = runContext
                .render(configuration.getRetryOnStatusCodesByMethod())
                .asMap(String.class, List.class);

            for (Map.Entry<String, List<Integer>> entry : byMethod.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(method)) {
                    return entry.getValue();
                }
            }
        }

        // Methods other than GET and HEAD are not retried on a status code unless configured per method.
        if (!IDEMPOTENT_METHODS.contains(method.toUpperCase(Locale.ROOT))) {
            return List.of();
        }

        return runContext.render(configuration.getRetryOnStatusCodes()).asList(Integer.class);
    }

    /**
     * Whether this method can retry transport failures such as timeouts
     * or connection drops that occur after data has been sent.
     */
    private boolean isMethodEligibleForTransportRetry(String method) throws IllegalVariableEvaluationException {
        return runContext
            .render(configuration.getRetryableTransportFailureMethods())
            .asList(String.class)
            .stream()
            .anyMatch(configured -> configured.equalsIgnoreCase(method));
    }

    @SuppressWarnings("unchecked")
    private List<String> deniedList() {
        return (List<String>) ((DefaultRunContext) runContext).getTaskProperty("kestra.tasks.http.denied-list", List.class).orElse(Collections.emptyList());
    }

    @SuppressWarnings("unchecked")
    private List<String> allowedList() {
        return (List<String>) ((DefaultRunContext) runContext).getTaskProperty("kestra.tasks.http.allowed-list", List.class).orElse(Collections.emptyList());
    }

    private void validateProxy(String host, int port) {
        List<String> allowedList = allowedList();
        List<String> deniedList = deniedList();
        if (allowedList.isEmpty() && deniedList.isEmpty()) {
            return;
        }

        // These characters would make the guard read a different host than the one connected to.
        if (HOST_FORBIDDEN_CHARACTERS.matcher(host).find()) {
            throw new IllegalArgumentException("The proxy address '%s' is not valid (options.proxy.address).".formatted(host));
        }

        URI proxyUri;
        try {
            proxyUri = new URI("http", null, host, port, null, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("The proxy address '%s' is not valid (options.proxy.address).".formatted(host), e);
        }

        checkAgainstLists(proxyUri, allowedList, deniedList);
    }

    static void checkAgainstLists(URI uri, List<String> allowedList, List<String> deniedList) {
        if (allowedList.isEmpty() && deniedList.isEmpty()) {
            return;
        }

        if (resolveAuthority(uri) == null) {
            // A list is configured but the URI carries no authority at all, so there is no host to check it
            // against: fail closed on both directions instead of silently letting an unmatchable URI through.
            throw new IllegalArgumentException("The URI %s has no resolvable host to check against the configured allow/deny lists (kestra.tasks.http.allowed-list / kestra.tasks.http.denied-list).".formatted(uri));
        }

        // first check that if there is an allow list, it matches one
        if (!allowedList.isEmpty()) {
            if (allowedList.stream().noneMatch(entry -> isListEntryMatch(entry, uri, false))) {
                throw new IllegalArgumentException("The URI %s is not in the configured allowed list (kestra.tasks.http.allowed-list).".formatted(uri));
            }
        }

        // then check that there are no exclusion for it
        if (deniedList.stream().anyMatch(entry -> isListEntryMatch(entry, uri, true))) {
            throw new IllegalArgumentException("The URI %s is in the configured denied list (kestra.tasks.http.denied-list).".formatted(uri));
        }

        if (!deniedList.isEmpty() && isDeniedLiteral(resolveAuthority(uri).host(), deniedList)) {
            throw new IllegalArgumentException("The URI %s is in the configured denied list (kestra.tasks.http.denied-list).".formatted(uri));
        }
    }

    private void validateUri(URI uri) {
        List<String> allowedList = allowedList();
        List<String> deniedList = deniedList();

        checkAgainstLists(uri, allowedList, deniedList);

        if (this.hasProxy && !deniedList.isEmpty()) {
            // The proxy resolves the target, so the best Kestra can do is resolve it too; a name only the proxy can resolve is let through.
            String host = resolveAuthority(uri).host();
            if (parseIpLiteral(host).isEmpty()) {
                try {
                    rejectDeniedAddresses(host, SystemDefaultDnsResolver.INSTANCE.resolve(host), deniedList);
                } catch (UnknownHostException e) {
                    log.debug("Cannot resolve the host '{}' locally to check it against the denied list, leaving it to the proxy.", host);
                }
            }
        }
    }

    // A Host header naming another host would reach a virtual host the lists were never checked against.
    private void validateHostHeader(org.apache.hc.core5.http.HttpRequest request) {
        Header[] hostHeaders = request.getHeaders(HttpHeaders.HOST);
        if (hostHeaders.length == 0 || allowedList().isEmpty() && deniedList().isEmpty()) {
            return;
        }

        URI uri = HttpService.safeURI(request);
        String value = hostHeaders[0].getValue() == null ? "" : hostHeaders[0].getValue().trim();
        if (hostHeaders.length > 1 || !isSameAuthority(value, uri)) {
            throw new IllegalArgumentException("The Host header '%s' does not match the host of the URI %s.".formatted(value, uri));
        }
    }

    private static boolean isSameAuthority(String hostHeader, URI uri) {
        if (HOST_FORBIDDEN_CHARACTERS.matcher(hostHeader).find()) {
            return false;
        }

        ResolvedAuthority requestAuthority = resolveAuthority(uri);
        ResolvedAuthority headerAuthority;
        try {
            headerAuthority = resolveAuthority(URI.create("//" + hostHeader));
        } catch (IllegalArgumentException e) {
            return false;
        }

        if (headerAuthority == null || !canonicalHost(headerAuthority.host()).equals(canonicalHost(requestAuthority.host()))) {
            return false;
        }

        return headerAuthority.port() == -1
            || headerAuthority.port() == defaultedPort(uri.getScheme(), requestAuthority.port());
    }

    /**
     * The host and raw port ({@code -1} when none was given, same convention as {@link URI#getPort()}) Kestra is
     * actually about to connect to, as resolved by {@link #resolveAuthority(URI)}.
     */
    private record ResolvedAuthority(String host, int port) {
    }

    /**
     * Resolves the host and port of the URI Kestra is actually about to connect to, falling back to a manual
     * parse of the raw authority when {@link URI#getHost()} returns {@code null}. That happens for an authority
     * containing an underscore, or a partial dotted-decimal IPv4 literal such as {@code 169.254.43518}: strings
     * {@code java.net.URI}'s hostname grammar rejects, but that Apache HttpClient still connects to verbatim via
     * {@code URIUtils.extractHost}. Returns {@code null} only when the URI carries no authority at all.
     */
    private static ResolvedAuthority resolveAuthority(URI uri) {
        if (uri.getHost() != null) {
            return new ResolvedAuthority(uri.getHost(), uri.getPort());
        }

        String authority = uri.getAuthority();
        if (authority == null) {
            return null;
        }

        String hostAndPort = authority.substring(authority.lastIndexOf('@') + 1);
        int colon = hostAndPort.lastIndexOf(':');
        if (colon == -1) {
            return new ResolvedAuthority(hostAndPort, -1);
        }

        if (colon == hostAndPort.length() - 1) {
            return new ResolvedAuthority(hostAndPort.substring(0, colon), -1);
        }

        try {
            return new ResolvedAuthority(hostAndPort.substring(0, colon), Integer.parseInt(hostAndPort.substring(colon + 1)));
        } catch (NumberFormatException e) {
            return new ResolvedAuthority(hostAndPort, -1);
        }
    }

    /**
     * Parses {@code host} as an IP literal, stripping IPv6 brackets and a trailing dot first. Never resolves a
     * hostname: {@link InetAddress#ofLiteral} parses syntax only and never performs a DNS lookup, so this is safe
     * to call on every allow/deny comparison.
     */
    private static Optional<InetAddress> parseIpLiteral(String host) {
        String candidate = stripTrailingDot(host);
        if (candidate.startsWith("[") && candidate.endsWith("]")) {
            candidate = candidate.substring(1, candidate.length() - 1);
        }

        // ofLiteral rejects an interface-name zone id such as "%lo", yet the JDK resolver still connects to it.
        int zoneIndex = candidate.indexOf('%');
        if (zoneIndex != -1 && candidate.indexOf(':') != -1) {
            candidate = candidate.substring(0, zoneIndex);
        }

        try {
            return Optional.of(InetAddress.ofLiteral(candidate));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Returns the canonical dotted-quad / compressed-IPv6 form when {@code host} is any textual IP literal —
     * decimal, partial dotted-decimal, hex, or IPv4-mapped IPv6 — so that every spelling of the same address
     * matches the same allow/deny entry. Falls back to a lowercased, trailing-dot-stripped hostname otherwise.
     */
    private static String canonicalHost(String host) {
        return parseIpLiteral(host)
            .map(InetAddress::getHostAddress)
            .orElseGet(() -> stripTrailingDot(host).toLowerCase(Locale.ROOT));
    }

    /**
     * A {@code network/prefixLength} allow/deny-list entry, e.g. {@code 169.254.0.0/16}, so an entire range can
     * be denied without enumerating every textual spelling of every address in it.
     */
    private record Cidr(InetAddress network, int prefixLength, String scheme) {
        static Cidr parsed(String entry) {
            Matcher matcher = CIDR_ENTRY.matcher(entry);
            if (!matcher.matches()) {
                return null;
            }

            Optional<InetAddress> network = parseIpLiteral(matcher.group(2));
            if (network.isEmpty()) {
                return null;
            }

            int prefixLength;
            try {
                prefixLength = Integer.parseInt(matcher.group(3));
            } catch (NumberFormatException e) {
                return null;
            }

            if (prefixLength > network.get().getAddress().length * 8) {
                return null;
            }

            return new Cidr(network.get(), prefixLength, matcher.group(1));
        }

        boolean contains(String host) {
            return parseIpLiteral(host).map(this::contains).orElse(false);
        }

        boolean contains(InetAddress address) {
            byte[] addressBytes = address.getAddress();
            byte[] networkBytes = network.getAddress();
            if (addressBytes.length != networkBytes.length) {
                return false;
            }

            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (addressBytes[i] != networkBytes[i]) {
                    return false;
                }
            }

            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }

            int mask = 0xFF << (8 - remainingBits);
            return (addressBytes[fullBytes] & mask) == (networkBytes[fullBytes] & mask);
        }
    }

    /**
     * Matches a {@code kestra.tasks.http.allowed-list} / {@code denied-list} entry against the URI Kestra is
     * actually about to connect to. Matching is done on the resolved authority (host, and scheme/port when the
     * entry specifies them) rather than on the raw URI string, so that URL-encoded userinfo
     * (e.g. {@code https://api.trusted.com@169.254.169.254/}, whose host is {@code 169.254.169.254}) or a
     * subdomain suffix (e.g. {@code https://api.trusted.com.attacker.example/}) cannot impersonate an entry
     * they merely start with. An IP-literal host is compared on its canonical form, so {@code 2852039166} and
     * {@code 169.254.169.254} match the same entry.
     * <p>
     * An entry matches its host exactly. Write it as {@code *.api.trusted.com} to also match every subdomain of
     * {@code api.trusted.com} (not {@code api.trusted.com} itself, which needs its own entry), or as a
     * {@code network/prefixLength} CIDR range (e.g. {@code 169.254.0.0/16}) to match every address in it.
     * <p>
     * An entry path matches whole segments only: {@code /v1/reports} matches {@code /v1/reports} and
     * {@code /v1/reports/daily}, not {@code /v1/reports-admin}, and the comparison is case-sensitive. A request path
     * the server may read differently is never resolved here: with a {@code .} or {@code ..} segment, a backslash
     * or a remaining percent-encoding, it matches a path-scoped entry only when {@code deniedEntry} is true, which
     * fails closed for a denied list. A denied entry also ignores empty segments ({@code //admin}) and path parameters
     * ({@code /admin;x=1}), as servlet containers do. An allowed entry keeps path parameters, so {@code /safe;x} does not match
     * {@code /safe}, since a server that does not strip them reads another resource.
     */
    private static boolean isListEntryMatch(String entry, URI uri, boolean deniedEntry) {
        ResolvedAuthority requestAuthority = resolveAuthority(uri);
        if (requestAuthority == null) {
            return false;
        }

        Cidr cidr = Cidr.parsed(entry);
        if (cidr != null) {
            return cidr.contains(requestAuthority.host())
                && (cidr.scheme() == null || cidr.scheme().equalsIgnoreCase(uri.getScheme()));
        }

        boolean matchSubdomains = entry.startsWith("*.") || entry.contains("://*.");
        String strippedEntry = entry.replace("://*.", "://").replaceFirst("^\\*\\.", "");

        URI entryUri;
        try {
            entryUri = URI.create(strippedEntry.contains("://") ? strippedEntry : "//" + strippedEntry);
        } catch (IllegalArgumentException e) {
            return false;
        }

        ResolvedAuthority entryAuthority = resolveAuthority(entryUri);
        if (entryAuthority == null) {
            return false;
        }

        String host = canonicalHost(requestAuthority.host());
        String lowerEntryHost = canonicalHost(entryAuthority.host());
        boolean hostMatches = matchSubdomains && parseIpLiteral(host).isEmpty()
            ? host.endsWith("." + lowerEntryHost)
            : host.equals(lowerEntryHost);
        if (!hostMatches) {
            return false;
        }

        if (entryUri.getScheme() != null && !entryUri.getScheme().equalsIgnoreCase(uri.getScheme())) {
            return false;
        }

        if (entryAuthority.port() != -1 && entryAuthority.port() != defaultedPort(uri.getScheme(), requestAuthority.port())) {
            return false;
        }

        String entryPath = entryUri.getPath();
        if (entryPath != null && !entryPath.isEmpty() && !"/".equals(entryPath)) {
            String rawPath = uri.getPath() == null ? "" : uri.getPath();
            String path = withoutPathParameters(rawPath);
            if (hasDotSegment(path.replace('\\', '/')) || hasDotSegment(rawPath.replace('\\', '/'))
                || rawPath.contains("%") || !deniedEntry && rawPath.contains("\\")) {
                return deniedEntry;
            }

            if (deniedEntry) {
                path = path.replace('\\', '/').replaceAll("/{2,}", "/");
                entryPath = entryPath.replaceAll("/{2,}", "/");
            } else {
                path = rawPath;
            }

            if (!isPathPrefix(entryPath, path)) {
                return false;
            }
        }

        return true;
    }

    private static boolean isPathPrefix(String entryPath, String path) {
        if (!path.startsWith(entryPath)) {
            return false;
        }

        return entryPath.endsWith("/") || path.length() == entryPath.length() || path.charAt(entryPath.length()) == '/';
    }

    private static String withoutPathParameters(String path) {
        return Arrays.stream(path.split("/", -1))
            .map(segment -> segment.contains(";") ? segment.substring(0, segment.indexOf(';')) : segment)
            .collect(Collectors.joining("/"));
    }

    private static boolean hasDotSegment(String path) {
        return Arrays.stream(path.split("/", -1)).anyMatch(segment -> ".".equals(segment) || "..".equals(segment));
    }

    /**
     * Only CIDR and IP literal entries can match an address, and their scheme, port and path are ignored since a name is resolved without them.
     */
    private static boolean isDeniedAddress(String entry, InetAddress address) {
        Cidr cidr = Cidr.parsed(entry);
        if (cidr != null) {
            return cidr.contains(address);
        }

        String strippedEntry = entry.replace("://*.", "://").replaceFirst("^\\*\\.", "");
        try {
            ResolvedAuthority entryAuthority = resolveAuthority(URI.create(strippedEntry.contains("://") ? strippedEntry : "//" + strippedEntry));
            return entryAuthority != null && parseIpLiteral(entryAuthority.host()).map(address::equals).orElse(false);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * The unspecified address, and an address whose equivalent IPv4 address is denied, are rejected too.
     */
    private static void rejectDeniedAddresses(String host, InetAddress[] addresses, List<String> deniedList) {
        if (deniedList.isEmpty()) {
            return;
        }

        for (InetAddress address : addresses) {
            if (isDenied(address, deniedList) || isUnspecifiedOrEmbedsDenied(address, deniedList)) {
                log.debug("The host '{}' resolves to the denied address '{}'.", host, address.getHostAddress());
                throw new IllegalArgumentException("The host '%s' resolves to an address that is in the configured denied list (kestra.tasks.http.denied-list).".formatted(host));
            }
        }
    }

    private static boolean isDenied(InetAddress address, List<String> deniedList) {
        return deniedList.stream().anyMatch(entry -> isDeniedAddress(entry, address));
    }

    private static boolean isUnspecifiedOrEmbedsDenied(InetAddress address, List<String> deniedList) {
        return address.isAnyLocalAddress() || embeddedIpv4(address).map(embedded -> embedded.isAnyLocalAddress() || isDenied(embedded, deniedList)).orElse(false);
    }

    /**
     * Covers what the entries cannot match on the text of an IP literal host: the unspecified address, an IPv4
     * address carried by an IPv6 one, and the hexadecimal or octal reading a proxy may give to the host.
     */
    private static boolean isDeniedLiteral(String host, List<String> deniedList) {
        Optional<InetAddress> literal = parseIpLiteral(host);
        if (literal.isPresent() && isUnspecifiedOrEmbedsDenied(literal.get(), deniedList)) {
            return true;
        }

        Optional<InetAddress> posixLiteral = parsePosixLiteral(host);
        return posixLiteral.isPresent()
            && !posixLiteral.equals(literal)
            && (posixLiteral.get().isAnyLocalAddress() || isDenied(posixLiteral.get(), deniedList));
    }

    private static Optional<InetAddress> parsePosixLiteral(String host) {
        try {
            return Optional.of(Inet4Address.ofPosixLiteral(stripTrailingDot(host)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The IPv4 address an IPv4-compatible ({@code ::a.b.c.d}), NAT64 ({@code 64:ff9b::/96}) or 6to4
     * ({@code 2002::/16}) IPv6 address stands for.
     */
    private static Optional<InetAddress> embeddedIpv4(InetAddress address) {
        if (!(address instanceof Inet6Address)) {
            return Optional.empty();
        }

        byte[] bytes = address.getAddress();
        int offset;
        if (startsWith(bytes, NAT64_PREFIX) || startsWith(bytes, IPV4_COMPATIBLE_PREFIX) && !address.isLoopbackAddress()) {
            offset = 12;
        } else if (startsWith(bytes, SIX_TO_FOUR_PREFIX)) {
            offset = 2;
        } else {
            return Optional.empty();
        }

        try {
            return Optional.of(InetAddress.getByAddress(Arrays.copyOfRange(bytes, offset, offset + 4)));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }

    private ProxySelector systemProxySelector() {
        String httpProxyHost = StringUtils.trimToNull(System.getProperty("http.proxyHost"));
        String httpsProxyHost = StringUtils.trimToNull(System.getProperty("https.proxyHost"));
        if ((httpProxyHost == null && httpsProxyHost == null) || !this.isSystemProxyEnabled()) {
            return null;
        }

        this.hasProxy = true;
        this.addSystemProxy(httpProxyHost, Integer.getInteger("http.proxyPort", 80), System.getProperty("http.proxyUser"), System.getProperty("http.proxyPassword", ""));
        this.addSystemProxy(httpsProxyHost, Integer.getInteger("https.proxyPort", 443), System.getProperty("https.proxyUser"), System.getProperty("https.proxyPassword", ""));
        return ProxySelector.getDefault();
    }

    private boolean isSystemProxyEnabled() {
        return runContext instanceof DefaultRunContext defaultRunContext
            && defaultRunContext.getTaskProperty("kestra.tasks.http.use-system-proxy", Boolean.class).orElse(false);
    }

    private void addSystemProxy(@Nullable String host, int port, @Nullable String user, String password) {
        if (host == null) {
            return;
        }

        this.systemProxyHosts.add(host.toLowerCase(Locale.ROOT));
        if (user == null) {
            return;
        }

        this.defaultCredentialsProvider.setCredentials(new AuthScope(host, port), new UsernamePasswordCredentials(user, password.toCharArray()));
    }

    /**
     * The addresses returned are the ones connected to, so a name cannot resolve to something else after the check.
     * IP literals are left to {@link #validateUri(URI)}, which also honors the scheme, port and path of an entry.
     */
    private final class DeniedAddressDnsResolver implements DnsResolver {
        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = SystemDefaultDnsResolver.INSTANCE.resolve(host);
            // Only the operator-configured system proxies are exempt, a task-level proxy is checked in validateProxy.
            if (parseIpLiteral(host).isPresent() || systemProxyHosts.contains(host.toLowerCase(Locale.ROOT))) {
                return addresses;
            }

            rejectDeniedAddresses(host, addresses, deniedList());
            return addresses;
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
        }
    }

    /**
     * Strips a single trailing dot from a hostname, e.g. {@code dangerous-url.com.}, since DNS resolves it
     * identically to {@code dangerous-url.com} and it would otherwise fail both the exact and suffix match.
     */
    private static String stripTrailingDot(String host) {
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    /**
     * Returns {@code port}, or the scheme's default port when {@code port} is {@code -1}, so that an
     * allow/deny-list entry with an explicit default port still matches a request that omits it.
     */
    private static int defaultedPort(String scheme, int port) {
        if (port != -1) {
            return port;
        }

        return switch (scheme == null ? "" : scheme.toLowerCase(Locale.ROOT)) {
            case "https" -> 443;
            case "http" -> 80;
            default -> -1;
        };
    }

    @SuppressWarnings("unchecked")
    private <T> T bodyHandler(Class<?> cls, HttpEntity entity) throws IOException, ParseException {
        if (entity == null) {
            return null;
        } else if (String.class.isAssignableFrom(cls)) {
            return (T) EntityUtils.toString(entity);
        } else if (Byte[].class.isAssignableFrom(cls)) {
            return (T) ArrayUtils.toObject(EntityUtils.toByteArray(entity));
        } else if (MediaType.APPLICATION_YAML.equals(entity.getContentType()) || "application/yaml".equals(entity.getContentType())) {
            return (T) JacksonMapper.ofYaml().readValue(entity.getContent(), cls);
        } else {
            return (T) JacksonMapper.ofJson(false).readValue(entity.getContent(), cls);
        }
    }

    @Override
    public void close() throws IOException {
        if (this.client != null) {
            this.client.close();
        }
    }

    public static class CustomApacheHttpClientObservationConvention extends DefaultApacheHttpClientObservationConvention {
        @Override
        public KeyValues getLowCardinalityKeyValues(ApacheHttpClientContext context) {
            return KeyValues.concat(
                super.getLowCardinalityKeyValues(context),
                KeyValues.of("type", "core-client")
            );
        }
    }
}
