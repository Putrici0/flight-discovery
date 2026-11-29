package flightdiscovery.paull.api.recommendation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Con la configuracion por defecto el endpoint de depuracion no existe. */
@SpringBootTest
@AutoConfigureMockMvc
class RecommendationDebugDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void debugEndpointIsNotFoundByDefault() throws Exception {
        String requestBody = """
                {
                  "departureAirport": "GCLP",
                  "availableFlightTimeMinutes": 90,
                  "aircraftId": "cessna-172",
                  "preference": "coast",
                  "safetyMarginPercent": 15,
                  "plannedDepartureDateTime": "2026-08-25T10:00"
                }
                """;

        mockMvc.perform(post("/api/recommendations/debug")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isNotFound());
    }
}
