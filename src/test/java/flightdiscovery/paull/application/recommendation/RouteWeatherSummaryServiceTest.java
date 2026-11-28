package flightdiscovery.paull.application.recommendation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.mock.MockFlightData;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.WeatherData;
import flightdiscovery.paull.domain.model.Waypoint;
import flightdiscovery.paull.domain.weather.MockWeatherService;

class RouteWeatherSummaryServiceTest {

    private static final LocalDateTime DEPARTURE = LocalDateTime.parse("2026-11-29T10:00");

    private final RouteWeatherSummaryService service = new RouteWeatherSummaryService();
    private final FlightRoute route = new FlightRoute("r", "r", "r", RouteType.GENERATED_TWO_WAYPOINTS, MockFlightData.GCLP,
            List.of(new Waypoint("Norte", 28.15, -15.45), new Waypoint("Oeste", 28.0, -15.80)),
            List.of("coast"), 0.0, 0.0, 80.0);

    @Test
    void eachPointIsQueriedAtItsEstimatedPassageTime() {
        List<LocalDateTime> requestedTimes = new ArrayList<>();
        MockWeatherService recording = new MockWeatherService() {
            @Override
            public WeatherData weatherFor(double latitude, double longitude, LocalDateTime time) {
                requestedTimes.add(time);
                return super.weatherFor(latitude, longitude, time);
            }
        };

        service.routeWeatherSummary(route, MockFlightData.GCLP, DEPARTURE, 60.0,
                recording.weatherFor(route), recording);

        // aeropuerto (salida), primer waypoint y ultimo waypoint, en orden creciente de hora
        List<LocalDateTime> pointTimes = requestedTimes.subList(requestedTimes.size() - 3, requestedTimes.size());
        assertEquals(DEPARTURE, pointTimes.get(0));
        assertTrue(pointTimes.get(1).isAfter(DEPARTURE), pointTimes.toString());
        assertTrue(pointTimes.get(2).isAfter(pointTimes.get(1)), pointTimes.toString());
        assertTrue(pointTimes.get(2).isBefore(DEPARTURE.plusMinutes(60)), pointTimes.toString());
    }

    @Test
    void withoutFlightDurationEveryPointUsesTheDepartureTime() {
        assertEquals(DEPARTURE, service.passageTime(route, MockFlightData.GCLP, route.waypoints().getLast(), DEPARTURE, 0.0));
    }
}
