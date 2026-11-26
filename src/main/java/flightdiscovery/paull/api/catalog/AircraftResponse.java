package flightdiscovery.paull.api.catalog;

/** Perfil de aeronave del catalogo. Los valores son orientativos, no del manual del avion. */
public record AircraftResponse(
        String id,
        String name,
        double cruiseSpeedKmh,
        double fuelBurnLitersPerHour,
        String fuelType,
        double maxEnduranceHours,
        int recommendedReserveMinutes
) {
}
