package ch.admin.bit.jeap.context.testsupport;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EnvironmentProxyTest {

    @Test
    void proxyVariables_becomeJvmProperties() {
        assertThat(EnvironmentProxy.properties(Map.of(
                "https_proxy", "http://proxy.example.org:8080/",
                "HTTP_PROXY", "proxy.example.org:3128",
                "no_proxy", "localhost, 127.0.0.1, .example.org, internal-host")))
                .containsEntry("https.proxyHost", "proxy.example.org")
                .containsEntry("https.proxyPort", "8080")
                .containsEntry("http.proxyHost", "proxy.example.org")
                .containsEntry("http.proxyPort", "3128")
                .containsEntry("http.nonProxyHosts", "localhost|127.0.0.1|*.example.org|internal-host");
    }

    @Test
    void withoutProxyVariables_nothingIsSet() {
        assertThat(EnvironmentProxy.properties(Map.of("no_proxy", ".example.org"))).isEmpty();
        assertThat(EnvironmentProxy.properties(Map.of())).isEmpty();
    }

    @Test
    void localhostIsNeverProxied() {
        assertThat(EnvironmentProxy.nonProxyHosts(null)).isEqualTo("localhost|127.0.0.1");
        assertThat(EnvironmentProxy.nonProxyHosts("*")).isEqualTo("localhost|127.0.0.1");
    }
}
