package flightdiscovery.paull.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import flightdiscovery.paull.domain.scoring.RouteScoringService;

class RecommendationEnginePropertiesTest {

    @Test
    void defaultWeightsSumToOne() {
        assertEquals(1.0, RecommendationEngineProperties.defaults().weights().sum(), 0.0001);
    }

    @Test
    void rejectsWeightsThatDoNotSumToOne() {
        RecommendationEngineProperties.Weights weights =
                new RecommendationEngineProperties.Weights(0.5, 0.5, 0.5, 0.0, 0.0, 0.0);

        assertThrows(IllegalArgumentException.class,
                () -> new RecommendationEngineProperties(1.25, 0.85, 5, 35.0, 250.0, weights, 15));
    }

    @Test
    void rejectsOverrunRatioBelowOne() {
        assertThrows(IllegalArgumentException.class,
                () -> new RecommendationEngineProperties(0.9, 0.85, 5, 35.0, 250.0,
                        RecommendationEngineProperties.Weights.defaults(), 15));
    }

    @Test
    void scoringUsesConfiguredTimeLimit() {
        RecommendationEngineProperties strict = new RecommendationEngineProperties(
                1.0, 0.85, 5, 35.0, 250.0, RecommendationEngineProperties.Weights.defaults(), 15);

        assertEquals(0.0, new RouteScoringService(strict).timeFitScore(110.0, 100.0), 0.01);
        assertTrue(new RouteScoringService().timeFitScore(110.0, 100.0) > 0.0);
    }
}
