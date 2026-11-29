package flightdiscovery.paull.api.recommendation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import flightdiscovery.paull.application.recommendation.RecommendationService;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/recommendations")
public class RecommendationController {

    private final RecommendationService recommendationService;
    private final boolean debugEndpointEnabled;

    public RecommendationController(
            RecommendationService recommendationService,
            @Value("${flight-discovery.debug-endpoint-enabled:false}") boolean debugEndpointEnabled
    ) {
        this.recommendationService = recommendationService;
        this.debugEndpointEnabled = debugEndpointEnabled;
    }

    @PostMapping
    public RecommendationResponse recommend(@Valid @RequestBody RecommendationRequest request) {
        return recommendationService.recommend(request);
    }

    @PostMapping("/debug")
    public RecommendationDevelopmentDebugResponse debug(@Valid @RequestBody RecommendationRequest request) {
        if (!debugEndpointEnabled) {
            // Expone datos internos del motor: solo existe si se activa a proposito.
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return recommendationService.debug(request);
    }
}
