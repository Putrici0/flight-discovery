package flightdiscovery.paull.application.recommendation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import flightdiscovery.paull.config.RecommendationEngineProperties;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.InterIslandPolicy;

/**
 * Seleccion final de recomendaciones: buenas y distintas entre si.
 *
 * <p>Se usa MMR (Maximal Marginal Relevance). En cada paso se elige la ruta que maximiza
 * {@code lambda * relevancia - (1 - lambda) * similitud con las ya elegidas}, con dos reglas
 * fijas:</p>
 * <ul>
 *   <li>nunca se eligen dos rutas casi iguales (similitud &gt;= {@link RouteSimilarityService#SIMILARITY_THRESHOLD}),
 *       lo que tambien evita devolver una ruta y su sentido inverso;</li>
 *   <li>un mismo waypoint no aparece en mas de {@value #MAX_ROUTES_PER_WAYPOINT} recomendaciones
 *       mientras haya alternativas, ni en mas de {@value #HARD_MAX_ROUTES_PER_WAYPOINT} salvo que la
 *       alternativa sea una ruta que no aprovecha el tiempo (y nunca en mas de
 *       {@value #LAST_RESORT_MAX_ROUTES_PER_WAYPOINT}).</li>
 * </ul>
 * <p>La relevancia es la puntuacion total ajustada por la categoria de duracion, para que las
 * rutas que aprovechan bien el tiempo disponible pasen por delante de las demasiado cortas.</p>
 */
@Service
public class RecommendationSelectionService {

    static final int MAX_ROUTES_PER_WAYPOINT = 2;
    /** Limite cuando faltan alternativas; solo se supera para evitar rutas que no aprovechan el tiempo. */
    static final int HARD_MAX_ROUTES_PER_WAYPOINT = 3;
    /** Solo para rutas que aprovechan el tiempo, antes de recurrir a rutas demasiado cortas. */
    static final int LAST_RESORT_MAX_ROUTES_PER_WAYPOINT = 4;
    private static final double MMR_LAMBDA = 0.7;

    private final RouteSimilarityService routeSimilarityService;
    private final RecommendationEngineProperties properties;

    @Autowired
    public RecommendationSelectionService(RouteSimilarityService routeSimilarityService, RecommendationEngineProperties properties) {
        this.routeSimilarityService = routeSimilarityService;
        this.properties = properties;
    }

    public RecommendationSelectionService(RouteSimilarityService routeSimilarityService) {
        this(routeSimilarityService, RecommendationEngineProperties.defaults());
    }

    public List<ScoredRoute> diverseRecommendations(List<ScoredRoute> scoredRoutes, String preference) {
        return selectDiverseRecommendations(scoredRoutes, preference).selectedRoutes();
    }

    public RecommendationSelectionResult selectDiverseRecommendations(List<ScoredRoute> scoredRoutes, String preference) {
        return selectDiverseRecommendations(scoredRoutes, preference, InterIslandPolicy.isInterIslandPreference(preference));
    }

    /**
     * @param interIslandAllowed se pueden elegir rutas entre islas. Si no, solo se usan cuando no
     *                           queda ninguna ruta local.
     */
    public RecommendationSelectionResult selectDiverseRecommendations(
            List<ScoredRoute> scoredRoutes,
            String preference,
            boolean interIslandAllowed
    ) {
        List<ScoredRoute> eligible = scoredRoutes.stream()
                .filter(route -> interIslandAllowed || !InterIslandPolicy.isInterIslandRoute(route.route()))
                .toList();
        if (eligible.isEmpty()) {
            eligible = scoredRoutes;
        }

        boolean shortPreference = isShortPreference(preference);
        Comparator<ScoredRoute> byRelevance = Comparator
                .comparingDouble((ScoredRoute route) -> relevance(route, preference)).reversed()
                .thenComparing(route -> route.route().id());
        // Primero las rutas que aprovechan bien el tiempo; las cortas solo completan huecos.
        List<List<ScoredRoute>> tiers = List.of(
                eligible.stream().filter(route -> tierOf(route, shortPreference) == 0).sorted(byRelevance).toList(),
                eligible.stream().filter(route -> tierOf(route, shortPreference) == 1).sorted(byRelevance).toList(),
                eligible.stream().filter(route -> tierOf(route, shortPreference) == 2).sorted(byRelevance).toList()
        );

        List<ScoredRoute> selected = new ArrayList<>();
        List<ScoredRoute> similarRoutes = new ArrayList<>();
        for (int tierIndex = 0; tierIndex < tiers.size(); tierIndex++) {
            List<ScoredRoute> tier = tiers.get(tierIndex);
            fill(tier, selected, preference, MAX_ROUTES_PER_WAYPOINT, similarRoutes);
            // Si el limite de waypoints repetidos deja huecos, se completan con el mismo grupo
            // permitiendo un uso mas por waypoint (nunca rutas casi iguales) antes de pasar a rutas mas cortas.
            fill(tier, selected, preference, HARD_MAX_ROUTES_PER_WAYPOINT, similarRoutes);
            if (tierIndex == 0) {
                // Una ruta que aprovecha el tiempo y comparte algun punto es mejor que una demasiado corta
                // (pasa por ejemplo con rutas entre islas, que tienen pocos puntos posibles en la otra isla).
                fill(tier, selected, preference, LAST_RESORT_MAX_ROUTES_PER_WAYPOINT, similarRoutes);
            }
        }

        List<ScoredRoute> ordered = selected.stream().sorted(byRelevance).toList();
        List<ScoredRoute> reportedSimilar = similarRoutes.stream()
                .filter(route -> ordered.stream().noneMatch(chosen -> chosen.route().id().equals(route.route().id())))
                .distinct()
                .toList();
        return new RecommendationSelectionResult(ordered, reportedSimilar);
    }

    /** 0 = aprovecha bien el tiempo, 1 = corta, 2 = demasiado corta o fuera de rango. */
    private int tierOf(ScoredRoute route, boolean shortPreference) {
        return switch (route.recommendation().routeDurationCategory()) {
            case GOOD_FIT, LONG, SLIGHTLY_OVER_TIME -> 0;
            case SHORT -> shortPreference ? 0 : 1;
            case TOO_SHORT -> shortPreference ? 0 : 2;
            case TOO_LONG -> 2;
        };
    }

    /** Anade rutas del grupo con MMR hasta completar el numero maximo de recomendaciones. */
    private void fill(
            List<ScoredRoute> pool,
            List<ScoredRoute> selected,
            String preference,
            int maxRoutesPerWaypoint,
            List<ScoredRoute> similarRoutes
    ) {
        int target = properties.maxRecommendations();
        boolean[] used = new boolean[pool.size()];
        double[] maxSimilarity = new double[pool.size()];
        Map<String, Integer> waypointUsage = new HashMap<>();
        for (int i = 0; i < pool.size(); i++) {
            ScoredRoute candidate = pool.get(i);
            used[i] = selected.stream().anyMatch(chosen -> chosen.route().id().equals(candidate.route().id()));
            for (ScoredRoute chosen : selected) {
                maxSimilarity[i] = Math.max(maxSimilarity[i], routeSimilarityService.similarity(chosen.route(), candidate.route()));
            }
        }
        selected.forEach(chosen -> recordWaypoints(chosen.route(), waypointUsage));

        while (selected.size() < target) {
            int bestIndex = -1;
            double bestValue = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < pool.size(); i++) {
                if (used[i] || usesOverrepresentedWaypoint(pool.get(i).route(), waypointUsage, maxRoutesPerWaypoint)) {
                    continue;
                }
                double value = MMR_LAMBDA * relevance(pool.get(i), preference) - (1.0 - MMR_LAMBDA) * maxSimilarity[i];
                if (value > bestValue) {
                    bestValue = value;
                    bestIndex = i;
                }
            }
            if (bestIndex < 0) {
                return;
            }

            used[bestIndex] = true;
            ScoredRoute candidate = pool.get(bestIndex);
            if (maxSimilarity[bestIndex] >= RouteSimilarityService.SIMILARITY_THRESHOLD) {
                similarRoutes.add(candidate);
                continue;
            }

            selected.add(candidate);
            recordWaypoints(candidate.route(), waypointUsage);
            for (int i = 0; i < pool.size(); i++) {
                if (!used[i]) {
                    maxSimilarity[i] = Math.max(maxSimilarity[i],
                            routeSimilarityService.similarity(candidate.route(), pool.get(i).route()));
                }
            }
        }
    }

    private void recordWaypoints(FlightRoute route, Map<String, Integer> waypointUsage) {
        route.waypoints().forEach(waypoint -> waypointUsage.merge(waypointKey(waypoint.name()), 1, Integer::sum));
    }

    private boolean isShortPreference(String preference) {
        return preference != null && preference.trim().equalsIgnoreCase("short");
    }

    /** Puntuacion total (0-1) ajustada por la categoria de duracion. */
    private double relevance(ScoredRoute route, String preference) {
        boolean shortPreference = isShortPreference(preference);
        double adjustment = switch (route.recommendation().routeDurationCategory()) {
            case GOOD_FIT -> 0.06;
            case LONG -> 0.04;
            case SLIGHTLY_OVER_TIME -> -0.04;
            case SHORT -> shortPreference ? 0.04 : -0.06;
            case TOO_SHORT -> shortPreference ? 0.02 : -0.15;
            case TOO_LONG -> -0.5;
        };
        return route.recommendation().totalScore() / 100.0 + adjustment;
    }

    private boolean usesOverrepresentedWaypoint(FlightRoute route, Map<String, Integer> waypointUsage, int maxRoutesPerWaypoint) {
        return route.waypoints().stream()
                .anyMatch(waypoint -> waypointUsage.getOrDefault(waypointKey(waypoint.name()), 0) >= maxRoutesPerWaypoint);
    }

    private String waypointKey(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
