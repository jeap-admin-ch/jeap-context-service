package ch.admin.bit.jeap.context.testsupport;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Passes the proxy of the environment ({@code https_proxy}, {@code http_proxy}, {@code no_proxy}, as curl, git and CI
 * containers use them) on to the JVM, which only reads its own system properties ({@code https.proxyHost}, ...). JGit
 * and the GitHub App client use the JVM's default proxy selector, so they then reach the internet through it.
 * <p>
 * Without these variables nothing is set and connections go direct; proxy properties given with {@code -D} win.
 * {@code localhost} and {@code 127.0.0.1} are never proxied - the tests talk to their own server and containers.
 */
public final class EnvironmentProxy {

    private EnvironmentProxy() {
    }

    /** Applies the proxy of the process environment, once per JVM. */
    public static synchronized void apply() {
        properties(System.getenv()).forEach((key, value) -> {
            if (System.getProperty(key) == null) {
                System.setProperty(key, value);
            }
        });
    }

    /** The JVM proxy properties for an environment; empty without proxy variables. */
    static Map<String, String> properties(Map<String, String> environment) {
        Map<String, String> properties = new java.util.LinkedHashMap<>();
        proxy(environment, "https_proxy").ifPresent(proxy -> {
            properties.put("https.proxyHost", proxy.getHost());
            properties.put("https.proxyPort", String.valueOf(port(proxy)));
        });
        proxy(environment, "http_proxy").ifPresent(proxy -> {
            properties.put("http.proxyHost", proxy.getHost());
            properties.put("http.proxyPort", String.valueOf(port(proxy)));
        });
        if (!properties.isEmpty()) {
            // http.nonProxyHosts applies to HTTPS as well
            properties.put("http.nonProxyHosts", nonProxyHosts(variable(environment, "no_proxy")));
        }
        return properties;
    }

    private static java.util.Optional<URI> proxy(Map<String, String> environment, String name) {
        String value = variable(environment, name);
        if (value == null || value.isBlank()) {
            return java.util.Optional.empty();
        }
        URI uri = URI.create(value.contains("://") ? value.strip() : "http://" + value.strip());
        return uri.getHost() == null ? java.util.Optional.empty() : java.util.Optional.of(uri);
    }

    private static int port(URI proxy) {
        if (proxy.getPort() > 0) {
            return proxy.getPort();
        }
        return "https".equalsIgnoreCase(proxy.getScheme()) ? 443 : 80;
    }

    /** {@code localhost, .admin.ch} becomes {@code localhost|127.0.0.1|*.admin.ch}. */
    static String nonProxyHosts(String noProxy) {
        Set<String> hosts = new LinkedHashSet<>(List.of("localhost", "127.0.0.1"));
        if (noProxy != null) {
            List<String> entries = new ArrayList<>();
            for (String entry : noProxy.split(",")) {
                String host = entry.strip();
                if (host.isEmpty() || host.equals("*")) {
                    continue;
                }
                entries.add(host.startsWith(".") ? "*" + host : host);
            }
            hosts.addAll(entries);
        }
        return String.join("|", hosts);
    }

    private static String variable(Map<String, String> environment, String name) {
        String lower = environment.get(name);
        return lower != null ? lower : environment.get(name.toUpperCase(java.util.Locale.ROOT));
    }
}
