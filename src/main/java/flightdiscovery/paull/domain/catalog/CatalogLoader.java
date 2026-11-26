package flightdiscovery.paull.domain.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import flightdiscovery.paull.domain.model.Aircraft;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.AirportFuelPrice;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.FuelPrice;
import flightdiscovery.paull.domain.model.FuelPriceSource;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.VisualWaypoint;
import flightdiscovery.paull.domain.model.Waypoint;

/**
 * Carga el catalogo (aeropuertos, aviones, waypoints, precios y rutas predefinidas) desde
 * los ficheros JSON de {@code src/main/resources/catalog} y lo valida.
 *
 * <p>Si algun dato es incoherente (identificadores repetidos, coordenadas fuera de rango,
 * referencias a aeropuertos que no existen, valores negativos...) la aplicacion no arranca y
 * el error lista todos los problemas encontrados, para corregirlos de una vez.</p>
 */
public final class CatalogLoader {

    public static final String DEFAULT_LOCATION = "catalog/";

    private static final ObjectMapper JSON = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    private CatalogLoader() {
    }

    /** Contenido validado del catalogo. */
    public record Catalog(
            List<Airport> airports,
            List<Aircraft> aircraft,
            List<VisualWaypoint> waypoints,
            List<FuelPrice> defaultFuelPrices,
            List<AirportFuelPrice> airportFuelPrices,
            List<FlightRoute> routes
    ) {
    }

    private record DefaultFuelPrice(String fuelType, double pricePerLiter) {
    }

    private record FuelPricesFile(List<DefaultFuelPrice> defaultPrices, List<AirportFuelPrice> airportPrices) {
    }

    private record RouteFile(
            String id,
            String name,
            String description,
            String departureAirportCode,
            List<Waypoint> waypoints,
            List<String> tags,
            double estimatedDistanceKm,
            double estimatedDurationMinutes,
            double scenicScore
    ) {
    }

    public static Catalog load() {
        return load(DEFAULT_LOCATION);
    }

    /** @param location carpeta del classpath que contiene los ficheros (terminada en '/') */
    public static Catalog load(String location) {
        List<Airport> airports = read(location + "airports.json", new TypeReference<>() { });
        List<Aircraft> aircraft = read(location + "aircraft.json", new TypeReference<>() { });
        List<VisualWaypoint> waypoints = read(location + "waypoints.json", new TypeReference<>() { });
        FuelPricesFile fuelPrices = read(location + "fuel-prices.json", new TypeReference<>() { });
        List<RouteFile> routeFiles = read(location + "routes.json", new TypeReference<>() { });

        List<String> errors = new ArrayList<>();
        validate(airports, aircraft, waypoints, fuelPrices, routeFiles, errors);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Invalid catalog in classpath:" + location + "\n - " + String.join("\n - ", errors));
        }

        Map<String, Airport> airportsByCode = airports.stream()
                .collect(Collectors.toMap(airport -> airport.code().toUpperCase(), Function.identity()));
        List<FuelPrice> defaultPrices = fuelPrices.defaultPrices().stream()
                .map(price -> new FuelPrice(price.fuelType(), price.pricePerLiter(), FuelPriceSource.MOCK))
                .toList();
        List<FlightRoute> routes = routeFiles.stream()
                .map(route -> new FlightRoute(route.id(), route.name(), route.description(), RouteType.PREDEFINED,
                        airportsByCode.get(route.departureAirportCode().toUpperCase()), List.copyOf(route.waypoints()),
                        List.copyOf(route.tags()), route.estimatedDistanceKm(), route.estimatedDurationMinutes(), route.scenicScore()))
                .toList();

        return new Catalog(List.copyOf(airports), List.copyOf(aircraft), List.copyOf(waypoints), defaultPrices,
                List.copyOf(fuelPrices.airportPrices()), routes);
    }

    private static void validate(
            List<Airport> airports,
            List<Aircraft> aircraft,
            List<VisualWaypoint> waypoints,
            FuelPricesFile fuelPrices,
            List<RouteFile> routes,
            List<String> errors
    ) {
        Set<String> airportCodes = new HashSet<>();
        for (Airport airport : airports) {
            String label = "airport " + airport.code();
            if (blank(airport.code()) || !airport.code().matches("[A-Za-z]{4}")) {
                errors.add(label + ": code must be a 4-letter ICAO code");
            } else if (!airportCodes.add(airport.code().toUpperCase())) {
                errors.add(label + ": duplicated code");
            }
            requireText(airport.name(), label + ": name is required", errors);
            validateCoordinates(airport.latitude(), airport.longitude(), label, errors);
        }

        Set<String> aircraftIds = new HashSet<>();
        for (Aircraft profile : aircraft) {
            String label = "aircraft " + profile.id();
            if (blank(profile.id()) || !aircraftIds.add(profile.id())) {
                errors.add(label + ": id is required and must be unique");
            }
            requireText(profile.name(), label + ": name is required", errors);
            requireText(profile.fuelType(), label + ": fuelType is required", errors);
            if (profile.cruiseSpeedKmh() <= 0) {
                errors.add(label + ": cruiseSpeedKmh must be > 0");
            }
            if (profile.fuelBurnLitersPerHour() <= 0) {
                errors.add(label + ": fuelBurnLitersPerHour must be > 0");
            }
            if (profile.recommendedReserveMinutes() < 0) {
                errors.add(label + ": recommendedReserveMinutes must be >= 0");
            }
        }

        Set<String> waypointIds = new HashSet<>();
        for (VisualWaypoint waypoint : waypoints) {
            String label = "waypoint " + waypoint.id();
            if (blank(waypoint.id()) || !waypointIds.add(waypoint.id())) {
                errors.add(label + ": id is required and must be unique");
            }
            requireText(waypoint.name(), label + ": name is required", errors);
            validateCoordinates(waypoint.latitude(), waypoint.longitude(), label, errors);
            if (waypoint.scenicValue() < 0 || waypoint.scenicValue() > 100) {
                errors.add(label + ": scenicValue must be between 0 and 100");
            }
            if (waypoint.tags() == null || waypoint.tags().isEmpty()) {
                errors.add(label + ": at least one tag is required");
            }
            if (waypoint.compatibleDepartureAirportCodes() == null) {
                errors.add(label + ": compatibleDepartureAirportCodes is required (may be empty)");
            } else {
                waypoint.compatibleDepartureAirportCodes().stream()
                        .filter(code -> !airportCodes.contains(code.toUpperCase()))
                        .forEach(code -> errors.add(label + ": unknown compatible airport " + code));
            }
            Double bearing = waypoint.preferredViewingBearingDegrees();
            if (bearing != null && (bearing < 0 || bearing >= 360)) {
                errors.add(label + ": preferredViewingBearingDegrees must be in [0, 360)");
            }
        }

        if (fuelPrices == null || fuelPrices.defaultPrices() == null || fuelPrices.airportPrices() == null) {
            errors.add("fuel-prices.json: defaultPrices and airportPrices are required");
        } else {
            fuelPrices.defaultPrices().stream()
                    .filter(price -> blank(price.fuelType()) || price.pricePerLiter() < 0)
                    .forEach(price -> errors.add("default fuel price " + price.fuelType() + ": fuelType and price >= 0 are required"));
            for (AirportFuelPrice price : fuelPrices.airportPrices()) {
                String label = "fuel price " + price.airportCode() + "/" + price.fuelType();
                if (price.airportCode() == null || !airportCodes.contains(price.airportCode().toUpperCase())) {
                    errors.add(label + ": unknown airport");
                }
                requireText(price.fuelType(), label + ": fuelType is required", errors);
                if (price.pricePerLiter() < 0) {
                    errors.add(label + ": pricePerLiter must be >= 0");
                }
            }
        }

        Set<String> routeIds = new HashSet<>();
        for (RouteFile route : routes) {
            String label = "route " + route.id();
            if (blank(route.id()) || !routeIds.add(route.id())) {
                errors.add(label + ": id is required and must be unique");
            }
            if (route.departureAirportCode() == null || !airportCodes.contains(route.departureAirportCode().toUpperCase())) {
                errors.add(label + ": unknown departure airport " + route.departureAirportCode());
            }
            if (route.waypoints() == null || route.waypoints().isEmpty()) {
                errors.add(label + ": at least one waypoint is required");
            } else {
                route.waypoints().forEach(point -> validateCoordinates(point.latitude(), point.longitude(),
                        label + " waypoint " + point.name(), errors));
            }
            if (route.tags() == null) {
                errors.add(label + ": tags are required (may be empty)");
            }
        }
    }

    private static void validateCoordinates(double latitude, double longitude, String label, List<String> errors) {
        if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180) {
            errors.add(label + ": coordinates out of range (" + latitude + ", " + longitude + ")");
        }
    }

    private static void requireText(String value, String message, List<String> errors) {
        if (blank(value)) {
            errors.add(message);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> T read(String resource, TypeReference<T> type) {
        try (InputStream input = CatalogLoader.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Catalog file not found in classpath: " + resource);
            }
            return JSON.readValue(input, type);
        } catch (IOException exception) {
            throw new IllegalStateException("Catalog file " + resource + " is not valid JSON: " + exception.getMessage(), exception);
        }
    }
}
