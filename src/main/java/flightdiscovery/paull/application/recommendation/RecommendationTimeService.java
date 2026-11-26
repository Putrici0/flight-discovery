package flightdiscovery.paull.application.recommendation;



import org.springframework.beans.factory.annotation.Autowired;
import flightdiscovery.paull.config.RecommendationEngineProperties;
import org.springframework.stereotype.Service;

import flightdiscovery.paull.api.recommendation.RecommendedRouteResponse;
import flightdiscovery.paull.api.recommendation.RouteDurationCategory;
import flightdiscovery.paull.domain.model.Aircraft;

@Service
public class RecommendationTimeService {

    private static final double LOW_TIME_MARGIN_RATIO = 0.90;

    private final RecommendationEngineProperties properties;

    @Autowired
    public RecommendationTimeService(RecommendationEngineProperties properties) {
        this.properties = properties;
    }

    public RecommendationTimeService() {
        this(RecommendationEngineProperties.defaults());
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
