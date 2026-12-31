package uk.gov.defra.trade.imports.ins.backend.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static uk.gov.defra.trade.imports.ins.backend.filter.TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER;
import static uk.gov.defra.trade.imports.ins.backend.logging.LogFields.TENANT_ID;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import java.util.Map;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class TraderOrganisationHeaderFilterTest {

    private static final String TYPE_BAD_REQUEST =
        "https://api.cdp.defra.cloud/problems/bad-request";

    @Mock
    private FilterChain chain;

    private TraderOrganisationHeaderFilter filter;
    private final JsonMapper objectMapper = JsonMapper.builder().build();

    @BeforeEach
    void setup() {
        filter = new TraderOrganisationHeaderFilter(objectMapper);
    }

    @Test
    void shouldNotFilter_shouldSkip_whenMethodIsNotGet() {
        MockHttpServletRequest request = getNotificationsRequest();
        request.setMethod("POST");

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_shouldSkip_whenPathIsNotNotifications() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/health");
        request.setServletPath("/health");

        assertThat(filter.shouldNotFilter(request)).isTrue();
    }

    @Test
    void shouldNotFilter_shouldApply_whenGetNotifications() {
        assertThat(filter.shouldNotFilter(getNotificationsRequest())).isFalse();
    }

    @Test
    void doFilter_shouldContinueChain_whenOrganisationHeaderIsPresent() throws Exception {
        MockHttpServletRequest request = getNotificationsRequest();
        request.addHeader(ORGANISATION_ID_HEADER, "5900001");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(same(request), same(response));
    }

    @Test
    void doFilter_shouldPutTheOrganisationIdOnLinesOfTheRequestAndClearItAfterwards() {
        MockHttpServletRequest request = getNotificationsRequest();
        request.addHeader(ORGANISATION_ID_HEADER, "5900001");
        FilterChain loggingChain = (servletRequest, servletResponse) ->
            LoggerFactory.getLogger(TraderOrganisationHeaderFilterTest.class).info("Handled the request");

        List<ILoggingEvent> lines = loggedBy(TraderOrganisationHeaderFilterTest.class,
            () -> filter.doFilter(request, new MockHttpServletResponse(), loggingChain));

        assertThat(lines).singleElement()
            .satisfies(line -> assertThat(line.getMDCPropertyMap()).containsEntry(TENANT_ID, "5900001"));
        assertThat(MDC.get(TENANT_ID)).isNull();
    }

    @Test
    void doFilter_shouldReturnBadRequestProblem_whenOrganisationHeaderIsMissing() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(getNotificationsRequest(), response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertBadRequestProblem(response);
        JsonNode body = objectMapper.readTree(response.getContentAsString());
        assertThat(body.get("detail").asString()).contains(ORGANISATION_ID_HEADER);
    }

    @Test
    void doFilter_shouldReturnBadRequestProblem_whenOrganisationHeaderIsBlank() throws Exception {
        MockHttpServletRequest request = getNotificationsRequest();
        request.addHeader(ORGANISATION_ID_HEADER, "   ");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertBadRequestProblem(response);
    }

    @Test
    void doFilter_shouldLogOneWarningWithTheRefusalReason_whenOrganisationHeaderIsMissing() {
        List<ILoggingEvent> lines = loggedBy(TraderOrganisationHeaderFilter.class,
            () -> filter.doFilter(getNotificationsRequest(), new MockHttpServletResponse(), chain));

        assertOneLineWithFields(
            lines,
            Level.WARN,
            "Refused request",
            Map.of("event.reason", "organisation-header-missing"));
    }

    private static void assertBadRequestProblem(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        JsonNode body = JsonMapper.builder().build().readTree(response.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(body.get("type").asString()).isEqualTo(TYPE_BAD_REQUEST);
        assertThat(body.get("title").asString()).isEqualTo("Bad Request");
        assertThat(body.get("detail").asString()).contains(ORGANISATION_ID_HEADER);
    }

    private static MockHttpServletRequest getNotificationsRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/notifications");
        request.setServletPath("/notifications");
        return request;
    }
}
