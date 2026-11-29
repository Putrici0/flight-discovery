package flightdiscovery.paull.api.catalog;

/**
 * Luz diurna de un dia en un aeropuerto (horas locales yyyy-MM-ddTHH:mm). El frontend la usa
 * para avisar, antes de buscar, de cuanto tiempo de luz queda desde la hora de salida.
 *
 * @param latestLandingTime fin del crepusculo civil menos el margen de aterrizaje configurado
 */
public record AirportDaylightResponse(
        String airport,
        String date,
        String civilDawn,
        String sunrise,
        String sunset,
        String civilDusk,
        String latestLandingTime,
        int landingMarginMinutes
) {
}
