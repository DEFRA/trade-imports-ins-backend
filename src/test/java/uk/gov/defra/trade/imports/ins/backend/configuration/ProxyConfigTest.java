package uk.gov.defra.trade.imports.ins.backend.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.asWrittenByEcsEncoder;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertLogsStandInFor;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLine;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.net.ProxySelector;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;

class ProxyConfigTest {

    private final ProxyConfig proxyConfig = new ProxyConfig();

    @AfterEach
    void clearProxyProperties() {
        System.clearProperty("http.proxyHost");
        System.clearProperty("http.proxyPort");
        System.clearProperty("https.proxyHost");
        System.clearProperty("https.proxyPort");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://proxy-user:s3cret-password@proxy example:3128",
        "proxy-user:s3cret-password@proxy.example:3128",
        "http://proxy-user:s3cret@password@proxy.example:3128"
    })
    void configureProxy_unusableUrlWithCredentials_logsRedactedUrlWithNoPartOfTheUserInfoInTheLine(String proxyUrl) {
        ReflectionTestUtils.setField(proxyConfig, "httpProxy", proxyUrl);

        List<ILoggingEvent> events = loggedBy(ProxyConfig.class, proxyConfig::configureProxy);

        assertThat(System.getProperty("http.proxyHost")).isNull();
        assertThat(events).isNotEmpty().allSatisfy(event -> {
            assertThat(String.valueOf(keyValues(event).get(LogFields.TENANT_MESSAGE)))
                .contains("***@")
                .doesNotContain("proxy-user")
                .doesNotContain("password");
            assertThat(event.getFormattedMessage())
                .doesNotContain("proxy-user")
                .doesNotContain("password");
            assertThat(asWrittenByEcsEncoder(event).toString())
                .doesNotContain("proxy-user")
                .doesNotContain("password")
                .doesNotContain("s3cret");
        });
    }

    @Test
    void configureProxy_unparseableUrl_setsNoProxyAndLogsOneErrorLineWithTheRedactedUrlAndTheParseReasonAndTheStandInAsItsCause() {
        ReflectionTestUtils.setField(proxyConfig, "httpProxy", "http://proxy-user:s3cret-password@proxy example:3128");

        List<ILoggingEvent> events = loggedBy(ProxyConfig.class, proxyConfig::configureProxy);

        assertThat(System.getProperty("http.proxyHost")).isNull();
        ILoggingEvent event = assertOneLine(events, Level.ERROR, "Failed to parse HTTP_PROXY");
        assertThat(keyValues(event))
            .isEqualTo(Map.of(
                LogFields.EVENT_REASON, "Illegal character in authority",
                LogFields.TENANT_MESSAGE, "proxy http://***@proxy example:3128"));
        assertLogsStandInFor(event, IllegalArgumentException.class);
    }

    @Test
    void configureProxy_portOutOfRange_logsOneErrorLineWithTheUrlAndNoEventReason() {
        ReflectionTestUtils.setField(proxyConfig, "httpProxy", "http://proxy.example:99999");

        List<ILoggingEvent> events = loggedBy(ProxyConfig.class, proxyConfig::configureProxy);

        ILoggingEvent event = assertOneLine(events, Level.ERROR, "Failed to parse HTTP_PROXY");
        assertThat(keyValues(event))
            .isEqualTo(Map.of(LogFields.TENANT_MESSAGE, "proxy http://proxy.example:99999"));
        assertLogsStandInFor(event, IllegalArgumentException.class);
    }

    @Test
    void configureProxy_urlWithoutPort_logsWarningAndLeavesConnectionsDirect() {
        ReflectionTestUtils.setField(proxyConfig, "httpProxy", "http://proxy.example");

        List<ILoggingEvent> events = loggedBy(ProxyConfig.class, proxyConfig::configureProxy);

        assertThat(System.getProperty("http.proxyHost")).isNull();
        assertOneLineWithFields(
            events,
            Level.WARN,
            "Invalid HTTP_PROXY format, expected http://host:port",
            Map.of(LogFields.TENANT_MESSAGE, "proxy http://proxy.example"));
    }

    @Test
    void configureProxy_validUrl_setsHttpProxyHostAndHttpsProxyPortAndLogsHostAndPort() {
        ProxySelector originalSelector = ProxySelector.getDefault();
        ReflectionTestUtils.setField(proxyConfig, "httpProxy", "http://proxy.example:3128");

        try {
            List<ILoggingEvent> events = loggedBy(ProxyConfig.class, proxyConfig::configureProxy);

            assertThat(System.getProperty("http.proxyHost")).isEqualTo("proxy.example");
            assertThat(System.getProperty("https.proxyPort")).isEqualTo("3128");
            assertOneLineWithFields(
                events,
                Level.INFO,
                "HTTP proxy configured",
                Map.of(LogFields.TENANT_MESSAGE, "host proxy.example, port 3128"));
        } finally {
            ProxySelector.setDefault(originalSelector);
        }
    }

    @Test
    void redactCredentials_replacesUserInfoAndKeepsSchemeHostAndPort() {
        assertThat(ProxyConfig.redactCredentials("http://user:secret@proxy.example:3128"))
            .isEqualTo("http://***@proxy.example:3128");
    }

    @Test
    void redactCredentials_leavesUrlWithoutCredentialsUnchanged() {
        assertThat(ProxyConfig.redactCredentials("http://proxy.example:3128"))
            .isEqualTo("http://proxy.example:3128");
    }
}
