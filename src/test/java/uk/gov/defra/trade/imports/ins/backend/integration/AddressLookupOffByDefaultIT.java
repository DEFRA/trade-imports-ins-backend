package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

class AddressLookupOffByDefaultIT extends IntegrationBase {

    @Test
    void addressLookup_shouldNotBeServed_whenAddressLookupEnabledIsUnset() throws Exception {
        mockMvc.perform(get("/address-lookup").param("postcode", "SW1A 2AA"))
            .andExpect(status().isNotFound());
    }
}
