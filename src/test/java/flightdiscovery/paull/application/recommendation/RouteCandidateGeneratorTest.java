package flightdiscovery.paull.application.recommendation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.calculation.RouteCalculationService;
import flightdiscovery.paull.domain.geo.CanaryIsland;
import flightdiscovery.paull.domain.mock.MockFlightData;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.InterIslandPolicy;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.Waypoint;
import flightdiscovery.paull.domain.repository.MockWaypointRepository;

class RouteCandidateGeneratorTest {

    private static final double SPEED = 226.0;

    private final RouteCalculationService routeCalculationService = new RouteCalculationService();
    private final RouteSimilarityService similarityService = new RouteSimilarityService();
    private final RouteCandidateGenerator generator = new RouteCandidateGenerator(new MockWaypointRepository(), routeCalculationService);

    // ------------------------------------------------------------------ estructura de las rutas

    @Test
    void routesAreCircularFromTheDepartureAirport() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 90, SPEED, "coast");

        assertFalse(routes.isEmpty());
        assertTrue(routes.stream().allMatch(route -> route.departureAirport().code().equals("GCLP")));
        assertTrue(routes.stream().allMatch(route -> route.id().startsWith("generated-")));
    }

    @Test
    void routesNeverRepeatAWaypoint() {
        for (double minutes : List.of(30.0, 90.0, 180.0)) {
            List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, minutes, SPEED, "panoramic");
            assertTrue(routes.stream().allMatch(route -> route.waypoints().size()
                    == route.waypoints().stream().map(Waypoint::name).distinct().count()));
        }
    }

    @Test
    void routeTypeAndIdMatchWaypointCount() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 120, SPEED, "coast");

        for (FlightRoute route : routes) {
            int size = route.waypoints().size();
            RouteType expected = size == 1 ? RouteType.GENERATED_ONE_WAYPOINT
                    : size == 2 ? RouteType.GENERATED_TWO_WAYPOINTS
                    : RouteType.GENERATED_THREE_OR_MORE_WAYPOINTS;
            assertEquals(expected, route.routeType(), route.id());
            String prefix = size == 1 ? "generated-one-gclp-" : size == 2 ? "generated-two-gclp-" : "generated-three-plus-gclp-";
            assertTrue(route.id().startsWith(prefix), route.id());
        }
        assertEquals(routes.size(), routes.stream().map(FlightRoute::id).distinct().count());
    }

    @Test
    void routesRespectWaypointLimitAndKeepTagsAndScenicValue() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 180, SPEED, "mountain");

        assertTrue(routes.stream().allMatch(route -> route.waypoints().size() <= RouteCandidateGenerator.MAX_WAYPOINTS_PER_ROUTE));
        assertTrue(routes.stream().allMatch(route -> !route.tags().isEmpty() && route.scenicScore() > 0.0));
        assertTrue(routes.stream().allMatch(route -> route.tags().size() == route.tags().stream().distinct().count()));
    }

    @Test
    void everyMultiWaypointRouteIsReturnedInBothDirections() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 120, SPEED, "coast");
        Set<String> ids = routes.stream().map(FlightRoute::id).collect(Collectors.toSet());

        routes.stream()
                .filter(route -> route.waypoints().size() > 1 && !route.id().endsWith("-reverse"))
                .forEach(route -> assertTrue(ids.contains(route.id() + "-reverse"), route.id()));
    }

    // ------------------------------------------------------------------ tiempo

    @Test
    void allRoutesFitTheTimeLimit() {
        for (double minutes : List.of(20.0, 60.0, 120.0, 200.0)) {
            List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, minutes, SPEED, "coast");
            assertTrue(routes.stream().allMatch(route -> estimatedMinutes(route) <= minutes * 1.25 + 0.01),
                    "limit for " + minutes);
        }
    }

    @Test
    void moreTimeProducesLongerRoutes() {
        double shortBest = longest(generator.generate(MockFlightData.GCLP, 30, SPEED, "coast"));
        double longBest = longest(generator.generate(MockFlightData.GCLP, 120, SPEED, "coast"));

        assertTrue(longBest > shortBest * 2.0, shortBest + " vs " + longBest);
    }

    @Test
    void bestRoutesUseMostOfTheUsefulTime() {
        // Los primeros candidatos (mejor valorados) deben acercarse al objetivo del 85 % del tiempo util,
        // contando el tiempo de observacion que se anadira despues (hasta 30 min en rutas locales).
        for (double minutes : List.of(40.0, 60.0, 90.0)) {
            List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, minutes, SPEED, "coast");
            double best = longest(routes);
            assertTrue(best + 30.0 >= minutes * 0.7, "useful " + minutes + " best base " + best);
        }
    }

    @Test
    void shortUsefulTimeStillReturnsRoutes() {
        assertFalse(generator.generate(MockFlightData.GCLP, 15, SPEED, "coast").isEmpty());
    }

    // ------------------------------------------------------------------ diversidad

    @Test
    void returnedCandidatesAreNotNearDuplicates() {
        List<FlightRoute> routes = forwardOnly(generator.generate(MockFlightData.GCLP, 120, SPEED, "coast"));

        for (int i = 0; i < routes.size(); i++) {
            for (int j = i + 1; j < routes.size(); j++) {
                assertTrue(similarityService.similarity(routes.get(i), routes.get(j)) < RouteSimilarityService.SIMILARITY_THRESHOLD,
                        routes.get(i).id() + " ~ " + routes.get(j).id());
            }
        }
    }

    @Test
    void candidatesCoverDifferentAreasOfTheIsland() {
        List<FlightRoute> routes = forwardOnly(generator.generate(MockFlightData.GCLP, 90, SPEED, "panoramic"));
        Set<String> waypoints = routes.stream()
                .flatMap(route -> route.waypoints().stream().map(Waypoint::name))
                .collect(Collectors.toSet());

        assertTrue(routes.size() >= 15, "candidates " + routes.size());
        assertTrue(waypoints.size() >= 25, "distinct waypoints " + waypoints.size());
    }

    @Test
    void preferenceChangesWhichCandidatesComeFirst() {
        List<FlightRoute> coast = forwardOnly(generator.generate(MockFlightData.GCLP, 90, SPEED, "coast")).subList(0, 10);
        List<FlightRoute> mountain = forwardOnly(generator.generate(MockFlightData.GCLP, 90, SPEED, "mountain")).subList(0, 10);

        assertTrue(coast.stream().filter(route -> route.tags().contains("coast")).count() >= 8);
        assertTrue(mountain.stream().filter(route -> route.tags().contains("mountain")).count() >= 8);
        assertFalse(new HashSet<>(ids(coast)).equals(new HashSet<>(ids(mountain))));
    }

    // ------------------------------------------------------------------ islas

    @Test
    void localRoutesStayOnTheDepartureIsland() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 90, SPEED, "coast");

        assertTrue(routes.stream().noneMatch(InterIslandPolicy::isInterIslandRoute));
        assertTrue(routes.stream().flatMap(route -> route.waypoints().stream())
                .allMatch(waypoint -> CanaryIsland.of(waypoint.latitude(), waypoint.longitude()) == CanaryIsland.GRAN_CANARIA));
    }

    @Test
    void tenerifeLandmarksAreLocalWhenDepartingFromTenerife() {
        // Antes el Teide estaba marcado como "inter-island" y nunca se proponia saliendo de Tenerife.
        List<FlightRoute> routes = generator.generate(MockFlightData.GCXO, 90, SPEED, "mountain");

        assertTrue(routes.stream().anyMatch(route -> route.waypoints().stream().anyMatch(waypoint -> waypoint.name().equals("Teide"))));
        assertTrue(routes.stream().noneMatch(InterIslandPolicy::isInterIslandRoute));
    }

    @Test
    void interIslandRoutesAppearWhenTheIslandCannotFillTheTime() {
        RouteGenerationResult result = generator.generateWithDebug(MockFlightData.GCLP, 166, SPEED, "coast");

        assertTrue(result.interIslandJustified());
        assertTrue(result.routes().stream().anyMatch(InterIslandPolicy::isInterIslandRoute));
        assertTrue(result.routes().stream()
                .filter(InterIslandPolicy::isInterIslandRoute)
                .allMatch(route -> route.tags().contains(InterIslandPolicy.INTER_ISLAND_TAG)));
    }

    @Test
    void interIslandRoutesAreNotGeneratedWhenTheIslandIsEnough() {
        RouteGenerationResult result = generator.generateWithDebug(MockFlightData.GCLP, 60, SPEED, "coast");

        assertFalse(result.interIslandJustified());
        assertTrue(result.routes().stream().noneMatch(InterIslandPolicy::isInterIslandRoute));
    }

    @Test
    void interIslandPreferenceEnablesInterIslandRoutes() {
        RouteGenerationResult result = generator.generateWithDebug(MockFlightData.GCLP, 120, SPEED, "inter-island");

        assertTrue(result.interIslandJustified());
        assertTrue(result.routes().stream().anyMatch(InterIslandPolicy::isInterIslandRoute));
    }

    // ------------------------------------------------------------------ geometria

    @Test
    void routesDoNotMakeNearUTurnsBetweenWaypoints() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 150, SPEED, "panoramic");

        for (FlightRoute route : routes) {
            List<Waypoint> points = route.waypoints();
            if (points.size() < 2) {
                continue;
            }
            for (int i = 0; i < points.size() - 1; i++) {
                Waypoint previous = i == 0 ? airport(route) : points.get(i - 1);
                double incoming = bearing(previous, points.get(i));
                double outgoing = bearing(points.get(i), points.get(i + 1));
                assertTrue(RouteGeometry.turnAngleDegrees(incoming, outgoing) <= RouteCandidateGenerator.MAX_TURN_ANGLE_DEGREES + 0.01,
                        route.id());
            }
        }
    }

    @Test
    void routesDoNotCrossThemselves() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 150, SPEED, "panoramic");

        for (FlightRoute route : routes) {
            List<RouteGeometry.Point> points = new java.util.ArrayList<>();
            Waypoint airport = airport(route);
            points.add(RouteGeometry.project(airport.latitude(), airport.longitude(), airport.latitude()));
            route.waypoints().forEach(waypoint ->
                    points.add(RouteGeometry.project(waypoint.latitude(), waypoint.longitude(), airport.latitude())));
            points.add(points.getFirst());
            for (int i = 0; i < points.size() - 1; i++) {
                for (int j = i + 2; j < points.size() - 1; j++) {
                    if (i == 0 && j == points.size() - 2) {
                        continue; // primer y ultimo tramo comparten el aeropuerto
                    }
                    assertFalse(RouteGeometry.segmentsCross(points.get(i), points.get(i + 1), points.get(j), points.get(j + 1)),
                            route.id());
                }
            }
        }
    }

    @Test
    void longIntermediateLegsDoNotFlyBackOverTheDepartureAirport() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 166, SPEED, "coast");
        Waypoint airport = airport(routes.getFirst());
        RouteGeometry.Point home = RouteGeometry.project(airport.latitude(), airport.longitude(), airport.latitude());

        for (FlightRoute route : routes) {
            List<Waypoint> points = route.waypoints();
            for (int i = 0; i < points.size() - 1; i++) {
                RouteGeometry.Point from = RouteGeometry.project(points.get(i).latitude(), points.get(i).longitude(), airport.latitude());
                RouteGeometry.Point to = RouteGeometry.project(points.get(i + 1).latitude(), points.get(i + 1).longitude(), airport.latitude());
                if (Math.hypot(to.x() - from.x(), to.y() - from.y()) > 60.0) {
                    assertTrue(RouteGeometry.distanceToSegmentKm(home, from, to) >= 20.0, route.id());
                }
            }
        }
    }

    @Test
    void interIslandRoutesAreNamedAsSuch() {
        List<FlightRoute> routes = generator.generate(MockFlightData.GCLP, 166, SPEED, "coast");

        assertTrue(routes.stream().filter(InterIslandPolicy::isInterIslandRoute)
                .allMatch(route -> route.name().startsWith("Ruta entre islas")));
    }

    // ------------------------------------------------------------------ rendimiento y debug

    @Test
    void generationIsFast() {
        generator.generate(MockFlightData.GCLP, 120, SPEED, "coast"); // calentamiento JIT
        long start = System.nanoTime();
        generator.generate(MockFlightData.GCLP, 166, SPEED, "panoramic");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertTrue(elapsedMs < 1500, "generation took " + elapsedMs + " ms");
    }

    @Test
    void debugResultExposesSearchStatistics() {
        RouteGenerationResult result = generator.generateWithDebug(MockFlightData.GCLP, 120, SPEED, "coast");

        assertTrue(result.compatibleWaypointCount() > 0);
        assertTrue(result.generatedCandidateRoutes() >= result.routes().size() / 2);
        assertTrue(result.routes().size() <= RouteCandidateGenerator.MAX_SELECTED_CANDIDATES * 2);
        assertFalse(result.discardedRoutes().isEmpty());
    }

    @Test
    void generationIsDeterministic() {
        List<String> first = ids(generator.generate(MockFlightData.GCLP, 120, SPEED, "coast"));
        List<String> second = ids(generator.generate(MockFlightData.GCLP, 120, SPEED, "coast"));

        assertEquals(first, second);
    }

    // ------------------------------------------------------------------ utilidades

    private List<FlightRoute> forwardOnly(List<FlightRoute> routes) {
        return routes.stream().filter(route -> !route.id().endsWith("-reverse")).toList();
    }

    private List<String> ids(List<FlightRoute> routes) {
        return routes.stream().map(FlightRoute::id).toList();
    }

    private double longest(List<FlightRoute> routes) {
        return routes.stream().mapToDouble(this::estimatedMinutes).max().orElse(0.0);
    }

    private double estimatedMinutes(FlightRoute route) {
        return routeCalculationService.totalDistanceKm(route) / SPEED * 60.0;
    }

    private Waypoint airport(FlightRoute route) {
        return new Waypoint(route.departureAirport().code(), route.departureAirport().latitude(), route.departureAirport().longitude());
    }

    private double bearing(Waypoint from, Waypoint to) {
        return RouteGeometry.bearingDegrees(from.latitude(), from.longitude(), to.latitude(), to.longitude());
    }
}
