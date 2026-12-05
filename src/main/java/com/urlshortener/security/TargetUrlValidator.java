package com.urlshortener.security;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.InvalidUrlException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Syntactic, literal-IP, self-loop, and static domain-blocklist checks only.
 * Phishing/malware defense here is strictly a static configurable blocklist plus
 * structural checks; live reputation APIs (e.g. Google Safe Browsing) are
 * future work and not implemented. Never opens a socket or performs DNS lookups
 * on submitted URLs (avoiding SSRF).
 */
@Component
public class TargetUrlValidator {

    private static final Pattern NUMERIC_LABEL = Pattern.compile("^(?:0[xX][0-9a-fA-F]+|[0-9]+)$");

    private final int maxUrlLength;
    private final Set<String> blockedDomains;
    private final String selfHost;

    public TargetUrlValidator(UrlShortenerProperties properties) {
        this.maxUrlLength = properties.validation().maxUrlLength();
        this.blockedDomains = properties.validation().blockedDomains().stream()
                .map(TargetUrlValidator::normalizeDomainEntry)
                .filter(d -> !d.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.selfHost = properties.validation().blockSelfDomain()
                ? extractSelfHost(properties.baseUrl())
                : null;
    }

    public String normalizeAndValidate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidUrlException("URL is required");
        }

        String trimmed = raw.trim();
        if (trimmed.length() > maxUrlLength) {
            throw new InvalidUrlException("URL exceeds maximum length of " + maxUrlLength);
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new InvalidUrlException("URL is malformed");
        }

        if (!uri.isAbsolute()) {
            throw new InvalidUrlException("URL must be absolute (include http or https)");
        }

        String scheme = uri.getScheme();
        if (scheme == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new InvalidUrlException("URL must use http or https");
        }
        scheme = scheme.toLowerCase(Locale.ROOT);

        if (uri.getRawUserInfo() != null) {
            throw new InvalidUrlException("URL must not contain credentials");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidUrlException("URL must include a host");
        }
        host = stripTrailingDots(host.toLowerCase(Locale.ROOT));
        if (host.isEmpty()) {
            throw new InvalidUrlException("URL must include a host");
        }

        if ("localhost".equals(host) || host.endsWith(".localhost")) {
            throw new InvalidUrlException("URL host is not allowed");
        }
        if (isBlockedLiteralIp(host)) {
            throw new InvalidUrlException("URL host is not allowed");
        }
        if (isObfuscatedNumericHost(host)) {
            throw new InvalidUrlException("URL host is not allowed");
        }
        if (selfHost != null && matchesDomainOrSubdomain(host, selfHost)) {
            throw new InvalidUrlException("URL cannot point back to this shortener");
        }
        for (String blocked : blockedDomains) {
            if (matchesDomainOrSubdomain(host, blocked)) {
                throw new InvalidUrlException("URL domain is blocked");
            }
        }

        return rebuild(scheme, host, uri);
    }

    private static String extractSelfHost(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        try {
            String host = new URI(baseUrl.trim()).getHost();
            if (host == null || host.isBlank()) {
                return null;
            }
            return stripTrailingDots(host.toLowerCase(Locale.ROOT));
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private static String normalizeDomainEntry(String domain) {
        if (domain == null) {
            return "";
        }
        return stripTrailingDots(domain.trim().toLowerCase(Locale.ROOT));
    }

    private static String stripTrailingDots(String host) {
        int end = host.length();
        while (end > 0 && host.charAt(end - 1) == '.') {
            end--;
        }
        return host.substring(0, end);
    }

    private static boolean matchesDomainOrSubdomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static String rebuild(String scheme, String host, URI uri) {
        StringBuilder normalized = new StringBuilder();
        normalized.append(scheme).append("://").append(host);

        int port = uri.getPort();
        if (port != -1 && !isDefaultPort(scheme, port)) {
            normalized.append(':').append(port);
        }

        String path = uri.getRawPath();
        if (path != null && !path.isEmpty()) {
            normalized.append(path);
        }

        if (uri.getRawQuery() != null) {
            normalized.append('?').append(uri.getRawQuery());
        }

        if (uri.getRawFragment() != null) {
            normalized.append('#').append(uri.getRawFragment());
        }

        return normalized.toString();
    }

    private static boolean isDefaultPort(String scheme, int port) {
        return ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
    }

    /**
     * Rejects non-canonical numeric IPv4 forms such as decimal integer (2130706433),
     * hex (0x7f000001), octal (0177.0.0.1), or shorthand (127.1). Canonical public
     * dotted-quad IPv4 addresses pass parseIpv4 and are allowed.
     */
    private static boolean isObfuscatedNumericHost(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return false;
        }
        if (parseIpv4(host) != null) {
            return false;
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || !NUMERIC_LABEL.matcher(label).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses dotted IPv4 and IPv6 literals directly in Java without DNS lookup.
     */
    static boolean isBlockedLiteralIp(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.contains(":")) {
            return isBlockedIpv6(host);
        }
        int[] octets = parseIpv4(host);
        if (octets == null) {
            return false;
        }
        return isBlockedIpv4(octets[0], octets[1], octets[2], octets[3]);
    }

    private static boolean isBlockedIpv4(int a, int b, int c, int d) {
        if (a == 0) {
            return true; // 0.0.0.0/8 ("this" network)
        }
        if (a == 10) {
            return true; // 10.0.0.0/8 (RFC 1918 private)
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return true; // 100.64.0.0/10 (RFC 6598 CGNAT / shared address space)
        }
        if (a == 127) {
            return true; // 127.0.0.0/8 (loopback)
        }
        if (a == 169 && b == 254) {
            return true; // 169.254.0.0/16 (link-local / cloud metadata)
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true; // 172.16.0.0/12 (RFC 1918 private)
        }
        if (a == 192 && b == 0 && c == 0) {
            return true; // 192.0.0.0/24 (IETF protocol assignments)
        }
        if (a == 192 && b == 0 && c == 2) {
            return true; // 192.0.2.0/24 (TEST-NET-1)
        }
        if (a == 192 && b == 88 && c == 99) {
            return true; // 192.88.99.0/24 (deprecated 6to4 relay)
        }
        if (a == 192 && b == 168) {
            return true; // 192.168.0.0/16 (RFC 1918 private)
        }
        if (a == 198 && (b == 18 || b == 19)) {
            return true; // 198.18.0.0/15 (benchmarking)
        }
        if (a == 198 && b == 51 && c == 100) {
            return true; // 198.51.100.0/24 (TEST-NET-2)
        }
        if (a == 203 && b == 0 && c == 113) {
            return true; // 203.0.113.0/24 (TEST-NET-3)
        }
        return a >= 224; // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved & 255.255.255.255 broadcast
    }

    private static int[] parseIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty() || (parts[i].length() > 1 && parts[i].startsWith("0"))) {
                    return null;
                }
                int value = Integer.parseInt(parts[i]);
                if (value < 0 || value > 255) {
                    return null;
                }
                octets[i] = value;
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        return octets;
    }

    private static boolean isBlockedIpv6(String host) {
        if (host.contains("%")) {
            return true; // Reject zone IDs (e.g. fe80::1%eth0)
        }
        byte[] addr = parseIpv6(host);
        if (addr == null) {
            return true; // Reject malformed IPv6-like literals
        }

        boolean firstTwelveZero = true;
        for (int i = 0; i < 12; i++) {
            if (addr[i] != 0) {
                firstTwelveZero = false;
                break;
            }
        }
        if (firstTwelveZero) {
            // ::/128 (unspecified), ::1/128 (loopback), and ::/96 (deprecated IPv4-compatible)
            int lastFour = ((addr[12] & 0xff) << 24)
                    | ((addr[13] & 0xff) << 16)
                    | ((addr[14] & 0xff) << 8)
                    | (addr[15] & 0xff);
            if (lastFour == 0 || lastFour == 1) {
                return true;
            }
            return isBlockedIpv4(addr[12] & 0xff, addr[13] & 0xff, addr[14] & 0xff, addr[15] & 0xff);
        }

        // ::ffff:0:0/96 (IPv4-mapped IPv6)
        boolean ipv4Mapped = true;
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                ipv4Mapped = false;
                break;
            }
        }
        if (ipv4Mapped && addr[10] == (byte) 0xff && addr[11] == (byte) 0xff) {
            return isBlockedIpv4(addr[12] & 0xff, addr[13] & 0xff, addr[14] & 0xff, addr[15] & 0xff);
        }

        int b0 = addr[0] & 0xff;
        int b1 = addr[1] & 0xff;
        int b2 = addr[2] & 0xff;
        int b3 = addr[3] & 0xff;

        // fc00::/7 (Unique Local Addresses)
        if ((b0 & 0xfe) == 0xfc) {
            return true;
        }
        // fe80::/10 (Link-local)
        if (b0 == 0xfe && (b1 & 0xc0) == 0x80) {
            return true;
        }
        // ff00::/8 (Multicast)
        if (b0 == 0xff) {
            return true;
        }
        // 100::/64 (Discard-Only)
        if (b0 == 0x01 && b1 == 0x00 && b2 == 0x00 && b3 == 0x00
                && addr[4] == 0 && addr[5] == 0 && addr[6] == 0 && addr[7] == 0) {
            return true;
        }
        // 64:ff9b::/96 and 64:ff9b:1::/48 (NAT64)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xff && b3 == 0x9b) {
            return true;
        }
        // 2001::/32 (Teredo), 2001:2::/48 (Benchmarking), 2001:db8::/32 (Documentation)
        if (b0 == 0x20 && b1 == 0x01) {
            if (b2 == 0x00 && b3 == 0x00) {
                return true;
            }
            if (b2 == 0x00 && b3 == 0x02 && addr[4] == 0 && addr[5] == 0) {
                return true;
            }
            if (b2 == 0x0d && b3 == 0xb8) {
                return true;
            }
        }
        // 2002::/16 (6to4 - deprecated; prevents smuggling private IPv4)
        return b0 == 0x20 && b1 == 0x02;
    }

    private static byte[] parseIpv6(String host) {
        int doubleColon = host.indexOf("::");
        List<Integer> leftGroups;
        List<Integer> rightGroups;
        if (doubleColon != -1) {
            if (host.indexOf("::", doubleColon + 2) != -1) {
                return null;
            }
            String left = host.substring(0, doubleColon);
            String right = host.substring(doubleColon + 2);
            leftGroups = parseIpv6Side(left, false);
            rightGroups = parseIpv6Side(right, true);
            if (leftGroups == null || rightGroups == null) {
                return null;
            }
            if (leftGroups.size() + rightGroups.size() >= 8) {
                return null;
            }
        } else {
            leftGroups = parseIpv6Side(host, true);
            rightGroups = List.of();
            if (leftGroups == null || leftGroups.size() != 8) {
                return null;
            }
        }

        byte[] bytes = new byte[16];
        int idx = 0;
        for (int g : leftGroups) {
            bytes[idx++] = (byte) ((g >> 8) & 0xff);
            bytes[idx++] = (byte) (g & 0xff);
        }
        int missing = 8 - leftGroups.size() - rightGroups.size();
        idx += missing * 2;
        for (int g : rightGroups) {
            bytes[idx++] = (byte) ((g >> 8) & 0xff);
            bytes[idx++] = (byte) (g & 0xff);
        }
        return bytes;
    }

    private static List<Integer> parseIpv6Side(String part, boolean allowIpv4Suffix) {
        if (part.isEmpty()) {
            return List.of();
        }
        if (part.startsWith(":") || part.endsWith(":")) {
            return null;
        }
        String[] tokens = part.split(":", -1);
        List<Integer> groups = new ArrayList<>(tokens.length + 1);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isEmpty()) {
                return null;
            }
            if (i == tokens.length - 1 && allowIpv4Suffix && token.contains(".")) {
                int[] ipv4 = parseIpv4(token);
                if (ipv4 == null) {
                    return null;
                }
                groups.add((ipv4[0] << 8) | ipv4[1]);
                groups.add((ipv4[2] << 8) | ipv4[3]);
            } else {
                if (token.length() > 4) {
                    return null;
                }
                try {
                    int val = Integer.parseInt(token, 16);
                    if (val < 0 || val > 0xffff) {
                        return null;
                    }
                    groups.add(val);
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
        }
        return groups;
    }
}
