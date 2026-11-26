package flightdiscovery.paull.application.recommendation;

import java.util.List;

import flightdiscovery.paull.domain.model.FlightRoute;

/**
 * @param routes                   candidatas devueltas (incluye variantes en sentido inverso)
 * @param compatibleWaypointCount  waypoints usados como nodos de la busqueda
 * @param generatedCandidateRoutes rutas cerradas evaluadas durante la busqueda
 * @param discardedByTimeRoutes    ampliaciones descartadas por no poder volver dentro del limite de tiempo
 * @param discardedRoutes          muestra de candidatas descartadas (similitud o ranking) para depuracion
 * @param interIslandJustified     se han buscado rutas entre islas porque las locales no aprovechan el
 *                                 tiempo util o porque el usuario lo ha pedido
 */
public record RouteGenerationResult(
        List<FlightRoute> routes,
        int compatibleWaypointCount,
        int generatedCandidateRoutes,
        int discardedByTimeRoutes,
        List<RouteCandidateDiscard> discardedRoutes,
        boolean interIslandJustified
) {
}
