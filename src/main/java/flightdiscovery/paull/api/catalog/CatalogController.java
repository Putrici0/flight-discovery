package flightdiscovery.paull.api.catalog;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import flightdiscovery.paull.application.recommendation.RecommendationTimeService;
import flightdiscovery.paull.domain.geo.CanaryIsland;
import flightdiscovery.paull.domain.model.Aircraft;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.InterIslandPolicy;
import flightdiscovery.paull.domain.model.VisualWaypoint;
import flightdiscovery.paull.domain.repository.MockAircraftRepository;
import flightdiscovery.paull.domain.repository.MockAirportRepository;
import flightdiscovery.paull.domain.repository.MockFuelPriceRepository;
import flightdiscovery.paull.domain.repository.MockWaypointRepository;
import flightdiscovery.paull.domain.sun.DaylightService.DaylightLimit;

/**
 * Catalogo de aeropuertos, aviones y waypoints. El frontend lo usa para no tener estos
 * datos duplicados en su propio codigo.
 */
@RestController
@RequestMapping("/api")
public class CatalogController {

    private final MockAirportRepository airportRepository;
    private final MockAircraftRepository aircraftRepository;
    private final MockWaypointRepository waypointRepository;
    private final MockFuelPriceRepository fuelPriceRepository;
    private final RecommendationTimeService recommendationTimeService;

    private static final DateTimeFormatter LOCAL_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    public CatalogController(
            MockAirportRepository airportRepository,
            MockAircraftRepository aircraftRepository,
            MockWaypointRepository waypointRepository,
            MockFuelPriceRepository fuelPriceRepository,
            RecommendationTimeService recommendationTimeService
    ) {
        this.airportRepository = airportRepository;
        this.aircraftRepository = aircraftRepository;
        this.waypointRepository = waypointRepository;
        this.fuelPriceRepository = fuelPriceRepository;
        this.recommendationTimeService = recommendationTimeService;
    }

    @GetMapping("/airports")
    public List<AirportResponse> airports() {
        return airportRepository.findAll().stream().map(this::toResponse).toList();
    }

    @GetMapping("/airports/{code}")
    public AirportResponse airport(@PathVariable String code) {
        return airportRepository.findByCode(code)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown airport " + code));
    }

    /** Amanecer, ocaso y hora limite orientativa de aterrizaje de un dia en un aeropuerto. */
    @GetMapping("/airports/{code}/daylight")
    public AirportDaylightResponse daylight(
            @PathVariable String code,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        Airport airport = airportRepository.findByCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown airport " + code));
        DaylightLimit limit = recommendationTimeService.daylightLimit(
                date.atTime(12, 0).format(LOCAL_TIME_FORMAT), airport);
        return new AirportDaylightResponse(
                airport.code(),
                date.toString(),
                format(limit.window().civilDawn()),
                format(limit.window().sunrise()),
                format(limit.window().sunset()),
                format(limit.window().civilDusk()),
                format(limit.latestLandingTime()),
                recommendationTimeService.daylightLandingMarginMinutes()
        );
    }

    private static String format(LocalDateTime value) {
        return value == null ? null : value.format(LOCAL_TIME_FORMAT);
    }

    @GetMapping("/aircraft")
    public List<AircraftResponse> aircraft() {
        return aircraftRepository.findAll().stream().map(this::toResponse).toList();
    }

    /**
     * Waypoints visuales, opcionalmente filtrados por isla (nombre o codigo, p. ej.
     * {@code TENERIFE}), por la isla de un aeropuerto ({@code airport=GCXO}) o por etiqueta.
     */
    @GetMapping("/waypoints")
    public List<WaypointResponse> waypoints(
            @RequestParam(required = false) String airport,
            @RequestParam(required = false) String island,
            @RequestParam(required = false) String tag
    ) {
        CanaryIsland islandFilter = resolveIslandFilter(airport, island);
        return waypointRepository.findAll().stream()
                .filter(waypoint -> islandFilter == null || islandOf(waypoint) == islandFilter)
                .filter(waypoint -> tag == null || tag.isBlank()
                        || waypoint.tags().stream().anyMatch(value -> value.equalsIgnoreCase(tag.trim())))
                .sorted(Comparator.comparing(VisualWaypoint::scenicValue).reversed().thenComparing(VisualWaypoint::name))
                .map(this::toResponse)
                .toList();
    }

    private CanaryIsland resolveIslandFilter(String airportCode, String island) {
        if (island != null && !island.isBlank()) {
            String normalized = island.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
            for (CanaryIsland value : CanaryIsland.values()) {
                if (value.name().equals(normalized) || value.displayName().equalsIgnoreCase(island.trim())) {
                    return value;
                }
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown island " + island);
        }
        if (airportCode != null && !airportCode.isBlank()) {
            Airport airport = airportRepository.findByCode(airportCode)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown airport " + airportCode));
            return CanaryIsland.of(airport.latitude(), airport.longitude());
        }
        return null;
    }

    private AirportResponse toResponse(Airport airport) {
        List<FuelPriceResponse> fuelPrices = fuelPriceRepository.findAllAirportFuelPrices().stream()
                .filter(price -> price.airportCode().equalsIgnoreCase(airport.code()))
                .map(price -> new FuelPriceResponse(price.fuelType(), price.pricePerLiter(), price.currency(),
                        price.source(), price.lastUpdated(), price.isMock()))
                .toList();
        return new AirportResponse(airport.code(), airport.name(), airport.latitude(), airport.longitude(),
                CanaryIsland.of(airport.latitude(), airport.longitude()).displayName(), fuelPrices);
    }

    private AircraftResponse toResponse(Aircraft aircraft) {
        return new AircraftResponse(aircraft.id(), aircraft.name(), aircraft.cruiseSpeedKmh(), aircraft.fuelBurnLitersPerHour(),
                aircraft.fuelType(), aircraft.maxEnduranceHours(), aircraft.recommendedReserveMinutes());
    }

    private WaypointResponse toResponse(VisualWaypoint waypoint) {
        return new WaypointResponse(waypoint.id(), waypoint.name(), waypoint.latitude(), waypoint.longitude(),
                islandOf(waypoint).displayName(), InterIslandPolicy.withoutInterIslandTags(waypoint.tags()), waypoint.scenicValue());
    }

    private CanaryIsland islandOf(VisualWaypoint waypoint) {
        return CanaryIsland.of(waypoint.latitude(), waypoint.longitude());
    }
}
