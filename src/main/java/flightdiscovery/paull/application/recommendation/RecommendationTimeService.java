package flightdiscovery.paull.application.recommendation;

import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import flightdiscovery.paull.api.recommendation.RecommendedRouteResponse;
import flightdiscovery.paull.api.recommendation.RouteDurationCategory;
import flightdiscovery.paull.config.RecommendationEngineProperties;
import flightdiscovery.paull.domain.model.Aircraft;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.sun.DaylightService.DaylightLimit;
import flightdiscovery.paull.domain.sun.DaylightService;
import flightdiscovery.paull.domain.sun.SolarPositionService;

@Service
public class RecommendationTimeService {

    private static final double LOW_TIME_MARGIN_RATIO = 0.90;

    private final RecommendationEngineProperties properties;
    private final DaylightService daylightService;

    @Autowired
    public RecommendationTimeService(RecommendationEngineProperties properties, DaylightService daylightService) {
        this.properties = properties;
        this.daylightService = daylightService;
    }

    public RecommendationTimeService(RecommendationEngineProperties properties) {
        this(properties, new DaylightService());
    }

    public RecommendationTimeService() {
        this(RecommendationEngineProperties.defaults());
    }

    /** Limite de luz diurna para una salida (hora local de Canarias) desde un aeropuerto. */
    public DaylightLimit daylightLimit(String plannedDepartureDateTime, Airport departureAirport) {
        LocalDateTime departure = SolarPositionService.parseLocalDateTime(plannedDepartureDateTime);
        return daylightService.limitFor(
                departure,
                SolarPositionService.DEFAULT_ZONE,
                departureAirport.latitude(),
                departureAirport.longitude(),
                properties.daylightLandingMarginMinutes()
        );
    }

    /** Tiempo util recortado para que el aterrizaje estimado quede dentro del limite de luz. */
    public double daylightLimitedUsefulTimeMinutes(double usefulAvailableTimeMinutes, DaylightLimit limit) {
        return Math.min(usefulAvailableTimeMinutes, limit.minutesUntilLatestLanding());
    }

    /** Tolerancia sobre el tiempo util en porcentaje (1.25 -> 25). */
    public long overrunTolerancePercent() {
        return Math.round((properties.maxOverrunRatio() - 1.0) * 100.0);
    }

    /** Motivo de descarte por tiempo, con la tolerancia configurada. */
    public String timeDiscardReason() {
        return "Estimated route time exceeds useful available time plus " + overrunTolerancePercent() + "% tolerance";
    }

    public int daylightLandingMarginMinutes() {
        return properties.daylightLandingMarginMinutes();
    }

    /** La ruta aterriza antes del limite de luz diurna. */
    public boolean landsBeforeDaylightLimit(RecommendedRouteResponse recommendation, DaylightLimit limit) {
        return recommendation.estimatedTimeMinutes() <= limit.minutesUntilLatestLanding();
    }

    public double usefulAvailableTimeMinutes(int availableFlightTimeMinutes, Aircraft aircraft, int safetyMarginPercent) {
        double availableAfterReserveMinutes = Math.max(
                0.0,
                availableFlightTimeMinutes - aircraft.recommendedReserveMinutes()
        );

        return availableAfterReserveMinutes * (100.0 - safetyMarginPercent) / 100.0;
    }

    public boolean isWithinAllowedTime(RecommendedRouteResponse recommendation, double availableTimeMinutes) {
        return recommendation.estimatedTimeMinutes() <= allowedTimeLimitMinutes(availableTimeMinutes);
    }

    public double allowedTimeLimitMinutes(double availableTimeMinutes) {
        return availableTimeMinutes * properties.maxOverrunRatio();
    }

    public RouteDurationCategory routeDurationCategory(double estimatedTimeMinutes, double usefulAvailableTimeMinutes) {
        if (usefulAvailableTimeMinutes <= 0.0) {
            return RouteDurationCategory.TOO_LONG;
        }

        double usageRatio = estimatedTimeMinutes / usefulAvailableTimeMinutes;

        if (usageRatio < 0.4) {
            return RouteDurationCategory.TOO_SHORT;
        }

        if (usageRatio < 0.7) {
            return RouteDurationCategory.SHORT;
        }

        if (usageRatio < LOW_TIME_MARGIN_RATIO) {
            return RouteDurationCategory.GOOD_FIT;
        }

        if (usageRatio <= 1.0) {
            return RouteDurationCategory.LONG;
        }

        if (usageRatio <= properties.maxOverrunRatio()) {
            return RouteDurationCategory.SLIGHTLY_OVER_TIME;
        }

        return RouteDurationCategory.TOO_LONG;
    }

    public String timeFitText(double estimatedTimeMinutes, double availableTimeMinutes) {
        if (availableTimeMinutes <= 0.0) {
            return "no puede evaluarse contra el tiempo disponible";
        }

        double usageRatio = estimatedTimeMinutes / availableTimeMinutes;

        if (usageRatio < 0.7) {
            return "aprovecha poco el tiempo disponible";
        }

        if (usageRatio <= 1.0) {
            return "aprovecha bien el tiempo disponible";
        }

        if (usageRatio <= properties.maxOverrunRatio()) {
            return "aprovecha demasiado el tiempo disponible";
        }

        return "supera demasiado el tiempo disponible";
    }
}
