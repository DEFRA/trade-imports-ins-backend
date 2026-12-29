package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.security.web.SecurityFilterChain;

@DirtiesContext
@TestPropertySource(properties = {
    "address-lookup.enabled=true",
    "address-lookup.api-url=http://localhost:8087/addresses",
    "address-lookup.tenant-id=11111111-1111-1111-1111-111111111111",
    "address-lookup.oauth-token-url=http://localhost:8087/token",
    "address-lookup.client-id=22222222-2222-2222-2222-222222222222",
    "address-lookup.client-scope=33333333-3333-3333-3333-333333333333/.default"})
class NoWebSecurityIT extends IntegrationBase {

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void notifications_shouldAnswerWithoutCredentials() throws Exception {
        mockMvc.perform(listNotificationsFor(ORGANISATION_ID))
            .andExpect(status().is2xxSuccessful());
    }

    @Test
    void health_shouldAnswerWithoutCredentials() throws Exception {
        mockMvc.perform(get("/health"))
            .andExpect(status().is2xxSuccessful());
    }

    @Test
    void context_shouldHaveNoSecurityFilterChain() {
        assertThat(applicationContext.getBeanNamesForType(SecurityFilterChain.class)).isEmpty();
    }

    @Test
    void context_shouldHaveNoDefaultUserDetailsService() {
        assertThat(applicationContext.getBeanNamesForType(UserDetailsService.class)).isEmpty();
    }
}
