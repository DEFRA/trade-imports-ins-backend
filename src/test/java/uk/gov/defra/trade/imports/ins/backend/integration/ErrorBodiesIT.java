package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.json.JsonCompareMode;
import uk.gov.defra.trade.imports.ins.backend.testsupport.JsonBodies;

class ErrorBodiesIT extends IntegrationBase {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void listWithoutTheOrganisationHeader_shouldAnswerTheBadRequestProblemCarryingTheTraceId() throws Exception {
        mockMvc.perform(get("/notifications").header("x-cdp-request-id", "trace-400"))
            .andExpect(status().isBadRequest())
            .andExpect(content().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/bad-request",
                  "title": "Bad Request",
                  "status": 400,
                  "detail": "Missing required header Trade-Imports-Organisation-Id",
                  "traceId": "trace-400"
                }
                """, JsonCompareMode.STRICT));
    }

    @Test
    void listWithPageZero_shouldAnswerTheValidationProblemNamingThePage() throws Exception {
        mockMvc.perform(listNotificationsFor(ORGANISATION_ID)
                .param("page", "0")
                .header("x-cdp-request-id", "trace-page"))
            .andExpect(status().isBadRequest())
            .andExpect(content().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/validation-error",
                  "title": "Validation Error",
                  "status": 400,
                  "detail": "Validation failed for one or more fields",
                  "instance": "/notifications",
                  "traceId": "trace-page",
                  "errors": {"page": "must be greater than or equal to 1"}
                }
                """, JsonCompareMode.STRICT));
    }

    @Test
    void unknownPath_shouldAnswerTheNotFoundErrorBody() {
        ResponseEntity<String> response = restTemplate.getForEntity("/no-such-path", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        JsonBodies.strictExceptFieldMatching("timestamp", "\\d{4}-\\d{2}-\\d{2}T.+").assertIsMatch("""
            {
              "timestamp": "2026-01-01T00:00:00.000+00:00",
              "status": 404,
              "error": "Not Found",
              "path": "/no-such-path"
            }
            """, response.getBody());
    }
}
