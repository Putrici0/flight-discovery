package flightdiscovery.paull.api.catalog;

import java.util.List;

/**
 * Aeropuerto del catalogo con su isla (calculada por coordenadas) y los precios de
 * combustible conocidos. Los precios marcados {@code isMock} son simulados.
 */
public record AirportResponse(
        String code,
        String name,
        double latitude,
        double longitude,
        String island,
        List<FuelPriceResponse> fuelPrices
) {
}
