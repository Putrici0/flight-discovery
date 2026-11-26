package flightdiscovery.paull.api.recommendation;

import java.util.List;

import flightdiscovery.paull.domain.model.Waypoint;

/**
 * Zona de observacion sugerida alrededor de un punto de interes.
 *
 * <p>Es una sugerencia recreativa de alto nivel, no una instruccion de maniobra: la forma,
 * altura y sentido de cualquier viraje son decision del piloto.</p>
 */
public record SightseeingManeuverResponse(
        String waypointName,
        String maneuverType,
        double minutes,
        double radiusKm,
        double sunAzimuthDegrees,
        double preferredViewingBearingDegrees,
        List<Waypoint> orbitPath,
        String description
) {
}
