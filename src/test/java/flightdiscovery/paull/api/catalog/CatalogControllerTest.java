package flightdiscovery.paull.api.catalog;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void listsAirportsWithIslandAndFuelPrices() throws Exception {
        mockMvc.perform(get("/api/airports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].code", hasItem("GCLP")))
                .andExpect(jsonPath("$[?(@.code == 'GCLP')].island", hasItem("Gran Canaria")))
                .andExpect(jsonPath("$[?(@.code == 'GCXO')].island", hasItem("Tenerife")))
                .andExpect(jsonPath("$[0].fuelPrices[0].fuelType").exists())
                .andExpect(jsonPath("$[0].fuelPrices[0].isMock").isBoolean());
    }

    @Test
    void returnsOneAirportOr404() throws Exception {
        mockMvc.perform(get("/api/airports/gcts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("GCTS"));
        mockMvc.perform(get("/api/airports/XXXX"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Unknown airport XXXX"));
    }

    @Test
    void returnsDaylightWindowForAnAirportAndDate() throws Exception {
        mockMvc.perform(get("/api/airports/GCLP/daylight").param("date", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.airport").value("GCLP"))
                .andExpect(jsonPath("$.sunrise", startsWith("2026-11-30T07:")))
                .andExpect(jsonPath("$.sunset", startsWith("2026-11-30T18:")))
                .andExpect(jsonPath("$.latestLandingTime", startsWith("2026-11-30T18:")))
                .andExpect(jsonPath("$.landingMarginMinutes").isNumber());
        mockMvc.perform(get("/api/airports/XXXX/daylight").param("date", "2026-11-30"))
                .andExpect(status().isNotFound());
    }

    @Test
    void listsAircraftProfiles() throws Exception {
        mockMvc.perform(get("/api/aircraft"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem("cessna-172")))
                .andExpect(jsonPath("$[0].cruiseSpeedKmh", greaterThan(0.0)))
                .andExpect(jsonPath("$[0].recommendedReserveMinutes").isNumber());
    }

    @Test
    void filtersWaypointsByAirportIslandAndTag() throws Exception {
        mockMvc.perform(get("/api/waypoints").param("airport", "GCXO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].island", everyItem(is("Tenerife"))))
                .andExpect(jsonPath("$[*].name", hasItem("Teide")))
                .andExpect(jsonPath("$[*].tags[*]", not(hasItem("inter-island"))));

        mockMvc.perform(get("/api/waypoints").param("island", "gran canaria").param("tag", "mountain"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].island", everyItem(is("Gran Canaria"))))
                .andExpect(jsonPath("$[*].tags", everyItem(hasItem("mountain"))));

        mockMvc.perform(get("/api/waypoints").param("island", "Atlantida"))
                .andExpect(status().isBadRequest());
    }
}
