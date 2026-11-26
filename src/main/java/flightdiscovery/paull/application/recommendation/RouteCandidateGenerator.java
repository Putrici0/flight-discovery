package flightdiscovery.paull.application.recommendation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import flightdiscovery.paull.application.recommendation.RouteGeometry.Point;
import flightdiscovery.paull.application.recommendation.RouteSimilarityService.RouteShape;
import flightdiscovery.paull.config.RecommendationEngineProperties;
import flightdiscovery.paull.domain.calculation.RouteCalculationService;
import flightdiscovery.paull.domain.geo.CanaryIsland;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.InterIslandPolicy;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.VisualWaypoint;
import flightdiscovery.paull.domain.model.Waypoint;
import flightdiscovery.paull.domain.repository.MockWaypointRepository;
import flightdiscovery.paull.domain.scoring.RouteScoringService;

/**
 * Generador de rutas circulares candidatas mediante busqueda en haz (beam search) sobre
 * los waypoints visuales.
 *
 * <ol>
 *   <li>Se separan los waypoints de la misma isla que el aeropuerto (calculada por
 *       coordenadas) de los de otras islas o del mar.</li>
 *   <li>La busqueda amplia caminos parciales nivel a nivel, hasta
 *       {@value #MAX_WAYPOINTS_PER_ROUTE} waypoints. Una ampliacion solo es valida si desde
 *       ella se puede volver al aeropuerto dentro del limite de tiempo, no hace un giro de
 *       casi media vuelta (mas de {@value #MAX_TURN_ANGLE_DEGREES} grados) ni cruza su propio
 *       recorrido. En cada nivel se conservan los {@value #BEAM_WIDTH} caminos mas prometedores,
 *       repartidos por sectores alrededor del aeropuerto para no concentrarse en una zona.</li>
 *   <li>Cada camino se cierra volviendo al aeropuerto (si el regreso no cruza el recorrido ni
 *       lo hace demasiado tortuoso) y se valora con los mismos criterios que la puntuacion
 *       final: encaje con el tiempo util incluyendo el tiempo de observacion que se anadira
 *       despues, interes visual y preferencia.</li>
 *   <li>Si la isla no ofrece al menos {@value #MIN_WELL_USED_LOCAL_ROUTES} rutas distintas que usen el
 *       {@value #INTER_ISLAND_JUSTIFIED_BELOW_USAGE} del tiempo util, o el usuario pide rutas entre
 *       islas, se repite la busqueda incluyendo waypoints de otras islas.</li>
 *   <li>Se eligen hasta {@value #MAX_SELECTED_CANDIDATES} candidatas con MMR (puntuacion frente
 *       a parecido con las ya elegidas), descartando las casi identicas. Cada una se devuelve
 *       tambien en sentido inverso para que la orientacion solar decida el mejor.</li>
 * </ol>
 *
 * <p>Internamente trabaja con indices y matrices de distancias y rumbos precalculadas; los
 * objetos {@link FlightRoute} solo se construyen para las candidatas finalistas.</p>
 */
@Service
public class RouteCandidateGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(RouteCandidateGenerator.class);

    static final int MAX_WAYPOINTS_PER_ROUTE = 8;
    static final int MAX_SELECTED_CANDIDATES = 60;
    static final int BEAM_WIDTH = 160;
    static final double MAX_TURN_ANGLE_DEGREES = 150.0;
    /** Fraccion del tiempo util a partir de la cual una ruta local se considera que aprovecha el tiempo. */
    static final double INTER_ISLAND_JUSTIFIED_BELOW_USAGE = 0.7;
    /** Rutas locales distintas que deben aprovechar el tiempo para no buscar fuera de la isla. */
    static final int MIN_WELL_USED_LOCAL_ROUTES = 3;
    private static final int BEAM_SECTORS = 8;
    private static final int BEAM_SECTOR_CAP = BEAM_WIDTH * 2 / BEAM_SECTORS;
    private static final int MMR_POOL_SIZE = 600;
    private static final double MMR_LAMBDA = 0.75;
    private static final double MIN_WAYPOINT_SEPARATION_KM = 3.0;
    private static final double MAX_TORTUOSITY = 1.35;
    private static final double LONG_LEG_KM = 60.0;
    private static final double MIN_LONG_LEG_DISTANCE_TO_AIRPORT_KM = 20.0;
    private static final double MIN_USEFUL_MINUTES_FOR_INTER_ISLAND = 60.0;
    /** Waypoints de otra isla no previstos en el catalogo para este aeropuerto solo si estan a esta distancia. */
    private static final double MAX_REMOTE_WAYPOINT_DISTANCE_KM = 150.0;
    private static final int MAX_DEBUG_DISCARDS = 150;
    private static final String SIMILAR_DISCARD_REASON = "Too similar to a selected generated candidate";
    private static final String NOT_SELECTED_DISCARD_REASON = "Not selected after candidate ranking and diversity";

    private final MockWaypointRepository waypointRepository;
    private final RouteCalculationService routeCalculationService;
    private final RouteSimilarityService routeSimilarityService;
    private final RouteScoringService routeScoringService;
    private final SightseeingService sightseeingService;
    private final RecommendationEngineProperties properties;

    @Autowired
    public RouteCandidateGenerator(
            MockWaypointRepository waypointRepository,
            RouteCalculationService routeCalculationService,
            RouteSimilarityService routeSimilarityService,
            RouteScoringService routeScoringService,
            SightseeingService sightseeingService,
            RecommendationEngineProperties properties
    ) {
        this.waypointRepository = waypointRepository;
        this.routeCalculationService = routeCalculationService;
        this.routeSimilarityService = routeSimilarityService;
        this.routeScoringService = routeScoringService;
        this.sightseeingService = sightseeingService;
        this.properties = properties;
    }

    /** Constructor con dependencias por defecto, util en tests. */
    public RouteCandidateGenerator(MockWaypointRepository waypointRepository, RouteCalculationService routeCalculationService) {
        this(
                waypointRepository,
                routeCalculationService,
                new RouteSimilarityService(),
                new RouteScoringService(),
                new SightseeingService(new SunExposureService(waypointRepository)),
                RecommendationEngineProperties.defaults()
        );
    }

    public List<FlightRoute> generate(Airport departureAirport, double usefulTimeMinutes, double cruiseSpeedKmh, String preference) {
        return generateWithDebug(departureAirport, usefulTimeMinutes, cruiseSpeedKmh, preference).routes();
    }

    public RouteGenerationResult generateWithDebug(
            Airport departureAirport,
            double usefulTimeMinutes,
            double cruiseSpeedKmh,
            String preference
    ) {
        long startNanos = System.nanoTime();
        CanaryIsland homeIsland = CanaryIsland.of(departureAirport.latitude(), departureAirport.longitude());
        List<VisualWaypoint> waypoints = withoutNearDuplicates(waypointRepository.findAll(), preference);
        List<VisualWaypoint> localWaypoints = waypoints.stream()
                .filter(waypoint -> homeIsland != CanaryIsland.OPEN_SEA && islandOf(waypoint) == homeIsland)
                .toList();
        List<VisualWaypoint> remoteWaypoints = waypoints.stream()
                .filter(waypoint -> homeIsland == CanaryIsland.OPEN_SEA || islandOf(waypoint) != homeIsland)
                .filter(waypoint -> isCompatibleWithDepartureAirport(waypoint, departureAirport)
                        || haversineKm(waypoint, departureAirport) <= MAX_REMOTE_WAYPOINT_DISTANCE_KM)
                .toList();

        Graph localGraph = new Graph(departureAirport, localWaypoints, Set.of(), cruiseSpeedKmh, preference);
        SearchResult localResult = search(localGraph, usefulTimeMinutes, preference);
        double bestLocalUsage = localResult.candidates().stream()
                .mapToDouble(candidate -> candidate.finalMinutes() / Math.max(1.0, usefulTimeMinutes))
                .max()
                .orElse(0.0);
        // La isla basta si ofrece al menos MIN_WELL_USED_LOCAL_ROUTES rutas distintas que aprovechen el tiempo.
        long wellUsedLocalRoutes = selectDiverse(localGraph, bestPerWaypointSet(localResult.candidates()), usefulTimeMinutes,
                new ArrayList<>(), MAX_SELECTED_CANDIDATES).stream()
                .filter(selection -> selection.candidate().finalMinutes() >= usefulTimeMinutes * INTER_ISLAND_JUSTIFIED_BELOW_USAGE)
                .count();
        boolean interIslandJustified = !remoteWaypoints.isEmpty()
                && (InterIslandPolicy.isInterIslandPreference(preference)
                || (usefulTimeMinutes >= MIN_USEFUL_MINUTES_FOR_INTER_ISLAND && wellUsedLocalRoutes < MIN_WELL_USED_LOCAL_ROUTES));

        List<LightCandidate> candidates = new ArrayList<>(localResult.candidates());
        int prunedByTime = localResult.prunedByTime();
        Graph resultGraph = localGraph;
        if (interIslandJustified) {
            // Los waypoints locales van primero en el grafo mixto, asi sus indices no cambian.
            List<VisualWaypoint> mixed = new ArrayList<>(localWaypoints);
            mixed.addAll(remoteWaypoints);
            Set<String> remoteIds = remoteWaypoints.stream().map(VisualWaypoint::id).collect(Collectors.toSet());
            Graph mixedGraph = new Graph(departureAirport, mixed, remoteIds, cruiseSpeedKmh, preference);
            SearchResult mixedResult = search(mixedGraph, usefulTimeMinutes, preference);
            mixedResult.candidates().stream().filter(LightCandidate::interIsland).forEach(candidates::add);
            prunedByTime += mixedResult.prunedByTime();
            resultGraph = mixedGraph;
        }

        List<LightCandidate> uniqueCandidates = bestPerWaypointSet(candidates);
        List<RouteCandidateDiscard> discards = new ArrayList<>();
        List<Selection> selected;
        if (interIslandJustified) {
            // Mitad de plazas para cada tipo, para que las rutas entre islas no desplacen a todas las locales
            // ni al reves, y cada grupo tenga su propia variedad.
            selected = new ArrayList<>(selectDiverse(resultGraph,
                    uniqueCandidates.stream().filter(candidate -> !candidate.interIsland()).toList(),
                    usefulTimeMinutes, discards, MAX_SELECTED_CANDIDATES / 2));
            selected.addAll(selectDiverse(resultGraph,
                    uniqueCandidates.stream().filter(LightCandidate::interIsland).toList(),
                    usefulTimeMinutes, discards, MAX_SELECTED_CANDIDATES / 2));
        } else {
            selected = selectDiverse(resultGraph, uniqueCandidates, usefulTimeMinutes, discards, MAX_SELECTED_CANDIDATES);
        }
        List<FlightRoute> routes = new ArrayList<>();
        for (FlightRoute route : selected.stream().map(Selection::route).toList()) {
            routes.add(route);
            if (route.waypoints().size() > 1) {
                routes.add(reversed(route));
            }
        }

        LOGGER.info("Route generation: airport={} island={} usefulMinutes={} localWaypoints={} remoteWaypoints={} "
                        + "closedCandidates={} uniqueCandidates={} prunedByTime={} bestLocalUsage={} wellUsedLocalRoutes={} interIslandJustified={} "
                        + "returned={} elapsedMs={}",
                departureAirport.code(), homeIsland, round(usefulTimeMinutes), localWaypoints.size(), remoteWaypoints.size(),
                candidates.size(), uniqueCandidates.size(), prunedByTime, round(bestLocalUsage), wellUsedLocalRoutes, interIslandJustified,
                routes.size(), (System.nanoTime() - startNanos) / 1_000_000);

        return new RouteGenerationResult(routes, resultGraph.size(), candidates.size(), prunedByTime, discards, interIslandJustified);
    }

    // ------------------------------------------------------------------ busqueda en haz

    private SearchResult search(Graph graph, double usefulTimeMinutes, String preference) {
        double limitMinutes = usefulTimeMinutes * properties.maxOverrunRatio();
        double limitKm = limitMinutes / 60.0 * graph.cruiseSpeedKmh();
        List<LightCandidate> candidates = new ArrayList<>();
        int prunedByTime = 0;
        List<Partial> beam = List.of(Partial.EMPTY);

        for (int depth = 1; depth <= MAX_WAYPOINTS_PER_ROUTE && !beam.isEmpty(); depth++) {
            Map<StateKey, Partial> expansions = new HashMap<>();
            for (Partial partial : beam) {
                int last = partial.last(graph.home());
                for (int next = 0; next < graph.size(); next++) {
                    if (!canExtend(graph, partial, next)) {
                        continue;
                    }
                    double distanceKm = partial.distanceKm() + graph.distance(last, next);
                    if (distanceKm + graph.distance(next, graph.home()) > limitKm) {
                        prunedByTime++;
                        continue;
                    }
                    Partial extended = partial.extend(next, distanceKm, graph);
                    StateKey key = extended.stateKey();
                    Partial existing = expansions.get(key);
                    if (existing == null || extended.distanceKm() < existing.distanceKm()) {
                        expansions.put(key, extended);
                    }
                }
            }

            List<Partial> layer = new ArrayList<>(expansions.values());
            for (Partial partial : layer) {
                if (canClose(graph, partial)) {
                    candidates.add(toCandidate(graph, partial, usefulTimeMinutes, preference));
                }
            }
            beam = selectBeam(graph, layer, usefulTimeMinutes);
        }

        return new SearchResult(candidates, prunedByTime);
    }

    private boolean canExtend(Graph graph, Partial partial, int next) {
        int[] path = partial.path();
        for (int visited : path) {
            if (visited == next || graph.distance(visited, next) < MIN_WAYPOINT_SEPARATION_KM) {
                return false;
            }
        }
        if (path.length == 0) {
            return true;
        }

        int last = path[path.length - 1];
        int previous = path.length == 1 ? graph.home() : path[path.length - 2];
        if (RouteGeometry.turnAngleDegrees(graph.bearing(previous, last), graph.bearing(last, next)) > MAX_TURN_ANGLE_DEGREES) {
            return false;
        }

        // El nuevo tramo last->next no puede cruzar tramos anteriores no contiguos.
        Point from = graph.point(last);
        Point to = graph.point(next);
        // Un tramo intermedio largo no puede pasar por encima del aeropuerto de salida: seria ir y volver
        // por el mismo sitio (lo natural es terminar la ruta ahi).
        if (graph.distance(last, next) > LONG_LEG_KM
                && RouteGeometry.distanceToSegmentKm(graph.point(graph.home()), from, to) < MIN_LONG_LEG_DISTANCE_TO_AIRPORT_KM) {
            return false;
        }
        int segmentStart = graph.home();
        for (int i = 0; i < path.length - 1; i++) {
            int segmentEnd = path[i];
            if (RouteGeometry.segmentsCross(graph.point(segmentStart), graph.point(segmentEnd), from, to)) {
                return false;
            }
            segmentStart = segmentEnd;
        }
        return true;
    }

    private boolean canClose(Graph graph, Partial partial) {
        int[] path = partial.path();
        if (path.length == 1) {
            return true; // ida y vuelta a un unico punto
        }

        int last = path[path.length - 1];
        int home = graph.home();
        if (RouteGeometry.turnAngleDegrees(graph.bearing(path[path.length - 2], last), graph.bearing(last, home))
                > MAX_TURN_ANGLE_DEGREES) {
            return false;
        }

        // El regreso last->aeropuerto no puede cruzar ningun tramo salvo los que tocan sus extremos.
        Point from = graph.point(last);
        Point to = graph.point(home);
        for (int i = 0; i < path.length - 2; i++) {
            if (RouteGeometry.segmentsCross(graph.point(path[i]), graph.point(path[i + 1]), from, to)) {
                return false;
            }
        }

        if (path.length >= 3) {
            List<Point> points = new ArrayList<>(path.length + 1);
            points.add(graph.point(home));
            for (int index : path) {
                points.add(graph.point(index));
            }
            double hullPerimeter = RouteGeometry.convexHullPerimeterKm(points);
            double closedDistance = partial.distanceKm() + graph.distance(last, home);
            return hullPerimeter <= 0.0 || closedDistance / hullPerimeter <= MAX_TORTUOSITY;
        }
        return true;
    }

    private List<Partial> selectBeam(Graph graph, List<Partial> layer, double usefulTimeMinutes) {
        double[] potentials = new double[layer.size()];
        Integer[] order = new Integer[layer.size()];
        for (int i = 0; i < layer.size(); i++) {
            potentials[i] = potential(graph, layer.get(i), usefulTimeMinutes);
            order[i] = i;
        }
        // Desempate determinista: mismo resultado para la misma peticion.
        Arrays.sort(order, Comparator.comparingDouble((Integer i) -> -potentials[i])
                .thenComparingLong(i -> layer.get(i).setKey().low())
                .thenComparingLong(i -> layer.get(i).setKey().high())
                .thenComparingInt(i -> layer.get(i).last(graph.home())));

        int[] perSector = new int[BEAM_SECTORS];
        List<Partial> beam = new ArrayList<>(BEAM_WIDTH);
        List<Partial> overflow = new ArrayList<>();
        for (Integer index : order) {
            if (beam.size() >= BEAM_WIDTH) {
                break;
            }
            Partial partial = layer.get(index);
            int sector = graph.sectorOf(partial);
            if (perSector[sector] < BEAM_SECTOR_CAP) {
                beam.add(partial);
                perSector[sector]++;
            } else {
                overflow.add(partial);
            }
        }
        for (Partial partial : overflow) {
            if (beam.size() >= BEAM_WIDTH) {
                break;
            }
            beam.add(partial);
        }
        return beam;
    }

    /** Valor de un camino parcial: interes visual, preferencia y progreso hacia la duracion objetivo. */
    private double potential(Graph graph, Partial partial, double usefulTimeMinutes) {
        int last = partial.last(graph.home());
        double closedMinutes = graph.minutes(partial.distanceKm() + graph.distance(last, graph.home()));
        double usage = closedMinutes / Math.max(1.0, usefulTimeMinutes);
        double growth = Math.min(1.0, usage / properties.targetDurationRatio());
        double overPenalty = usage > 1.0 ? (usage - 1.0) * 200.0 : 0.0;
        int length = partial.path().length;
        return partial.scenicSum() / length * 0.45 + (double) partial.preferenceMatches() / length * 20.0
                + growth * 35.0 - overPenalty;
    }

    // ------------------------------------------------------------------ candidatas

    private LightCandidate toCandidate(Graph graph, Partial partial, double usefulTimeMinutes, String preference) {
        int[] path = partial.path();
        boolean interIsland = false;
        for (int index : path) {
            interIsland |= graph.isRemote(index);
        }
        double baseMinutes = graph.minutes(partial.distanceKm() + graph.distance(path[path.length - 1], graph.home()));
        double scenicAverage = partial.scenicSum() / path.length;
        double scenicScore = scenicAverage <= 10.0 ? scenicAverage * 10.0 : Math.min(100.0, scenicAverage);
        double sightseeingMinutes = sightseeingService.sightseeingTimeMinutes(
                interIsland, scenicScore, path.length, baseMinutes, usefulTimeMinutes);
        double finalMinutes = baseMinutes + sightseeingMinutes;

        double preferenceScore = partial.bestPreferenceScore();
        if (interIsland) {
            preferenceScore = Math.max(preferenceScore, graph.interIslandPreferenceScore());
        }
        RecommendationEngineProperties.Weights weights = properties.weights();
        double weightSum = weights.timeFit() + weights.scenic() + weights.preference();
        double score = (weights.timeFit() * routeScoringService.timeFitScore(finalMinutes, usefulTimeMinutes, preference)
                + weights.scenic() * scenicScore
                + weights.preference() * preferenceScore) / weightSum;

        return new LightCandidate(path, partial.setKey(), baseMinutes, finalMinutes, score, interIsland);
    }

    private List<LightCandidate> bestPerWaypointSet(List<LightCandidate> candidates) {
        Map<SetKey, LightCandidate> best = new HashMap<>();
        for (LightCandidate candidate : candidates) {
            best.merge(candidate.setKey(), candidate,
                    (current, other) -> other.score() > current.score()
                            || (other.score() == current.score() && other.baseMinutes() < current.baseMinutes())
                            ? other : current);
        }
        return new ArrayList<>(best.values());
    }

    /**
     * Seleccion MMR: en cada paso se elige la candidata que maximiza
     * lambda * puntuacion - (1 - lambda) * similitud maxima con las ya elegidas.
     */
    private List<Selection> selectDiverse(
            Graph graph,
            List<LightCandidate> candidates,
            double usefulTimeMinutes,
            List<RouteCandidateDiscard> discards,
            int maxSelected
    ) {
        List<LightCandidate> pool = candidates.stream()
                .sorted(Comparator.comparingDouble(LightCandidate::score).reversed()
                        .thenComparingLong(candidate -> candidate.setKey().low())
                        .thenComparingLong(candidate -> candidate.setKey().high()))
                .limit(MMR_POOL_SIZE)
                .toList();
        List<FlightRoute> routes = pool.stream().map(candidate -> route(graph, candidate)).toList();
        List<RouteShape> shapes = routes.stream().map(routeSimilarityService::shape).toList();
        double limitMinutes = round(usefulTimeMinutes * properties.maxOverrunRatio());
        double[] maxSimilarity = new double[pool.size()];
        boolean[] used = new boolean[pool.size()];
        List<Selection> selected = new ArrayList<>();

        while (selected.size() < maxSelected) {
            int bestIndex = -1;
            double bestValue = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < pool.size(); i++) {
                if (used[i]) {
                    continue;
                }
                double value = MMR_LAMBDA * pool.get(i).score() / 100.0 - (1.0 - MMR_LAMBDA) * maxSimilarity[i];
                if (value > bestValue) {
                    bestValue = value;
                    bestIndex = i;
                }
            }
            if (bestIndex < 0) {
                break;
            }

            used[bestIndex] = true;
            if (maxSimilarity[bestIndex] >= RouteSimilarityService.SIMILARITY_THRESHOLD) {
                addDiscard(discards, routes.get(bestIndex), pool.get(bestIndex), SIMILAR_DISCARD_REASON, limitMinutes);
                continue;
            }

            selected.add(new Selection(routes.get(bestIndex), pool.get(bestIndex)));
            for (int i = 0; i < pool.size(); i++) {
                if (!used[i]) {
                    maxSimilarity[i] = Math.max(maxSimilarity[i],
                            routeSimilarityService.similarity(shapes.get(bestIndex), shapes.get(i)));
                }
            }
        }

        for (int i = 0; i < pool.size(); i++) {
            if (!used[i]) {
                addDiscard(discards, routes.get(i), pool.get(i), NOT_SELECTED_DISCARD_REASON, limitMinutes);
            }
        }
        return selected;
    }

    private void addDiscard(List<RouteCandidateDiscard> discards, FlightRoute route, LightCandidate candidate,
                            String reason, double limitMinutes) {
        if (discards.size() < MAX_DEBUG_DISCARDS) {
            discards.add(new RouteCandidateDiscard(route, reason, round(candidate.finalMinutes()), limitMinutes));
        }
    }

    // ------------------------------------------------------------------ construccion de rutas

    private FlightRoute route(Graph graph, LightCandidate candidate) {
        List<VisualWaypoint> path = Arrays.stream(candidate.path()).mapToObj(graph::waypoint).toList();
        boolean interIsland = candidate.interIsland();
        Airport departureAirport = graph.airport();
        List<String> tags = new ArrayList<>();
        path.stream()
                .flatMap(waypoint -> InterIslandPolicy.withoutInterIslandTags(waypoint.tags()).stream())
                .filter(tag -> !tags.contains(tag))
                .forEach(tags::add);
        if (interIsland) {
            tags.add(InterIslandPolicy.INTER_ISLAND_TAG);
        }
        double scenic = path.stream().mapToDouble(VisualWaypoint::scenicValue).average().orElse(0.0);
        String airportCode = departureAirport.code().toLowerCase(Locale.ROOT);
        String ids = path.stream().map(VisualWaypoint::id).collect(Collectors.joining("-"));
        List<Waypoint> waypoints = path.stream()
                .map(waypoint -> new Waypoint(waypoint.name(), waypoint.latitude(), waypoint.longitude()))
                .toList();
        String names = joinNames(path);

        return switch (path.size()) {
            case 1 -> new FlightRoute(
                    "generated-one-" + airportCode + "-" + ids,
                    (interIsland ? "Ruta entre islas a " : "Ruta visual a ") + path.getFirst().name(),
                    "Ruta visual generada desde " + departureAirport.code() + " hacia " + path.getFirst().name()
                            + " y regreso al aeropuerto de salida.",
                    RouteType.GENERATED_ONE_WAYPOINT, departureAirport, waypoints, tags, 0.0, 0.0, scenic);
            case 2 -> new FlightRoute(
                    "generated-two-" + airportCode + "-" + ids,
                    (interIsland ? "Ruta entre islas por " : "Ruta visual por ") + names,
                    "Ruta visual generada desde " + departureAirport.code() + " hacia " + names
                            + " y regreso al aeropuerto de salida.",
                    RouteType.GENERATED_TWO_WAYPOINTS, departureAirport, waypoints, tags, 0.0, 0.0, scenic);
            default -> new FlightRoute(
                    "generated-three-plus-" + airportCode + "-" + ids,
                    (interIsland ? "Ruta entre islas: " : path.size() > 3 ? "Ruta escenica extendida: " : "Ruta escenica: ") + names,
                    "Ruta visual generada desde " + departureAirport.code() + " pasando por " + names
                            + " y regreso al aeropuerto de salida.",
                    RouteType.GENERATED_THREE_OR_MORE_WAYPOINTS, departureAirport, waypoints, tags, 0.0, 0.0, scenic);
        };
    }

    private String joinNames(List<VisualWaypoint> path) {
        List<String> names = path.stream().map(VisualWaypoint::name).toList();
        if (names.size() == 1) {
            return names.getFirst();
        }
        if (names.size() <= 3) {
            return String.join(", ", names.subList(0, names.size() - 1)) + " y " + names.getLast();
        }
        return String.join(", ", names.subList(0, 3)) + " y " + (names.size() - 3) + " puntos mas";
    }

    private FlightRoute reversed(FlightRoute route) {
        List<Waypoint> reversedWaypoints = new ArrayList<>(route.waypoints());
        java.util.Collections.reverse(reversedWaypoints);
        return new FlightRoute(
                route.id() + "-reverse",
                route.name() + " (sentido inverso)",
                route.description() + " Variante en sentido inverso para comparar orientacion solar y visual.",
                route.routeType(),
                route.departureAirport(),
                reversedWaypoints,
                route.tags(),
                route.estimatedDistanceKm(),
                route.estimatedDurationMinutes(),
                route.scenicScore()
        );
    }

    // ------------------------------------------------------------------ utilidades

    /** Quita waypoints a menos de 3 km de otro con el que comparten paisaje (se queda el preferido). */
    private List<VisualWaypoint> withoutNearDuplicates(List<VisualWaypoint> waypoints, String preference) {
        List<VisualWaypoint> ordered = waypoints.stream()
                .sorted(Comparator.comparing((VisualWaypoint waypoint) -> !matchesPreference(waypoint, preference))
                        .thenComparing(VisualWaypoint::scenicValue, Comparator.reverseOrder())
                        .thenComparing(VisualWaypoint::id))
                .toList();
        List<VisualWaypoint> selected = new ArrayList<>();
        for (VisualWaypoint waypoint : ordered) {
            boolean duplicate = selected.stream().anyMatch(other -> haversineKm(waypoint, other) < MIN_WAYPOINT_SEPARATION_KM
                    && sharesLandscapeTag(waypoint, other));
            if (!duplicate) {
                selected.add(waypoint);
            }
        }
        return selected;
    }

    private boolean sharesLandscapeTag(VisualWaypoint first, VisualWaypoint second) {
        Set<String> firstTags = new HashSet<>(InterIslandPolicy.withoutInterIslandTags(first.tags()));
        return InterIslandPolicy.withoutInterIslandTags(second.tags()).stream().anyMatch(firstTags::contains);
    }

    private CanaryIsland islandOf(VisualWaypoint waypoint) {
        return CanaryIsland.of(waypoint.latitude(), waypoint.longitude());
    }

    private static boolean matchesPreference(VisualWaypoint waypoint, String preference) {
        return preference != null && !preference.isBlank()
                && waypoint.tags().stream().anyMatch(tag -> tag.equalsIgnoreCase(preference.trim()));
    }

    private boolean isCompatibleWithDepartureAirport(VisualWaypoint waypoint, Airport airport) {
        return waypoint.compatibleDepartureAirportCodes().stream().anyMatch(code -> code.equalsIgnoreCase(airport.code()));
    }

    private double haversineKm(VisualWaypoint from, Airport to) {
        return routeCalculationService.haversineKm(from.latitude(), from.longitude(), to.latitude(), to.longitude());
    }

    private double haversineKm(VisualWaypoint from, VisualWaypoint to) {
        return routeCalculationService.haversineKm(from.latitude(), from.longitude(), to.latitude(), to.longitude());
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    // ------------------------------------------------------------------ tipos internos

    /**
     * Nodos de la busqueda (waypoints + aeropuerto como ultimo indice) con distancias, rumbos,
     * proyeccion y puntuacion de preferencia precalculados.
     */
    private final class Graph {

        private final Airport airport;
        private final List<VisualWaypoint> waypoints;
        private final boolean[] remote;
        private final double[][] distances;
        private final double[][] bearings;
        private final Point[] points;
        private final double[] scenicValues;
        private final boolean[] preferenceMatch;
        private final double[] preferenceScores;
        private final double interIslandPreferenceScore;
        private final double cruiseSpeedKmh;

        Graph(Airport airport, List<VisualWaypoint> waypoints, Set<String> remoteIds, double cruiseSpeedKmh, String preference) {
            if (waypoints.size() > 127) {
                throw new IllegalArgumentException("Route generation supports up to 127 waypoints per search");
            }
            this.airport = airport;
            this.waypoints = waypoints;
            this.cruiseSpeedKmh = cruiseSpeedKmh;
            int nodes = waypoints.size() + 1;
            double[] latitudes = new double[nodes];
            double[] longitudes = new double[nodes];
            for (int i = 0; i < waypoints.size(); i++) {
                latitudes[i] = waypoints.get(i).latitude();
                longitudes[i] = waypoints.get(i).longitude();
            }
            latitudes[nodes - 1] = airport.latitude();
            longitudes[nodes - 1] = airport.longitude();

            distances = new double[nodes][nodes];
            bearings = new double[nodes][nodes];
            points = new Point[nodes];
            for (int i = 0; i < nodes; i++) {
                points[i] = RouteGeometry.project(latitudes[i], longitudes[i], airport.latitude());
                for (int j = 0; j < nodes; j++) {
                    if (i != j) {
                        distances[i][j] = routeCalculationService.haversineKm(latitudes[i], longitudes[i], latitudes[j], longitudes[j]);
                        bearings[i][j] = RouteGeometry.bearingDegrees(latitudes[i], longitudes[i], latitudes[j], longitudes[j]);
                    }
                }
            }

            remote = new boolean[waypoints.size()];
            scenicValues = new double[waypoints.size()];
            preferenceMatch = new boolean[waypoints.size()];
            preferenceScores = new double[waypoints.size()];
            for (int i = 0; i < waypoints.size(); i++) {
                VisualWaypoint waypoint = waypoints.get(i);
                remote[i] = remoteIds.contains(waypoint.id());
                scenicValues[i] = waypoint.scenicValue();
                preferenceMatch[i] = matchesPreference(waypoint, preference);
                preferenceScores[i] = routeScoringService.preferenceScore(
                        tagOnlyRoute(InterIslandPolicy.withoutInterIslandTags(waypoint.tags())), preference);
            }
            interIslandPreferenceScore = routeScoringService.preferenceScore(
                    tagOnlyRoute(List.of(InterIslandPolicy.INTER_ISLAND_TAG)), preference);
        }

        int size() {
            return waypoints.size();
        }

        int home() {
            return waypoints.size();
        }

        Airport airport() {
            return airport;
        }

        VisualWaypoint waypoint(int index) {
            return waypoints.get(index);
        }

        boolean isRemote(int index) {
            return remote[index];
        }

        double distance(int from, int to) {
            return distances[from][to];
        }

        double bearing(int from, int to) {
            return bearings[from][to];
        }

        Point point(int index) {
            return points[index];
        }

        double cruiseSpeedKmh() {
            return cruiseSpeedKmh;
        }

        double minutes(double distanceKm) {
            return distanceKm / cruiseSpeedKmh * 60.0;
        }

        double scenic(int index) {
            return scenicValues[index];
        }

        boolean preferenceMatch(int index) {
            return preferenceMatch[index];
        }

        double preferenceScore(int index) {
            return preferenceScores[index];
        }

        double interIslandPreferenceScore() {
            return interIslandPreferenceScore;
        }

        /** Sector (de 8) segun el rumbo desde el aeropuerto al punto mas lejano del camino. */
        int sectorOf(Partial partial) {
            int home = home();
            int farthest = partial.path()[0];
            for (int index : partial.path()) {
                if (distances[home][index] > distances[home][farthest]) {
                    farthest = index;
                }
            }
            return (int) (bearings[home][farthest] / (360.0 / BEAM_SECTORS)) % BEAM_SECTORS;
        }

        private FlightRoute tagOnlyRoute(List<String> tags) {
            return new FlightRoute("tags", "tags", "tags", RouteType.GENERATED_ONE_WAYPOINT, airport, List.of(), tags, 0.0, 0.0, 0.0);
        }
    }

    /** Conjunto de waypoints como mascara de bits (hasta 127 nodos). */
    private record SetKey(long low, long high) {

        SetKey with(int index) {
            return index < 64 ? new SetKey(low | (1L << index), high) : new SetKey(low, high | (1L << (index - 64)));
        }
    }

    /** Mismo conjunto de puntos y mismo ultimo punto: el resto del recorrido seria equivalente. */
    private record StateKey(SetKey setKey, int last) {
    }

    /** Camino parcial desde el aeropuerto (sin cerrar). distanceKm no incluye el regreso. */
    private record Partial(
            int[] path,
            double distanceKm,
            SetKey setKey,
            double scenicSum,
            int preferenceMatches,
            double bestPreferenceScore
    ) {

        static final Partial EMPTY = new Partial(new int[0], 0.0, new SetKey(0L, 0L), 0.0, 0, 0.0);

        int last(int home) {
            return path.length == 0 ? home : path[path.length - 1];
        }

        Partial extend(int next, double newDistanceKm, Graph graph) {
            int[] extended = Arrays.copyOf(path, path.length + 1);
            extended[path.length] = next;
            return new Partial(
                    extended,
                    newDistanceKm,
                    setKey.with(next),
                    scenicSum + graph.scenic(next),
                    preferenceMatches + (graph.preferenceMatch(next) ? 1 : 0),
                    Math.max(bestPreferenceScore, graph.preferenceScore(next))
            );
        }

        StateKey stateKey() {
            return new StateKey(setKey, path[path.length - 1]);
        }
    }

    private record LightCandidate(
            int[] path,
            SetKey setKey,
            double baseMinutes,
            double finalMinutes,
            double score,
            boolean interIsland
    ) {
    }

    private record SearchResult(List<LightCandidate> candidates, int prunedByTime) {
    }

    private record Selection(FlightRoute route, LightCandidate candidate) {
    }
}
