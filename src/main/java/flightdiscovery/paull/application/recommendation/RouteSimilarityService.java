package flightdiscovery.paull.application.recommendation;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

import flightdiscovery.paull.domain.calculation.RouteCalculationService;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.Waypoint;

/**
 * Similitud entre rutas (0 = nada en comun, 1 = la misma ruta), combinando:
 * waypoints compartidos (50 %), waypoints cercanos a menos de 8 km (30 %) y cercania
 * geometrica media de los recorridos (20 %).
 *
 * <p>Para comparar muchas rutas se puede precalcular su {@link RouteShape} una sola vez y
 * usar {@link #similarity(RouteShape, RouteShape)}, que evita recalcular conjuntos y
 * distancias en cada comparacion.</p>
 */
@Service
public class RouteSimilarityService {

    /** Similitud a partir de la cual dos rutas se consideran casi iguales. */
    public static final double SIMILARITY_THRESHOLD = 0.62;
    private static final double NEARBY_WAYPOINT_DISTANCE_KM = 8.0;
    private static final double CLOSE_GEOMETRY_DISTANCE_KM = 14.0;
    private static final double KM_PER_DEGREE = 111.32;

    public RouteSimilarityService() {
    }

    /** Se mantiene por compatibilidad; la distancia ya no depende de este servicio. */
    public RouteSimilarityService(RouteCalculationService routeCalculationService) {
        this();
    }

    public boolean areTooSimilar(FlightRoute firstRoute, FlightRoute secondRoute) {
        return similarity(firstRoute, secondRoute) >= SIMILARITY_THRESHOLD;
    }

    public double similarity(FlightRoute firstRoute, FlightRoute secondRoute) {
        if (firstRoute.id().equals(secondRoute.id())) {
            return 1.0;
        }
        return similarity(shape(firstRoute), shape(secondRoute));
    }

    /** Representacion precalculada de una ruta para comparaciones rapidas. */
    public RouteShape shape(FlightRoute route) {
        List<Waypoint> waypoints = route.waypoints();
        Set<String> names = new HashSet<>();
        double[] latitudes = new double[waypoints.size()];
        double[] longitudes = new double[waypoints.size()];
        for (int i = 0; i < waypoints.size(); i++) {
            Waypoint waypoint = waypoints.get(i);
            names.add(waypoint.name().trim().toLowerCase(Locale.ROOT));
            latitudes[i] = waypoint.latitude();
            longitudes[i] = waypoint.longitude();
        }
        return new RouteShape(route.id(), names, latitudes, longitudes);
    }

    public double similarity(RouteShape first, RouteShape second) {
        if (first.id().equals(second.id())) {
            return 1.0;
        }
        int firstSize = first.latitudes().length;
        int secondSize = second.latitudes().length;
        if (firstSize == 0 || secondSize == 0) {
            return 0.0;
        }

        int shared = 0;
        for (String name : first.names()) {
            if (second.names().contains(name)) {
                shared++;
            }
        }
        int union = first.names().size() + second.names().size() - shared;
        double sharedScore = union == 0 ? 0.0 : (double) shared / union;

        // Distancias entre todos los pares (una sola vez) para las dos medidas siguientes.
        double[][] distances = new double[firstSize][secondSize];
        for (int i = 0; i < firstSize; i++) {
            for (int j = 0; j < secondSize; j++) {
                distances[i][j] = distanceKm(first.latitudes()[i], first.longitudes()[i],
                        second.latitudes()[j], second.longitudes()[j]);
            }
        }

        int nearbyMatches = 0;
        double firstToSecond = 0.0;
        for (int i = 0; i < firstSize; i++) {
            double nearest = Double.MAX_VALUE;
            for (int j = 0; j < secondSize; j++) {
                nearest = Math.min(nearest, distances[i][j]);
            }
            if (nearest <= NEARBY_WAYPOINT_DISTANCE_KM) {
                nearbyMatches++;
            }
            firstToSecond += nearest;
        }
        double secondToFirst = 0.0;
        for (int j = 0; j < secondSize; j++) {
            double nearest = Double.MAX_VALUE;
            for (int i = 0; i < firstSize; i++) {
                nearest = Math.min(nearest, distances[i][j]);
            }
            secondToFirst += nearest;
        }

        double nearbyScore = (double) nearbyMatches / Math.max(firstSize, secondSize);
        double averageNearest = (firstToSecond / firstSize + secondToFirst / secondSize) / 2.0;
        double geometryScore = Math.max(0.0, 1.0 - averageNearest / CLOSE_GEOMETRY_DISTANCE_KM);

        return Math.max(0.0, Math.min(1.0, sharedScore * 0.50 + nearbyScore * 0.30 + geometryScore * 0.20));
    }

    /** Distancia plana aproximada (equirectangular); suficiente para umbrales de 8-14 km. */
    private static double distanceKm(double latitudeA, double longitudeA, double latitudeB, double longitudeB) {
        double meanLatitude = Math.toRadians((latitudeA + latitudeB) / 2.0);
        double dx = (longitudeB - longitudeA) * KM_PER_DEGREE * Math.cos(meanLatitude);
        double dy = (latitudeB - latitudeA) * KM_PER_DEGREE;
        return Math.sqrt(dx * dx + dy * dy);
    }

    public record RouteShape(String id, Set<String> names, double[] latitudes, double[] longitudes) {
    }
}
