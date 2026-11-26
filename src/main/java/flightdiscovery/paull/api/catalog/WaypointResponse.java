package flightdiscovery.paull.api.catalog;

import java.util.List;

/** Waypoint visual con su isla (por coordenadas) y etiquetas de paisaje. */
public record WaypointResponse(
        String id,
        String name,
        double latitude,
        double longitude,
        String island,
        List<String> tags,
        double scenicValue
) {
}
