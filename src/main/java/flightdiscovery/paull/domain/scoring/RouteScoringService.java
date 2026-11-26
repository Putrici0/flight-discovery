package flightdiscovery.paull.domain.scoring;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import flightdiscovery.paull.config.RecommendationEngineProperties;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.InterIslandPolicy;
import flightdiscovery.paull.domain.model.RouteScore;

@Service
public class RouteScoringService {

    private static final double NEUTRAL_VISUAL_ORIENTATION_SCORE = 70.0;

    private final RecommendationEngineProperties properties;

    @Autowired
    public RouteScoringService(RecommendationEngineProperties properties) {
        this.properties = properties;
    }

    public RouteScoringService() {
        this(RecommendationEngineProperties.defaults());
    }

    public RouteScore score(
            FlightRoute route,
            double estimatedTimeMinutes,
            double availableTimeMinutes,
            double estimatedCost,
            String preference,
            double weatherScore
    ) {
        return score(route, estimatedTimeMinutes, availableTimeMinutes, estimatedCost, preference, weatherScore,
                NEUTRAL_VISUAL_ORIENTATION_SCORE);
    }

    public RouteScore score(
            FlightRoute route,
            double estimatedTimeMinutes,
            double availableTimeMinutes,
            double estimatedCost,
            String preference,
            double weatherScore,
            double visualOrientationScore
    ) {
        return score(route, estimatedTimeMinutes, availableTimeMinutes, estimatedCost, preference, weatherScore,
                visualOrientationScore, InterIslandPolicy.isInterIslandPreference(preference));
    }

    /**
     * @param interIslandAllowed las rutas entre islas no se penalizan (el usuario las pidio o las
     *                           rutas locales no aprovechan el tiempo util)
     */
    public RouteScore score(
            FlightRoute route,
            double estimatedTimeMinutes,
            double availableTimeMinutes,
            double estimatedCost,
            String preference,
            double weatherScore,
            double visualOrientationScore,
            boolean interIslandAllowed
    ) {
        double normalizedWeatherScore = clampScore(weatherScore);
        double normalizedVisualOrientationScore = clampScore(visualOrientationScore);
        double timeFitScore = timeFitScore(estimatedTimeMinutes, availableTimeMinutes, preference);
        double preferenceScore = preferenceScore(route, preference);
        double scenicScore = scenicScore(route);
        double costScore = costScore(estimatedCost);
        RecommendationEngineProperties.Weights weights = properties.weights();
        double totalScore = clampScore(normalizedWeatherScore * weights.weather()
                + timeFitScore * weights.timeFit()
                + scenicScore * weights.scenic()
                + normalizedVisualOrientationScore * weights.visualOrientation()
                + preferenceScore * weights.preference()
                + costScore * weights.cost());
        if (InterIslandPolicy.isInterIslandRoute(route) && !interIslandAllowed) {
            totalScore = clampScore(totalScore - properties.interIslandPenalty());
        }

        return new RouteScore(
                round(normalizedWeatherScore),
                round(timeFitScore),
                round(preferenceScore),
                round(scenicScore),
                round(normalizedVisualOrientationScore),
                round(costScore),
                round(totalScore)
        );
    }

    public double timeFitScore(double estimatedTimeMinutes, double availableTimeMinutes) {
        return timeFitScore(estimatedTimeMinutes, availableTimeMinutes, null);
    }

    public double timeFitScore(double estimatedTimeMinutes, double availableTimeMinutes, String preference) {
        if (availableTimeMinutes <= 0) {
            return 0.0;
        }

        double usageRatio = estimatedTimeMinutes / availableTimeMinutes;
        double targetDurationMinutes = availableTimeMinutes * properties.targetDurationRatio();

        if (usageRatio <= 0.0) {
            return 0.0;
        }

        if (usageRatio > properties.maxOverrunRatio()) {
            return 0.0;
        }

        if (isShortPreference(preference) && usageRatio < 0.7) {
            return 85.0;
        }

        if (usageRatio < 0.4) {
            return 15.0 + usageRatio / 0.4 * 10.0;
        }

        if (usageRatio < 0.6) {
            return 40.0 + (usageRatio - 0.4) / 0.2 * 15.0;
        }

        if (usageRatio < 0.7) {
            return 55.0 + (usageRatio - 0.6) / 0.1 * 15.0;
        }

        if (usageRatio <= 1.0) {
            double distanceFromTargetRatio = Math.abs(estimatedTimeMinutes - targetDurationMinutes) / availableTimeMinutes;
            return 100.0 - distanceFromTargetRatio / 0.15 * 15.0;
        }

        return 70.0 - (usageRatio - 1.0) / 0.25 * 55.0;
    }

    public double costScore(double estimatedCost) {
        if (estimatedCost <= 0.0) {
            return 100.0;
        }

        return clampScore(100.0 - estimatedCost / properties.maxCostForScore() * 100.0);
    }

    public double scenicScore(FlightRoute route) {
        if (route.scenicScore() <= 10.0) {
            return route.scenicScore() * 10.0;
        }

        return Math.min(100.0, route.scenicScore());
    }

    public double preferenceScore(FlightRoute route, String preference) {
        if (preference == null || preference.isBlank() || preference.trim().equalsIgnoreCase("any")) {
            return 60.0;
        }

        String normalizedPreference = preference.trim().toLowerCase();
        boolean exactMatch = route.tags().stream()
                .anyMatch(tag -> tag.equalsIgnoreCase(normalizedPreference));
        if (exactMatch) {
            return 100.0;
        }

        boolean partialMatch = route.tags().stream()
                .map(tag -> tag.trim().toLowerCase())
                .anyMatch(tag -> tag.contains(normalizedPreference) || normalizedPreference.contains(tag));

        return partialMatch ? 70.0 : 35.0;
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private double clampScore(double value) {
        return Math.max(0.0, Math.min(100.0, value));
    }

    private boolean isShortPreference(String preference) {
        return preference != null && preference.trim().equalsIgnoreCase("short");
    }
}
