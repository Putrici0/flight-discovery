package flightdiscovery.paull.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class RecommendationEnginePropertiesBindingTest {

    @Autowired
    private RecommendationEngineProperties properties;

    @Test
    void applicationPropertiesMatchDocumentedDefaults() {
        assertEquals(RecommendationEngineProperties.defaults(), properties);
    }
}
