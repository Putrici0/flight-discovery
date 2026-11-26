package flightdiscovery.paull.application.recommendation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.RouteOrientationAnalysis;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.Waypoint;
import flightdiscovery.paull.domain.repository.MockWaypointRepository;

class SunExposureServiceTest {

    // Coordenadas aproximadas de Gran Canaria (GCLP): el sol se calcula ahi.
    private static final double LAT = 27.93;
    private static final double LON = -15.39;
    private static final Waypoint DEPARTURE = new Waypoint("TEST", LAT, LON);
    private static final Airport DEPARTURE_AIRPORT = new Airport("TEST", "Test", LAT, LON);

    private static final String SUMMER_MORNING = "2026-08-25T09:00";
    private static final String SUMMER_EVENING = "2026-08-25T19:30";
    private static final String BEFORE_SUNRISE = "2026-08-25T06:30";

    private final SunExposureService service = new SunExposureService(new MockWaypointRepository());

    @Test
    void sunAzimuthIsAstronomicalAndDependsOnTimeOfDay() {
        double morning = service.sunAzimuthDegrees(SUMMER_MORNING, LAT, LON);
        double evening = service.sunAzimuthDegrees(SUMMER_EVENING, LAT, LON);

        assertTrue(morning > 60.0 && morning < 120.0, "morning sun should be roughly east: " + morning);
        assertTrue(evening > 240.0 && evening < 300.0, "evening sun should be roughly west: " + evening);
        assertEquals(0.0, service.sunAzimuthDegrees(BEFORE_SUNRISE, LAT, LON), 0.01);
    }

    @Test
    void sunAzimuthDependsOnSeasonNotOnlyOnClockTime() {
        // A la misma hora local, en invierno el sol esta mas al sur (azimut mayor por la manana).
        double summer = service.sunAzimuthDegrees("2026-06-21T10:00", LAT, LON);
        double winter = service.sunAzimuthDegrees("2026-12-21T10:00", LAT, LON);

        assertTrue(winter > summer + 20.0, "summer " + summer + " vs winter " + winter);
    }

    @Test
    void nightTimeExposureKeepsPenalty() {
        FlightRoute route = route("night", List.of(new Waypoint("North", LAT + 1.0, LON)));

        double score = service.sunExposureScore(route, DEPARTURE, 0.0, BEFORE_SUNRISE);

        assertEquals(15.0, score, 0.01);
        assertTrue(service.sunExposureSummary(score, 0.0).contains("luz solar baja"));
    }

    @Test
    void orientationAnalysisDescribesEachLeg() {
        FlightRoute route = route("east-west", List.of(
                new Waypoint("East", LAT, LON + 1.0),
                new Waypoint("North", LAT + 1.0, LON + 1.0)
        ));

        RouteOrientationAnalysis analysis = service.orientationAnalysis(
                route,
                DEPARTURE,
                service.sunAzimuthDegrees(SUMMER_MORNING, LAT, LON),
                SUMMER_MORNING
        );

        assertEquals(3, analysis.legs().size());
        assertEquals("FRONT", analysis.legs().getFirst().sunPosition());
        assertTrue(analysis.legs().getFirst().frontalSunPenalty() > 80.0);
        assertTrue(analysis.frontalSunLegs().contains("TEST -> East"));
    }

    @Test
    void routeAndReverseCanChangePreferenceWhenSolarPositionChanges() {
        FlightRoute outboundEast = route("east-route", List.of(
                new Waypoint("East", LAT, LON + 1.0),
                new Waypoint("East north", LAT + 0.1, LON + 1.0)
        ));
        FlightRoute reverse = service.reversedRouteVariant(outboundEast);

        RouteOrientationAnalysis morningForward = analysis(outboundEast, SUMMER_MORNING);
        RouteOrientationAnalysis morningReverse = analysis(reverse, SUMMER_MORNING);
        RouteOrientationAnalysis eveningForward = analysis(outboundEast, SUMMER_EVENING);
        RouteOrientationAnalysis eveningReverse = analysis(reverse, SUMMER_EVENING);

        assertTrue(morningReverse.orientationScore() > morningForward.orientationScore());
        assertTrue(eveningForward.orientationScore() > eveningReverse.orientationScore());
    }

    private RouteOrientationAnalysis analysis(FlightRoute route, String dateTime) {
        return service.orientationAnalysis(route, DEPARTURE, service.sunAzimuthDegrees(dateTime, LAT, LON), dateTime);
    }

    private FlightRoute route(String id, List<Waypoint> waypoints) {
        return new FlightRoute(id, id, id, RouteType.PREDEFINED, DEPARTURE_AIRPORT, waypoints,
                List.of("coast"), 0.0, 0.0, 90.0);
    }
}
