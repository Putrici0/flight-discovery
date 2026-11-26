package flightdiscovery.paull.domain.sun;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.shredzone.commons.suncalc.SunTimes;
import org.springframework.stereotype.Service;

/**
 * Ventana de luz diurna (orto, ocaso y crepusculo civil) para una fecha y unas coordenadas.
 *
 * <p>El reglamento europeo SERA define el "dia" para VFR como el periodo entre el comienzo
 * del crepusculo civil matutino y el final del vespertino. Flight Discovery usa ese limite,
 * menos un margen configurable, como hora maxima orientativa de aterrizaje para no
 * recomendar rutas que acaben de noche. Es una ayuda, no una determinacion legal.</p>
 */
@Service
public class DaylightService {

    public DaylightWindow window(LocalDate date, ZoneId zone, double latitude, double longitude) {
        ZonedDateTime startOfDay = date.atStartOfDay(zone);
        SunTimes official = SunTimes.compute()
                .on(startOfDay)
                .at(latitude, longitude)
                .fullCycle()
                .execute();
        SunTimes civil = SunTimes.compute()
                .on(startOfDay)
                .at(latitude, longitude)
                .twilight(SunTimes.Twilight.CIVIL)
                .fullCycle()
                .execute();

        return new DaylightWindow(
                toLocal(civil.getRise(), zone),
                toLocal(official.getRise(), zone),
                toLocal(official.getSet(), zone),
                toLocal(civil.getSet(), zone)
        );
    }

    /**
     * Limite de luz para un vuelo que sale a {@code departure} (hora local).
     *
     * @param landingMarginMinutes minutos de margen antes del fin del crepusculo civil
     */
    public DaylightLimit limitFor(LocalDateTime departure, ZoneId zone, double latitude, double longitude,
                                  int landingMarginMinutes) {
        DaylightWindow window = window(departure.toLocalDate(), zone, latitude, longitude);
        if (window.civilDawn() == null || window.civilDusk() == null) {
            // Dia o noche polar: no aplica en Canarias; no se limita.
            return new DaylightLimit(window, null, Double.MAX_VALUE, false);
        }

        LocalDateTime latestLanding = window.civilDusk().minusMinutes(landingMarginMinutes);
        if (departure.isBefore(window.civilDawn())) {
            return new DaylightLimit(window, latestLanding, 0.0, true);
        }

        double minutesAvailable = Math.max(0.0, Duration.between(departure, latestLanding).toSeconds() / 60.0);
        return new DaylightLimit(window, latestLanding, minutesAvailable, false);
    }

    private LocalDateTime toLocal(ZonedDateTime value, ZoneId zone) {
        return value == null ? null : value.withZoneSameInstant(zone).toLocalDateTime();
    }

    /** Horas locales del dia. Pueden ser null en latitudes con dia o noche polar. */
    public record DaylightWindow(
            LocalDateTime civilDawn,
            LocalDateTime sunrise,
            LocalDateTime sunset,
            LocalDateTime civilDusk
    ) {
    }

    /**
     * @param latestLandingTime       hora local maxima orientativa de aterrizaje
     * @param minutesUntilLatestLanding minutos de vuelo posibles desde la salida hasta ese limite
     * @param departureBeforeDawn     la salida es anterior al crepusculo civil matutino
     */
    public record DaylightLimit(
            DaylightWindow window,
            LocalDateTime latestLandingTime,
            double minutesUntilLatestLanding,
            boolean departureBeforeDawn
    ) {
    }
}
