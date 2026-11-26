package flightdiscovery.paull.api.recommendation;

/**
 * Ventana de luz diurna del dia de la salida (horas locales yyyy-MM-ddTHH:mm) y efecto
 * sobre el tiempo util. Es orientativa: no sustituye la normativa VFR aplicable.
 *
 * @param latestLandingTime           fin del crepusculo civil menos el margen configurado
 * @param usefulTimeBeforeLimitMinutes tiempo util antes de aplicar el limite de luz
 * @param usefulTimeAfterLimitMinutes  tiempo util efectivo tras aplicarlo
 * @param limitApplied                el limite de luz ha recortado el tiempo util
 * @param departureBeforeDawn         la salida es anterior al crepusculo civil matutino
 */
public record DaylightResponse(
        String civilDawn,
        String sunrise,
        String sunset,
        String civilDusk,
        String latestLandingTime,
        int landingMarginMinutes,
        double usefulTimeBeforeLimitMinutes,
        double usefulTimeAfterLimitMinutes,
        boolean limitApplied,
        boolean departureBeforeDawn
) {
}
