package flightdiscovery.paull.api.catalog;

import java.time.LocalDate;

import com.fasterxml.jackson.annotation.JsonProperty;

public record FuelPriceResponse(
        String fuelType,
        double pricePerLiter,
        String currency,
        String source,
        LocalDate lastUpdated,
        @JsonProperty("isMock")
        boolean isMock
) {
}
