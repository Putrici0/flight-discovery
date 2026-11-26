package flightdiscovery.paull.domain.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.catalog.CatalogLoader.Catalog;
import flightdiscovery.paull.domain.model.RouteType;

class CatalogLoaderTest {

    @Test
    void loadsTheDefaultCatalog() {
        Catalog catalog = CatalogLoader.load();

        assertEquals(3, catalog.airports().size());
        assertEquals(3, catalog.aircraft().size());
        assertEquals(96, catalog.waypoints().size());
        assertTrue(catalog.airportFuelPrices().size() >= 9);
        assertTrue(catalog.routes().stream().allMatch(route -> route.routeType() == RouteType.PREDEFINED));
        assertTrue(catalog.routes().stream().allMatch(route -> route.departureAirport() != null));
    }

    @Test
    void reportsEveryProblemOfAnInvalidCatalog() {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> CatalogLoader.load("catalog-invalid/"));
        String message = error.getMessage();

        assertTrue(message.contains("airport GCLP: duplicated code"), message);
        assertTrue(message.contains("code must be a 4-letter ICAO code"), message);
        assertTrue(message.contains("coordinates out of range"), message);
        assertTrue(message.contains("aircraft plane: cruiseSpeedKmh must be > 0"), message);
        assertTrue(message.contains("waypoint wp: scenicValue must be between 0 and 100"), message);
        assertTrue(message.contains("waypoint wp: unknown compatible airport ZZZZ"), message);
        assertTrue(message.contains("fuel price ZZZZ/AVGAS_100LL: unknown airport"), message);
        assertTrue(message.contains("route r1: unknown departure airport ZZZZ"), message);
        assertTrue(message.contains("route r1: at least one waypoint is required"), message);
    }

    @Test
    void missingFolderGivesAClearError() {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> CatalogLoader.load("no-such-folder/"));

        assertTrue(error.getMessage().contains("Catalog file not found"), error.getMessage());
    }
}
