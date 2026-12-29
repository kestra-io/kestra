package io.kestra.core.models.assets;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import io.kestra.core.utils.HostResolver;

/**
 * Finds the assets that stand for the host a consumer connects to, among candidates that list their network addresses
 * ({@link Asset#ADDRESSES_METADATA_KEY}): an exact address first, with no DNS lookup, then through DNS, when the host and
 * a candidate resolve to a common IP.
 */
public final class AssetAddresses {
    private AssetAddresses() {
    }

    /**
     * @param host the host name or IP the consumer connects to
     * @param candidates the assets that may stand for it, of any representation
     * @param addresses the addresses a candidate lists, DNS names and IPs mixed
     * @param resolver used only when no candidate lists {@code host} exactly
     */
    public static <T> Match<T> match(String host, Collection<T> candidates, Function<T, Collection<String>> addresses, HostResolver resolver) {
        if (host == null || host.isBlank() || candidates.isEmpty()) {
            return new Match<>(List.of(), false, List.of());
        }
        String target = canonical(host);

        List<T> exact = candidates.stream().filter(candidate -> listed(candidate, addresses).contains(target)).toList();
        if (!exact.isEmpty()) {
            return new Match<>(exact, false, List.of());
        }

        Set<String> names = new HashSet<>();
        if (!isAddress(target)) {
            names.add(target);
        }
        candidates.forEach(candidate -> listed(candidate, addresses).stream().filter(address -> !isAddress(address)).forEach(names::add));
        Map<String, HostResolver.Lookup> lookups = resolver.resolve(names);

        boolean hostFailed = names.contains(target) && lookups.get(target).failed();
        Set<String> targetIps = names.contains(target) ? ips(lookups.get(target)) : Set.of(target);

        List<T> matches = new ArrayList<>();
        List<T> failed = new ArrayList<>();
        for (T candidate : candidates) {
            Set<String> candidateIps = new HashSet<>();
            boolean candidateFailed = false;
            for (String address : listed(candidate, addresses)) {
                if (isAddress(address)) {
                    candidateIps.add(address);
                } else {
                    HostResolver.Lookup lookup = lookups.get(address);
                    candidateFailed |= lookup.failed();
                    candidateIps.addAll(ips(lookup));
                }
            }
            if (candidateFailed) {
                failed.add(candidate);
            }
            if (candidateIps.stream().anyMatch(targetIps::contains)) {
                matches.add(candidate);
            }
        }
        return new Match<>(List.copyOf(matches), hostFailed, List.copyOf(failed));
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

    private static <T> Set<String> listed(T candidate, Function<T, Collection<String>> addresses) {
        Collection<String> listed = addresses.apply(candidate);
        Set<String> canonical = new HashSet<>();
        if (listed != null) {
            listed.stream().filter(address -> address != null && !address.isBlank()).map(AssetAddresses::canonical).forEach(canonical::add);
        }
        return canonical;
    }

    private static Set<String> ips(HostResolver.Lookup lookup) {
        Set<String> ips = new HashSet<>();
        lookup.addresses().forEach(address -> ips.add(canonical(address)));
        return ips;
    }

    /** An IP literal is compared in its canonical form, so that two spellings of one IPv6 address are equal. */
    private static String canonical(String address) {
        String normalized = normalizeHost(address);
        if (!isAddress(normalized)) {
            return normalized;
        }
        try {
            return InetAddress.ofLiteral(normalized.replaceAll("^\\[|]$", "")).getHostAddress();
        } catch (IllegalArgumentException e) {
            return normalized;
        }
    }

    /**
     * @param matches the candidates standing for the host
     * @param hostFailed whether the host's own DNS lookup failed, so that no DNS match could be found
     * @param failed the candidates one of whose DNS lookups failed, so that they may stand for the host unseen
     */
    public record Match<T>(List<T> matches, boolean hostFailed, List<T> failed) {
        /** @return the only candidate standing for the host, empty when none or several do */
        public Optional<T> unique() {
            return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
        }
    }
}
