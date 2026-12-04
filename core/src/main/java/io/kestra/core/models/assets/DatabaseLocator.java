package io.kestra.core.models.assets;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Locates a database by the address a consumer connects to. Every tool that names a database from its address (the
 * deployment plugins, dbt, the server's address linker) builds the same ids with these rules and the same test vectors
 * ({@code locator/vectors.json}): the host in lower case without a trailing dot, the port left out when it is the
 * engine's default, one prefix per engine.
 */
public final class DatabaseLocator {
    private static final Map<String, String> PREFIXES = Map.ofEntries(
        Map.entry("postgres", "postgres"),
        Map.entry("postgresql", "postgres"),
        Map.entry("aurora-postgresql", "postgres"),
        Map.entry("mysql", "mysql"),
        Map.entry("aurora", "mysql"),
        Map.entry("aurora-mysql", "mysql"),
        Map.entry("mariadb", "mysql"),
        Map.entry("sqlserver", "sqlserver"),
        Map.entry("sqlserver-ee", "sqlserver"),
        Map.entry("sqlserver-se", "sqlserver"),
        Map.entry("sqlserver-ex", "sqlserver"),
        Map.entry("sqlserver-web", "sqlserver"),
        Map.entry("redshift", "redshift"),
        Map.entry("snowflake", "snowflake"),
        Map.entry("bigquery", "bigquery")
    );

    private static final Map<String, String> DEFAULT_PORTS = Map.of(
        "postgres", "5432",
        "mysql", "3306",
        "sqlserver", "1433",
        "redshift", "5439"
    );

    private static final List<String> HOSTLESS_SYSTEMS = List.of("snowflake", "bigquery");

    private DatabaseLocator() {
    }

    /**
     * @return the engine prefix of {@code system}: an alias of a known engine is folded into it, any other engine is
     *         kept in lower case
     */
    public static String prefix(String system) {
        String engine = system.trim().toLowerCase(Locale.ROOT);
        return PREFIXES.getOrDefault(engine, engine);
    }

    /** @return whether a consumer of {@code system} connects to a host, which Snowflake and BigQuery do not */
    public static boolean isHostSystem(String system) {
        return !isBlank(system) && !HOSTLESS_SYSTEMS.contains(prefix(system));
    }

    /** @return {@code host} in lower case, without surrounding spaces or a trailing dot */
    public static String normalizeHost(String host) {
        return host.trim().toLowerCase(Locale.ROOT).replaceAll("\\.+$", "");
    }

    /** @return whether {@code host} is an IPv4 or IPv6 address rather than a name */
    public static boolean isAddress(String host) {
        String value = host == null ? "" : host.trim();
        return value.matches("\\d{1,3}(\\.\\d{1,3}){3}") || value.contains(":");
    }

    /**
     * The id of the database a consumer reaches at this address, {@code <system>:<host>[:<port>]:<database>}, which is
     * the id of the placeholder standing for it until a managed database lists the address.
     *
     * @param host the server host; the account for Snowflake and the project for BigQuery
     * @param port {@code null} or blank when unknown
     * @param database {@code null} for BigQuery, whose datasets are the schemas
     * @return the id, empty when a value the engine needs is missing
     */
    public static Optional<String> placeholderId(String system, String host, String port, String database) {
        if (isBlank(system) || isBlank(host)) {
            return Optional.empty();
        }
        String prefix = prefix(system);
        String normalizedHost = normalizeHost(host);
        if ("bigquery".equals(prefix)) {
            return Optional.of(normalize(prefix + ":" + normalizedHost));
        }
        if (isBlank(database)) {
            return Optional.empty();
        }
        return Optional.of(normalize(prefix + ":" + normalizedHost + port(system, port).map(value -> ":" + value).orElse("") + ":" + database.trim()));
    }

    /** @return {@code port} as an id carries it, empty when it is unknown, the engine's default, or a Snowflake one */
    public static Optional<String> port(String system, String port) {
        String prefix = prefix(system);
        return isBlank(port) || port.trim().equals(DEFAULT_PORTS.get(prefix)) || "snowflake".equals(prefix) ? Optional.empty() : Optional.of(port.trim());
    }

    /** @return the id of a table of the database {@code databaseId}, {@code <database id>.<schema>.<table>} */
    public static String tableId(String databaseId, String schema, String table) {
        return normalize(databaseId + "." + schema + "." + table);
    }

    /**
     * The name a database is shown by: its first DNS name, the owner's before the learned ones, else its first IP, then
     * {@code /<database>}, since the databases of one server share its addresses.
     *
     * @param addresses the owner's addresses, {@link Asset#ADDRESSES_METADATA_KEY}
     * @param learnedAddresses the DNS names consumers taught, {@link Asset#LEARNED_ADDRESSES_METADATA_KEY}
     * @return the name, empty when no address is known
     */
    public static Optional<String> displayName(Collection<String> addresses, Collection<String> learnedAddresses, String database) {
        Collection<String> owned = addresses == null ? List.of() : addresses;
        Collection<String> learned = learnedAddresses == null ? List.of() : learnedAddresses;
        Optional<String> address = Stream.of(
                owned.stream().filter(value -> !isAddress(value)),
                learned.stream().filter(value -> !isAddress(value)),
                owned.stream().filter(DatabaseLocator::isAddress)
            )
            .flatMap(stream -> stream)
            .filter(value -> !isBlank(value))
            .map(DatabaseLocator::normalizeHost)
            .findFirst();
        return address.map(value -> isBlank(database) ? value : value + "/" + database.trim());
    }

    /**
     * The id before {@link Asset#normalizeId} shortens it, as the Deployments page builds it: the server shortens it the
     * same way when it is written.
     */
    static String slugify(String id) {
        return id.replaceAll("[^a-zA-Z0-9._:/-]+", "_")
            .replaceAll("_{2,}", "_")
            .replaceAll("^[^a-zA-Z0-9]+", "")
            .replaceAll("[^a-zA-Z0-9]+$", "");
    }

    private static String normalize(String id) {
        return Asset.normalizeId(slugify(id));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
