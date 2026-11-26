package flightdiscovery.paull.domain.sun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.sun.DaylightService.DaylightLimit;
import flightdiscovery.paull.domain.sun.DaylightService.DaylightWindow;

class DaylightServiceTest {

    private static final double LAT = 27.93;
    private static final double LON = -15.39;

    private final DaylightService service = new DaylightService();

    @Test
    void lateNovemberSunsetInGranCanariaIsAroundSixFifteen() {
        DaylightWindow window = service.window(LocalDate.of(2026, 11, 27), SolarPositionService.DEFAULT_ZONE, LAT, LON);

        LocalTime sunset = window.sunset().toLocalTime();
        assertTrue(sunset.isAfter(LocalTime.of(18, 0)) && sunset.isBefore(LocalTime.of(18, 35)), "sunset " + sunset);
        long twilightMinutes = Duration.between(window.sunset(), window.civilDusk()).toMinutes();
        assertTrue(twilightMinutes >= 18 && twilightMinutes <= 30, "civil twilight " + twilightMinutes);
        assertTrue(window.civilDawn().isBefore(window.sunrise()));
    }

    @Test
    void summerDaysAreLongerThanWinterDays() {
        DaylightWindow summer = service.window(LocalDate.of(2026, 6, 21), SolarPositionService.DEFAULT_ZONE, LAT, LON);
        DaylightWindow winter = service.window(LocalDate.of(2026, 12, 21), SolarPositionService.DEFAULT_ZONE, LAT, LON);

        long summerMinutes = Duration.between(summer.sunrise(), summer.sunset()).toMinutes();
        long winterMinutes = Duration.between(winter.sunrise(), winter.sunset()).toMinutes();
        assertTrue(summerMinutes - winterMinutes > 120, summerMinutes + " vs " + winterMinutes);
    }

    @Test
    void lateAfternoonDepartureIsLimitedByCivilDuskMinusMargin() {
        LocalDateTime departure = LocalDateTime.of(2026, 11, 27, 17, 30);

        DaylightLimit limit = service.limitFor(departure, SolarPositionService.DEFAULT_ZONE, LAT, LON, 15);

        assertFalse(limit.departureBeforeDawn());
        assertEquals(limit.window().civilDusk().minusMinutes(15), limit.latestLandingTime());
        double expected = Duration.between(departure, limit.latestLandingTime()).toSeconds() / 60.0;
        assertEquals(expected, limit.minutesUntilLatestLanding(), 0.01);
        assertTrue(limit.minutesUntilLatestLanding() > 30 && limit.minutesUntilLatestLanding() < 90);
    }

    @Test
    void departureAfterLimitLeavesNoFlightTime() {
        DaylightLimit limit = service.limitFor(LocalDateTime.of(2026, 11, 27, 19, 30),
                SolarPositionService.DEFAULT_ZONE, LAT, LON, 15);

        assertEquals(0.0, limit.minutesUntilLatestLanding(), 0.01);
    }

    @Test
    void departureBeforeDawnIsFlagged() {
        DaylightLimit limit = service.limitFor(LocalDateTime.of(2026, 11, 27, 5, 30),
                SolarPositionService.DEFAULT_ZONE, LAT, LON, 15);

        assertTrue(limit.departureBeforeDawn());
        assertEquals(0.0, limit.minutesUntilLatestLanding(), 0.01);
    }
}
