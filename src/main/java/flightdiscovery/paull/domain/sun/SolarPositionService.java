package flightdiscovery.paull.domain.sun;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

import org.shredzone.commons.suncalc.SunPosition;
import org.springframework.stereotype.Service;

/**
 * Posicion astronomica del sol (azimut y altura) para una fecha, hora y coordenadas.
 *
 * <p>Usa commons-suncalc, que implementa los algoritmos astronomicos habituales con
 * precision suficiente para valorar orientacion visual (error muy inferior a 1 grado).
 * Sustituye a la aproximacion lineal anterior, que ignoraba fecha, latitud y estacion.</p>
 */
@Service
public class SolarPositionService {

    /** Zona horaria por defecto de los aerodromos del catalogo (Canarias). */
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Atlantic/Canary");

    /**
     * Altura minima del sol (grados) para considerar que hay luz util para observar paisaje.
     * Por debajo, la valoracion de orientacion solar se trata como luz baja.
     */
    public static final double USEFUL_LIGHT_MIN_ALTITUDE_DEGREES = 0.0;

    public SolarPosition position(LocalDateTime localDateTime, ZoneId zone, double latitude, double longitude) {
        ZonedDateTime when = localDateTime.atZone(zone);
        SunPosition sun = SunPosition.compute()
                .on(when)
                .at(latitude, longitude)
                .execute();

        return new SolarPosition(normalizeAzimuth(sun.getAzimuth()), sun.getAltitude());
    }

    public SolarPosition position(String plannedDepartureDateTime, double latitude, double longitude) {
        return position(parseLocalDateTime(plannedDepartureDateTime), DEFAULT_ZONE, latitude, longitude);
    }

    public static LocalDateTime parseLocalDateTime(String plannedDepartureDateTime) {
        try {
            return LocalDateTime.parse(plannedDepartureDateTime);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(
                    "plannedDepartureDateTime must use the format yyyy-MM-ddTHH:mm: " + plannedDepartureDateTime,
                    exception
            );
        }
    }

    private double normalizeAzimuth(double azimuth) {
        double normalized = azimuth % 360.0;
        return normalized < 0.0 ? normalized + 360.0 : normalized;
    }

    /**
     * @param azimuthDegrees  azimut verdadero, 0 = norte, sentido horario
     * @param altitudeDegrees altura sobre el horizonte (negativa = bajo el horizonte)
     */
    public record SolarPosition(double azimuthDegrees, double altitudeDegrees) {

        public boolean hasUsefulLight() {
            return altitudeDegrees > USEFUL_LIGHT_MIN_ALTITUDE_DEGREES;
        }
    }
}
