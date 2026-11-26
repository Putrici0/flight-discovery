package flightdiscovery.paull.domain.sun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.sun.SolarPositionService.SolarPosition;

/**
 * Valores de referencia calculados analiticamente para la latitud de Gran Canaria (~28 N):
 * - Al mediodia solar del equinoccio la altura maxima es ~90 - 28 = 62 grados, con el sol al sur.
 * - En el solsticio de verano el sol sale por ~63 grados (ENE) y en el de invierno por ~117 (ESE).
 */
class SolarPositionServiceTest {

    private static final double LAT = 27.93;
    private static final double LON = -15.39;

    private final SolarPositionService service = new SolarPositionService();

    @Test
    void equinoxSolarNoonIsHighAndDueSouth() {
        // Mediodia solar en lon -15.39 ~ 13:01 UTC en el equinoccio de marzo (ecuacion del tiempo ~ -7 min).
        SolarPosition noon = service.position(LocalDateTime.of(2026, 3, 20, 13, 9), ZoneOffset.UTC, LAT, LON);

        assertEquals(62.0, noon.altitudeDegrees(), 1.5);
        assertEquals(180.0, noon.azimuthDegrees(), 3.0);
    }

    @Test
    void summerAndWinterSunrisesComeFromDifferentDirections() {
        SolarPosition summerSunrise = firstPositionAboveHorizon(LocalDateTime.of(2026, 6, 21, 5, 0));
        SolarPosition winterSunrise = firstPositionAboveHorizon(LocalDateTime.of(2026, 12, 21, 6, 0));

        assertEquals(63.0, summerSunrise.azimuthDegrees(), 3.0);
        assertEquals(117.0, winterSunrise.azimuthDegrees(), 3.0);
    }

    /** Recorre la manana minuto a minuto (UTC) hasta que el sol supera el horizonte. */
    private SolarPosition firstPositionAboveHorizon(LocalDateTime startUtc) {
        for (int minute = 0; minute < 6 * 60; minute++) {
            SolarPosition position = service.position(startUtc.plusMinutes(minute), ZoneOffset.UTC, LAT, LON);
            if (position.altitudeDegrees() > 0.0) {
                return position;
            }
        }
        throw new AssertionError("sun did not rise");
    }

    @Test
    void nightHasNoUsefulLight() {
        SolarPosition night = service.position("2026-11-27T22:00", LAT, LON);

        assertTrue(night.altitudeDegrees() < 0.0);
        assertFalse(night.hasUsefulLight());
    }

    @Test
    void localTimeUsesCanaryTimeZone() {
        // 14:00 hora local de invierno (UTC+0) en Canarias: sol alto y al sur-suroeste.
        SolarPosition afternoon = service.position("2026-11-27T14:00", LAT, LON);

        assertTrue(afternoon.hasUsefulLight());
        assertTrue(afternoon.azimuthDegrees() > 180.0 && afternoon.azimuthDegrees() < 230.0,
                "azimuth " + afternoon.azimuthDegrees());
    }
}
