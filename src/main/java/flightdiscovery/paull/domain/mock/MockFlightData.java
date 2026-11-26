package flightdiscovery.paull.domain.mock;

import java.util.List;

import flightdiscovery.paull.domain.catalog.CatalogLoader;
import flightdiscovery.paull.domain.catalog.CatalogLoader.Catalog;
import flightdiscovery.paull.domain.model.Aircraft;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.AirportFuelPrice;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.FuelPrice;
import flightdiscovery.paull.domain.model.VisualWaypoint;

/**
 * Acceso estatico al catalogo de datos simulados (mock).
 *
 * <p>Los datos ya no estan escritos en codigo: se cargan y validan una sola vez desde los
 * ficheros JSON de {@code src/main/resources/catalog} mediante {@link CatalogLoader}. Para
 * anadir o corregir aeropuertos, aviones, waypoints, precios o rutas predefinidas basta con
 * editar esos ficheros.</p>
 */
public final class MockFlightData {

    private static final Catalog CATALOG = CatalogLoader.load();

    public static final Airport GCLP = airport("GCLP");
    public static final Airport GCTS = airport("GCTS");
    public static final Airport GCXO = airport("GCXO");

    private MockFlightData() {
    }

    public static List<Airport> airports() {
        return CATALOG.airports();
    }

    public static List<Aircraft> aircraft() {
        return CATALOG.aircraft();
    }

    public static List<FuelPrice> fuelPrices() {
        return CATALOG.defaultFuelPrices();
    }

    public static List<AirportFuelPrice> airportFuelPrices() {
        return CATALOG.airportFuelPrices();
    }

    public static List<FlightRoute> routes() {
        return CATALOG.routes();
    }

    public static List<VisualWaypoint> visualWaypoints() {
        return CATALOG.waypoints();
    }

    private static Airport airport(String code) {
        return CATALOG.airports().stream()
                .filter(airport -> airport.code().equalsIgnoreCase(code))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Catalog must include airport " + code));
    }
}
