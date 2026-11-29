package flightdiscovery.paull.application.recommendation;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import flightdiscovery.paull.api.recommendation.DaylightResponse;
import flightdiscovery.paull.api.recommendation.RecommendationCandidateDebug;
import flightdiscovery.paull.api.recommendation.RecommendationDebugInfo;
import flightdiscovery.paull.api.recommendation.RecommendationDevelopmentDebugResponse;
import flightdiscovery.paull.api.recommendation.RecommendationRequest;
import flightdiscovery.paull.api.recommendation.RecommendationResponse;
import flightdiscovery.paull.api.recommendation.RecommendationRouteDiscardDebug;
import flightdiscovery.paull.api.recommendation.RecommendedRouteResponse;
import flightdiscovery.paull.api.recommendation.SightseeingManeuverResponse;
import flightdiscovery.paull.domain.calculation.RouteCalculationService;
import flightdiscovery.paull.domain.model.Aircraft;
import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.AirportFuelPrice;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.InterIslandPolicy;
import flightdiscovery.paull.domain.model.FuelPrice;
import flightdiscovery.paull.domain.model.FuelPriceSource;
import flightdiscovery.paull.domain.model.RouteAviationWeatherSummary;
import flightdiscovery.paull.domain.model.RouteOrientationAnalysis;
import flightdiscovery.paull.domain.model.RouteScore;
import flightdiscovery.paull.domain.model.RouteWeatherSummary;
import flightdiscovery.paull.domain.model.Waypoint;
import flightdiscovery.paull.domain.model.WeatherData;
import flightdiscovery.paull.domain.repository.MockAircraftRepository;
import flightdiscovery.paull.domain.repository.MockAirportRepository;
import flightdiscovery.paull.domain.repository.MockFuelPriceRepository;
import flightdiscovery.paull.domain.repository.MockRouteRepository;
import flightdiscovery.paull.domain.scoring.RouteScoringService;
import flightdiscovery.paull.domain.sun.DaylightService.DaylightLimit;
import flightdiscovery.paull.domain.sun.SolarPositionService;
import flightdiscovery.paull.domain.weather.MockWeatherService;
import flightdiscovery.paull.domain.weather.OpenMeteoWeatherService;
import flightdiscovery.paull.domain.weather.WeatherService;

@Service
public class RecommendationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(RecommendationService.class);
    private static final int MIN_RECOMMENDATIONS = 3;
    /** Si la mejor ruta usa menos de esta fraccion del tiempo util, se avisa al usuario. */
    private static final double LOW_BEST_USAGE_WARNING_RATIO = 0.65;
    private static final double LOW_TIME_MARGIN_RATIO = 0.90;
    private static final double HIGH_COST_THRESHOLD_EUR = 150.0;
    private static final double SIGHTSEEING_TARGET_USEFUL_TIME_RATIO = 0.85;
    private static final String DAYLIGHT_DISCARD_REASON = "Estimated landing is after the daylight limit (end of civil twilight minus margin)";
    private static final DateTimeFormatter LOCAL_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    private static final String FINAL_SELECTION_DISCARD_REASON = "Not selected after score and diversity recommendation limit";

    private final MockRouteRepository routeRepository;
    private final MockAirportRepository airportRepository;
    private final MockAircraftRepository aircraftRepository;
    private final MockFuelPriceRepository fuelPriceRepository;
    private final RouteCalculationService routeCalculationService;
    private final RouteScoringService routeScoringService;
    private final RouteCandidateGenerator routeCandidateGenerator;
    private final RecommendationTimeService recommendationTimeService;
    private final RecommendationSelectionService recommendationSelectionService;
    private final SightseeingService sightseeingService;
    private final SunExposureService sunExposureService;
    private final RouteWeatherSummaryService routeWeatherSummaryService;
    private final RouteAviationWeatherService routeAviationWeatherService;
    private final WeatherService weatherService;
    private final Clock clock;
    /*
     * Proveedores elegidos por peticion (weatherProvider). Se crean una sola vez y se
     * reutilizan para que su cache sirva entre peticiones; antes se creaba uno nuevo
     * en cada recomendacion y la cache de Open-Meteo se perdia siempre.
     */
    private final MockWeatherService requestMockWeatherService = new MockWeatherService();
    private volatile OpenMeteoWeatherService requestOpenMeteoWeatherService;

    public RecommendationService(
            MockRouteRepository routeRepository,
            MockAirportRepository airportRepository,
            MockAircraftRepository aircraftRepository,
            MockFuelPriceRepository fuelPriceRepository,
            RouteCalculationService routeCalculationService,
            RouteScoringService routeScoringService,
            RouteCandidateGenerator routeCandidateGenerator,
            RecommendationTimeService recommendationTimeService,
            RecommendationSelectionService recommendationSelectionService,
            SightseeingService sightseeingService,
            SunExposureService sunExposureService,
            RouteWeatherSummaryService routeWeatherSummaryService,
            RouteAviationWeatherService routeAviationWeatherService,
            WeatherService weatherService
    ) {
        this(routeRepository, airportRepository, aircraftRepository, fuelPriceRepository, routeCalculationService,
                routeScoringService, routeCandidateGenerator, recommendationTimeService, recommendationSelectionService,
                sightseeingService, sunExposureService, routeWeatherSummaryService, routeAviationWeatherService,
                weatherService, Clock.system(SolarPositionService.DEFAULT_ZONE));
    }

    @Autowired
    public RecommendationService(
            MockRouteRepository routeRepository,
            MockAirportRepository airportRepository,
            MockAircraftRepository aircraftRepository,
            MockFuelPriceRepository fuelPriceRepository,
            RouteCalculationService routeCalculationService,
            RouteScoringService routeScoringService,
            RouteCandidateGenerator routeCandidateGenerator,
            RecommendationTimeService recommendationTimeService,
            RecommendationSelectionService recommendationSelectionService,
            SightseeingService sightseeingService,
            SunExposureService sunExposureService,
            RouteWeatherSummaryService routeWeatherSummaryService,
            RouteAviationWeatherService routeAviationWeatherService,
            WeatherService weatherService,
            Clock clock
    ) {
        this.clock = clock;
        this.routeRepository = routeRepository;
        this.airportRepository = airportRepository;
        this.aircraftRepository = aircraftRepository;
        this.fuelPriceRepository = fuelPriceRepository;
        this.routeCalculationService = routeCalculationService;
        this.routeScoringService = routeScoringService;
        this.routeCandidateGenerator = routeCandidateGenerator;
        this.recommendationTimeService = recommendationTimeService;
        this.recommendationSelectionService = recommendationSelectionService;
        this.sightseeingService = sightseeingService;
        this.sunExposureService = sunExposureService;
        this.routeWeatherSummaryService = routeWeatherSummaryService;
        this.routeAviationWeatherService = routeAviationWeatherService;
        this.weatherService = weatherService;
    }

    public RecommendationResponse recommend(RecommendationRequest request) {
        RecommendationRun run = runRecommendation(withResolvedDeparture(request));
        int scoredRoutesDiscardedByTime = run.scoredRoutes().size() - run.usefulTimeViableRoutes().size();
        RecommendationDebugInfo debugInfo = new RecommendationDebugInfo(
                run.generationResult().generatedCandidateRoutes(),
                run.generationResult().discardedByTimeRoutes() + scoredRoutesDiscardedByTime,
                run.viableRecommendations().size(),
                aviationWeatherAirportCount(run.viableRecommendations()),
                aviationWeatherWarningCount(run.viableRecommendations())
        );

        return new RecommendationResponse(
                run.viableRecommendations(),
                warnings(run.viableRecommendations(), run),
                daylightResponse(run),
                debugInfo
        );
    }

    public RecommendationDevelopmentDebugResponse debug(RecommendationRequest originalRequest) {
        RecommendationRequest request = withResolvedDeparture(originalRequest);
        RecommendationRun run = runRecommendation(request);
        List<RecommendationRouteDiscardDebug> discards = new ArrayList<>();
        discards.addAll(run.generationResult().discardedRoutes().stream()
                .map(discard -> toDiscardDebug(discard, "GENERATED_TIME_FILTER"))
                .toList());
        discards.addAll(run.scoredRoutes().stream()
                .filter(scoredRoute -> recommendationTimeService.isWithinAllowedTime(scoredRoute.recommendation(), run.usefulAvailableTimeMinutes()))
                .filter(scoredRoute -> !recommendationTimeService.landsBeforeDaylightLimit(scoredRoute.recommendation(), run.daylightLimit()))
                .map(scoredRoute -> new RecommendationRouteDiscardDebug(
                        scoredRoute.route().id(),
                        scoredRoute.route().name(),
                        "DAYLIGHT_FILTER",
                        DAYLIGHT_DISCARD_REASON,
                        scoredRoute.recommendation().estimatedTimeMinutes(),
                        round(run.daylightLimit().minutesUntilLatestLanding())
                ))
                .toList());
        discards.addAll(run.scoredRoutes().stream()
                .filter(scoredRoute -> !recommendationTimeService.isWithinAllowedTime(scoredRoute.recommendation(), run.usefulAvailableTimeMinutes()))
                .map(scoredRoute -> new RecommendationRouteDiscardDebug(
                        scoredRoute.route().id(),
                        scoredRoute.route().name(),
                        "SCORING_TIME_FILTER",
                        recommendationTimeService.timeDiscardReason(),
                        scoredRoute.recommendation().estimatedTimeMinutes(),
                        round(recommendationTimeService.allowedTimeLimitMinutes(run.usefulAvailableTimeMinutes()))
                ))
                .toList());
        discards.addAll(run.usefulTimeViableRoutes().stream()
                .filter(scoredRoute -> run.viableRecommendations().stream()
                        .noneMatch(recommendation -> recommendation.id().equals(scoredRoute.recommendation().id())))
                .filter(scoredRoute -> run.similarRoutes().stream()
                        .noneMatch(similarRoute -> similarRoute.route().id().equals(scoredRoute.route().id())))
                .map(scoredRoute -> new RecommendationRouteDiscardDebug(
                        scoredRoute.route().id(),
                        scoredRoute.route().name(),
                        "FINAL_SELECTION",
                        FINAL_SELECTION_DISCARD_REASON,
                        scoredRoute.recommendation().estimatedTimeMinutes(),
                        round(recommendationTimeService.allowedTimeLimitMinutes(run.usefulAvailableTimeMinutes()))
                ))
                .toList());
        discards.addAll(run.similarRoutes().stream()
                .map(scoredRoute -> new RecommendationRouteDiscardDebug(
                        scoredRoute.route().id(),
                        scoredRoute.route().name(),
                        "FINAL_SIMILARITY_FILTER",
                        "Too similar to an already selected recommendation",
                        scoredRoute.recommendation().estimatedTimeMinutes(),
                        round(recommendationTimeService.allowedTimeLimitMinutes(run.usefulAvailableTimeMinutes()))
                ))
                .toList());
        List<RecommendationCandidateDebug> candidates = candidateDebugRows(
                run.scoredRoutes(),
                run.generationResult().discardedRoutes(),
                discards,
                run.viableRecommendations()
        );

        return new RecommendationDevelopmentDebugResponse(
                request,
                run.aircraft(),
                request.effectivePlannedDepartureDateTime(),
                weatherProvider(run.viableRecommendations()),
                run.viableScoredRoutes().stream()
                        .flatMap(scoredRoute -> routeWeatherSummaryService.routeWeatherPoints(scoredRoute.route(), run.departureAirport()).stream())
                        .distinct()
                        .toList(),
                run.viableRecommendations().stream()
                        .map(RecommendedRouteResponse::aviationWeather)
                        .toList(),
                run.fuelPrice().fuelType(),
                run.fuelPrice().pricePerLiter(),
                run.fuelPrice().source().name(),
                run.fuelPrice().isMock(),
                run.fuelPrice().airportCode(),
                round(run.usefulAvailableTimeMinutes() * SIGHTSEEING_TARGET_USEFUL_TIME_RATIO),
                round(run.usefulAvailableTimeMinutes()),
                run.generationResult().compatibleWaypointCount(),
                run.generationResult().generatedCandidateRoutes(),
                discards.size(),
                run.viableRecommendations().size(),
                candidates,
                discards,
                run.viableRecommendations()
        );
    }

    /** Fija la hora de salida (la indicada o la actual en Canarias) para todo el calculo. */
    private RecommendationRequest withResolvedDeparture(RecommendationRequest request) {
        return request.withPlannedDepartureDateTime(request.effectivePlannedDepartureDateTime(clock));
    }

    private RecommendationRun runRecommendation(RecommendationRequest request) {
        Aircraft aircraft = resolveAircraft(request);
        double cruiseSpeedKmh = resolveCruiseSpeed(request, aircraft);
        double fuelBurnLitersPerHour = resolveFuelBurn(request, aircraft);
        double usefulTimeBeforeDaylightMinutes = recommendationTimeService.usefulAvailableTimeMinutes(
                request.availableFlightTimeMinutes(),
                aircraft,
                request.effectiveSafetyMarginPercent()
        );
        Airport departureAirport = resolveDepartureAirport(request.departureAirport());
        DaylightLimit daylightLimit = recommendationTimeService.daylightLimit(
                request.effectivePlannedDepartureDateTime(),
                departureAirport
        );
        double usefulAvailableTimeMinutes = recommendationTimeService.daylightLimitedUsefulTimeMinutes(
                usefulTimeBeforeDaylightMinutes,
                daylightLimit
        );
        FuelPrice fuelPrice = resolveFuelPrice(request, aircraft, departureAirport);
        WeatherService activeWeatherService = resolveWeatherService(request);
        List<FlightRoute> allPredefinedRoutes = routeRepository.findAll();
        List<FlightRoute> predefinedRoutes = routeRepository.findByDepartureAirportCode(departureAirport.code());

        LOGGER.info("Recommendation diagnostics: predefinedRoutesTotal={} predefinedRoutesForDeparture={} departureAirport={} availableFlightTimeMinutes={} recommendedReserveMinutes={} safetyMarginPercent={} usefulAvailableTimeMinutes={} fuelType={} fuelPricePerLiter={} fuelPriceSource={}",
                allPredefinedRoutes.size(),
                predefinedRoutes.size(),
                departureAirport.code(),
                request.availableFlightTimeMinutes(),
                aircraft.recommendedReserveMinutes(),
                request.effectiveSafetyMarginPercent(),
                round(usefulAvailableTimeMinutes),
                fuelPrice.fuelType(),
                fuelPrice.pricePerLiter(),
                fuelPrice.source());

        RouteGenerationResult generationResult = routeCandidateGenerator.generateWithDebug(
                departureAirport,
                usefulAvailableTimeMinutes,
                cruiseSpeedKmh,
                request.preference()
        );
        List<FlightRoute> generatedRoutes = generationResult.routes();
        List<FlightRoute> routesForScoring = Stream.concat(predefinedRoutes.stream(), generatedRoutes.stream())
                .toList();
        LOGGER.info("Recommendation diagnostics: routesReachingScoring={} predefinedReachingScoring={} generatedReachingScoring={}",
                routesForScoring.size(), predefinedRoutes.size(), generatedRoutes.size());

        activeWeatherService.prefetch(
                routesForScoring.stream()
                        .flatMap(route -> routeWeatherSummaryService.routeWeatherPoints(route, departureAirport).stream())
                        .toList(),
                LocalDateTime.parse(request.effectivePlannedDepartureDateTime()).toLocalDate());
        List<ScoredRoute> scoredRoutes = routesForScoring.stream()
                .map(route -> new ScoredRoute(
                        route,
                        toRecommendation(route, request, departureAirport, usefulAvailableTimeMinutes, cruiseSpeedKmh, fuelBurnLitersPerHour, fuelPrice, activeWeatherService, generationResult.interIslandJustified())
                ))
                .toList();
        List<ScoredRoute> usefulTimeViableRoutes = scoredRoutes.stream()
                .filter(scoredRoute -> recommendationTimeService.isWithinAllowedTime(scoredRoute.recommendation(), usefulAvailableTimeMinutes))
                .filter(scoredRoute -> recommendationTimeService.landsBeforeDaylightLimit(scoredRoute.recommendation(), daylightLimit))
                .toList();
        RecommendationSelectionResult selectionResult = recommendationSelectionService.selectDiverseRecommendations(
                usefulTimeViableRoutes,
                request.preference(),
                generationResult.interIslandJustified()
        );
        List<ScoredRoute> viableScoredRoutes = selectionResult.selectedRoutes();
        List<RecommendedRouteResponse> viableRecommendations = viableScoredRoutes.stream()
                .map(ScoredRoute::recommendation)
                .toList();
        LOGGER.info("Recommendation diagnostics: scoredRecommendations={} discardedScoredRecommendationsByUsefulTime={} usefulTimeViableScoredRecommendations={} returnedRecommendations={}",
                scoredRoutes.size(),
                scoredRoutes.size() - usefulTimeViableRoutes.size(),
                usefulTimeViableRoutes.size(),
                viableRecommendations.size());

        return new RecommendationRun(
                request.preference(),
                LocalDateTime.parse(request.effectivePlannedDepartureDateTime()),
                aircraft,
                departureAirport,
                fuelPrice,
                usefulTimeBeforeDaylightMinutes,
                usefulAvailableTimeMinutes,
                daylightLimit,
                generationResult,
                scoredRoutes,
                usefulTimeViableRoutes,
                viableScoredRoutes,
                viableRecommendations,
                selectionResult.similarRoutes()
        );
    }

    private List<RecommendationCandidateDebug> candidateDebugRows(
            List<ScoredRoute> scoredRoutes,
            List<RouteCandidateDiscard> generationDiscards,
            List<RecommendationRouteDiscardDebug> discards,
            List<RecommendedRouteResponse> viableRecommendations
    ) {
        List<RecommendationCandidateDebug> candidates = new ArrayList<>();
        candidates.addAll(scoredRoutes.stream()
                .map(scoredRoute -> toCandidateDebug(scoredRoute, discards, viableRecommendations))
                .toList());
        candidates.addAll(generationDiscards.stream()
                .map(discard -> new RecommendationCandidateDebug(
                        discard.route().id(),
                        discard.route().name(),
                        discard.route().routeType(),
                        discard.estimatedTimeMinutes(),
                        null,
                        null,
                        null,
                        true,
                        "GENERATION",
                        discard.reason()
                ))
                .toList());

        return candidates;
    }

    private RecommendationCandidateDebug toCandidateDebug(
            ScoredRoute scoredRoute,
            List<RecommendationRouteDiscardDebug> discards,
            List<RecommendedRouteResponse> viableRecommendations
    ) {
        RecommendedRouteResponse recommendation = scoredRoute.recommendation();
        RecommendationRouteDiscardDebug discard = discards.stream()
                .filter(candidateDiscard -> candidateDiscard.routeId().equals(recommendation.id()))
                .findFirst()
                .orElse(null);
        boolean selected = viableRecommendations.stream()
                .anyMatch(finalRecommendation -> finalRecommendation.id().equals(recommendation.id()));

        return new RecommendationCandidateDebug(
                recommendation.id(),
                recommendation.name(),
                recommendation.routeType(),
                recommendation.estimatedTimeMinutes(),
                recommendation.totalScore(),
                recommendation.scoreBreakdown().timeFitScore(),
                recommendation.scoreBreakdown().costScore(),
                !selected,
                discard == null ? null : discard.stage(),
                discard == null ? null : discard.reason()
        );
    }

    private RecommendationRouteDiscardDebug toDiscardDebug(RouteCandidateDiscard discard, String stage) {
        return new RecommendationRouteDiscardDebug(
                discard.route().id(),
                discard.route().name(),
                stage,
                discard.reason(),
                discard.estimatedTimeMinutes(),
                discard.limitMinutes()
        );
    }

    private RecommendedRouteResponse toRecommendation(
            FlightRoute route,
            RecommendationRequest request,
            Airport departureAirport,
            double usefulFlightTimeMinutes,
            double cruiseSpeedKmh,
            double fuelBurnLitersPerHour,
            FuelPrice fuelPrice,
            WeatherService activeWeatherService,
            boolean interIslandAllowed
    ) {
        double approximateDistanceKm = routeCalculationService.totalDistanceKm(route);
        double baseFlightTimeHours = routeCalculationService.estimatedTimeHours(approximateDistanceKm, cruiseSpeedKmh);
        double baseFlightTimeMinutes = routeCalculationService.estimatedTimeMinutes(baseFlightTimeHours);
        double sightseeingTimeMinutes = sightseeingService.sightseeingTimeMinutes(route, baseFlightTimeMinutes, usefulFlightTimeMinutes);
        double estimatedTimeMinutes = baseFlightTimeMinutes + sightseeingTimeMinutes;
        double estimatedTimeHours = estimatedTimeMinutes / 60.0;
        double estimatedFuelLiters = routeCalculationService.estimatedFuelLiters(estimatedTimeMinutes, fuelBurnLitersPerHour);
        double estimatedCost = routeCalculationService.estimatedCost(estimatedFuelLiters, fuelPrice.pricePerLiter());
        String plannedDepartureDateTime = request.effectivePlannedDepartureDateTime();
        LocalDateTime parsedPlannedDepartureDateTime = LocalDateTime.parse(plannedDepartureDateTime);
        WeatherData fallbackWeatherData = activeWeatherService.weatherFor(route, parsedPlannedDepartureDateTime);
        RouteWeatherSummary routeWeatherSummary = routeWeatherSummaryService.routeWeatherSummary(
                route,
                departureAirport,
                parsedPlannedDepartureDateTime,
                estimatedTimeMinutes,
                fallbackWeatherData,
                activeWeatherService
        );
        RouteAviationWeatherSummary aviationWeather = routeAviationWeatherService.aviationWeatherSummary(route, departureAirport);
        WeatherData weatherData = new WeatherData(
                routeWeatherSummary.averageWindKmh(),
                routeWeatherSummary.averageCloudCoverPercent(),
                routeWeatherSummary.maxPrecipitationProbability(),
                routeWeatherSummary.minVisibilityKm(),
                routeWeatherSummary.averageTemperatureCelsius(),
                routeWeatherSummary.weatherScore(),
                routeWeatherSummary.provider(),
                routeWeatherSummary.isMock()
        );
        double sunAzimuthDegrees = sunExposureService.sunAzimuthDegrees(
                plannedDepartureDateTime,
                departureAirport.latitude(),
                departureAirport.longitude()
        );
        List<SightseeingManeuverResponse> sightseeingManeuvers = sightseeingService.sightseeingManeuvers(route, sightseeingTimeMinutes, cruiseSpeedKmh, sunAzimuthDegrees);
        List<Waypoint> flightPath = sightseeingService.flightPath(route, airportWaypoint(departureAirport), sightseeingManeuvers);
        RouteOrientationAnalysis orientationAnalysis = sunExposureService.orientationAnalysis(
                route,
                airportWaypoint(departureAirport),
                sunAzimuthDegrees,
                plannedDepartureDateTime
        );
        RouteScore score = routeScoringService.score(
                route,
                estimatedTimeMinutes,
                usefulFlightTimeMinutes,
                estimatedCost,
                request.preference(),
                weatherData.weatherScore(),
                orientationAnalysis.orientationScore(),
                interIslandAllowed
        );
        double totalScore = score.totalScore();

        return new RecommendedRouteResponse(
                route.id(),
                route.name(),
                route.description(),
                route.routeType(),
                route.waypoints(),
                flightPath,
                sightseeingManeuvers,
                round(approximateDistanceKm),
                round(baseFlightTimeMinutes),
                round(sightseeingTimeMinutes),
                plannedDepartureDateTime,
                round(sunAzimuthDegrees),
                round(orientationAnalysis.sunExposureScore()),
                orientationAnalysis.summary(),
                round(orientationAnalysis.visualOrientationScore()),
                round(orientationAnalysis.orientationScore()),
                orientationAnalysis.predominantSunPosition(),
                orientationAnalysis.recommendedViewingSide(),
                orientationAnalysis.favorableReason(),
                orientationAnalysis.frontalSunLegs(),
                orientationAnalysis.legs(),
                round(estimatedTimeMinutes),
                round(estimatedTimeHours),
                recommendationTimeService.routeDurationCategory(estimatedTimeMinutes, usefulFlightTimeMinutes),
                roundOneDecimal(estimatedFuelLiters),
                fuelPrice.pricePerLiter(),
                fuelPrice.source().name(),
                fuelPrice.isMock(),
                fuelPrice.fuelType(),
                fuelPrice.airportCode(),
                roundTwoDecimals(estimatedCost),
                totalScore,
                score.weatherScore(),
                weatherData.provider(),
                weatherData.isMock(),
                weatherData.windKmh(),
                weatherData.cloudCoverPercent(),
                weatherData.precipitationProbability(),
                weatherData.visibilityKm(),
                weatherData.temperatureCelsius(),
                routeWeatherSummary,
                aviationWeather,
                score,
                explanation(route, request, usefulFlightTimeMinutes, estimatedTimeMinutes, sightseeingTimeMinutes, estimatedFuelLiters, estimatedCost, score, weatherData, orientationAnalysis, interIslandAllowed),
                routeWarnings(estimatedTimeMinutes, usefulFlightTimeMinutes, estimatedCost, weatherData)
        );
    }

    private int aviationWeatherAirportCount(List<RecommendedRouteResponse> recommendations) {
        return recommendations.stream()
                .map(RecommendedRouteResponse::aviationWeather)
                .filter(summary -> summary != null && summary.airports() != null)
                .mapToInt(summary -> summary.airports().size())
                .sum();
    }

    private int aviationWeatherWarningCount(List<RecommendedRouteResponse> recommendations) {
        return recommendations.stream()
                .map(RecommendedRouteResponse::aviationWeather)
                .filter(summary -> summary != null && summary.warnings() != null)
                .mapToInt(summary -> summary.warnings().size())
                .sum();
    }

    private Waypoint airportWaypoint(Airport airport) {
        return new Waypoint(airport.code(), airport.latitude(), airport.longitude());
    }

    private List<String> warnings(List<RecommendedRouteResponse> recommendations, RecommendationRun run) {
        List<String> warnings = new ArrayList<>();
        DaylightLimit limit = run.daylightLimit();
        if (run.usefulTimeBeforeDaylightMinutes() <= 0.0) {
            warnings.add("El tiempo disponible no cubre la reserva del avion ("
                    + run.aircraft().recommendedReserveMinutes() + " min) y el margen de seguridad, "
                    + "asi que no queda tiempo util de vuelo. Indica mas tiempo disponible.");
            return warnings;
        }
        if (limit.departureBeforeDawn()) {
            warnings.add("La salida prevista (" + formatClock(run.plannedDeparture()) + ") es de noche: todavia no hay luz "
                    + "hasta las " + formatClock(limit.window().civilDawn()) + " (amanece a las "
                    + formatClock(limit.window().sunrise()) + "). Elige una hora de salida con luz de dia.");
            return warnings;
        }
        if (limit.latestLandingTime() != null && run.usefulAvailableTimeMinutes() <= 0.0) {
            warnings.add("La salida prevista (" + formatClock(run.plannedDeparture()) + ") es demasiado tarde: para volar con luz "
                    + "hay que aterrizar antes de las " + formatClock(limit.latestLandingTime()) + " (el sol se pone a las "
                    + formatClock(limit.window().sunset()) + "). Elige una hora de salida anterior o un dia distinto, "
                    + "por ejemplo por la manana (amanece a las " + formatClock(limit.window().sunrise()) + ").");
            return warnings;
        }
        if (isDaylightLimitApplied(run)) {
            warnings.add("Tiempo util reducido a " + Math.round(run.usefulAvailableTimeMinutes())
                    + " min para aterrizar antes de las " + formatClock(limit.latestLandingTime())
                    + " (fin del crepusculo civil " + formatClock(limit.window().civilDusk())
                    + " menos " + recommendationTimeService.daylightLandingMarginMinutes() + " min de margen).");
        }
        double bestUsage = recommendations.stream()
                .mapToDouble(recommendation -> recommendation.estimatedTimeMinutes() / Math.max(1.0, run.usefulAvailableTimeMinutes()))
                .max()
                .orElse(1.0);
        boolean shortPreference = run.preference() != null && run.preference().trim().equalsIgnoreCase("short");
        if (!recommendations.isEmpty() && !shortPreference && bestUsage < LOW_BEST_USAGE_WARNING_RATIO) {
            warnings.add("Con el catalogo actual, desde " + run.departureAirport().code()
                    + " ninguna ruta llega a aprovechar bien los " + Math.round(run.usefulAvailableTimeMinutes())
                    + " min de tiempo util: la mas larga usa un " + Math.round(bestUsage * 100.0)
                    + " %. Puedes reducir el tiempo disponible o elegir otro aeropuerto de salida.");
        }
        if (recommendations.size() < MIN_RECOMMENDATIONS) {
            warnings.add("Solo se han encontrado " + recommendations.size() + " rutas que encajen en el tiempo util disponible ("
                    + Math.round(run.usefulAvailableTimeMinutes()) + " min, con una tolerancia del "
                    + recommendationTimeService.overrunTolerancePercent() + " %). Prueba con mas tiempo o con otra hora de salida.");
        }
        return warnings;
    }

    private boolean isDaylightLimitApplied(RecommendationRun run) {
        return run.usefulAvailableTimeMinutes() < run.usefulTimeBeforeDaylightMinutes();
    }

    private DaylightResponse daylightResponse(RecommendationRun run) {
        DaylightLimit limit = run.daylightLimit();
        return new DaylightResponse(
                formatLocal(limit.window().civilDawn()),
                formatLocal(limit.window().sunrise()),
                formatLocal(limit.window().sunset()),
                formatLocal(limit.window().civilDusk()),
                formatLocal(limit.latestLandingTime()),
                recommendationTimeService.daylightLandingMarginMinutes(),
                round(run.usefulTimeBeforeDaylightMinutes()),
                round(run.usefulAvailableTimeMinutes()),
                isDaylightLimitApplied(run),
                limit.departureBeforeDawn()
        );
    }

    private String formatLocal(LocalDateTime value) {
        return value == null ? null : value.format(LOCAL_TIME_FORMAT);
    }

    private String formatClock(LocalDateTime value) {
        return value == null ? "--:--" : value.format(DateTimeFormatter.ofPattern("HH:mm"));
    }

    private List<String> routeWarnings(
            double estimatedTimeMinutes,
            double availableTimeMinutes,
            double estimatedCost,
            WeatherData weatherData
    ) {
        List<String> warnings = new ArrayList<>();

        if (estimatedTimeMinutes > availableTimeMinutes) {
            warnings.add("Esta ruta supera ligeramente el tiempo disponible");
        } else if (estimatedTimeMinutes >= availableTimeMinutes * LOW_TIME_MARGIN_RATIO) {
            warnings.add("Esta ruta deja poco margen de tiempo");
        }

        if (estimatedCost >= HIGH_COST_THRESHOLD_EUR) {
            warnings.add("El coste estimado es alto");
        }

        if (weatherData.isMock()) {
            warnings.add("La meteorologia usada es simulada/mock");
        }

        return warnings;
    }

    private Aircraft resolveAircraft(RecommendationRequest request) {
        return aircraftRepository.findById(request.aircraftId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "aircraftId must match a known aircraft"
                ));
    }

    private Airport resolveDepartureAirport(String departureAirportCode) {
        return airportRepository.findByCode(departureAirportCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "departureAirport must match a known airport"
                ));
    }

    private WeatherService resolveWeatherService(RecommendationRequest request) {
        String requestedProvider = request.requestedWeatherProvider();
        if ("mock".equals(requestedProvider)) {
            return weatherService instanceof MockWeatherService ? weatherService : requestMockWeatherService;
        }

        if ("open-meteo".equals(requestedProvider)) {
            return weatherService instanceof OpenMeteoWeatherService ? weatherService : sharedOpenMeteoWeatherService();
        }

        return weatherService;
    }

    private OpenMeteoWeatherService sharedOpenMeteoWeatherService() {
        OpenMeteoWeatherService service = requestOpenMeteoWeatherService;
        if (service == null) {
            synchronized (this) {
                service = requestOpenMeteoWeatherService;
                if (service == null) {
                    service = new OpenMeteoWeatherService();
                    requestOpenMeteoWeatherService = service;
                }
            }
        }
        return service;
    }

    private double resolveCruiseSpeed(RecommendationRequest request, Aircraft aircraft) {
        if (request.cruiseSpeedKmh() != null) {
            return request.cruiseSpeedKmh();
        }

        return aircraft.cruiseSpeedKmh();
    }

    private double resolveFuelBurn(RecommendationRequest request, Aircraft aircraft) {
        if (request.fuelBurnLitersPerHour() != null) {
            return request.fuelBurnLitersPerHour();
        }

        return aircraft.fuelBurnLitersPerHour();
    }

    private FuelPrice resolveFuelPrice(RecommendationRequest request, Aircraft aircraft, Airport departureAirport) {
        if (request.fuelPricePerLiter() != null) {
            return new FuelPrice(
                    departureAirport.code(),
                    aircraft.fuelType(),
                    request.fuelPricePerLiter(),
                    "EUR",
                    FuelPriceSource.MANUAL,
                    false
            );
        }

        return fuelPriceRepository.findByAirportCodeAndFuelType(departureAirport.code(), aircraft.fuelType())
                .map(this::toFuelPrice)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "departureAirport and aircraft fuelType must have a configured mock fuel price"
                ));
    }

    private FuelPrice toFuelPrice(AirportFuelPrice airportFuelPrice) {
        return new FuelPrice(
                airportFuelPrice.airportCode(),
                airportFuelPrice.fuelType(),
                airportFuelPrice.pricePerLiter(),
                airportFuelPrice.currency(),
                FuelPriceSource.MOCK,
                airportFuelPrice.isMock()
        );
    }

    private String explanation(
            FlightRoute route,
            RecommendationRequest request,
            double usefulFlightTimeMinutes,
            double estimatedTimeMinutes,
            double sightseeingTimeMinutes,
            double estimatedFuelLiters,
            double estimatedCost,
            RouteScore score,
            WeatherData weatherData,
            RouteOrientationAnalysis orientationAnalysis,
            boolean interIslandAllowed
    ) {
        String timeFit = recommendationTimeService.timeFitText(estimatedTimeMinutes, usefulFlightTimeMinutes);
        String scenicFit = score.scenicScore() >= 85.0
                ? "un alto interes visual"
                : "un interes visual correcto";
        String costFit = estimatedCost <= 90.0
                ? "un coste estimado bajo"
                : estimatedCost <= 160.0
                ? "un coste estimado moderado"
                : "un coste estimado alto";
        String preferenceName = preferenceLabel(request.preference());
        String preferenceFit = preferenceName == null
                ? "sirve para cualquier preferencia"
                : routeMatchesPreference(route, request.preference())
                ? "encaja con la preferencia " + preferenceName
                : "no encaja directamente con la preferencia " + preferenceName;
        String weatherProviderText = weatherData.isMock()
                ? "meteorologia simulada/mock"
                : "meteorologia estimada con Open-Meteo";
        String weatherFit = weatherData.weatherScore() >= 75.0
                ? weatherProviderText + " favorable, con viento bajo y baja probabilidad de precipitacion"
                : weatherData.weatherScore() >= 50.0
                ? weatherProviderText + " aceptable"
                : weatherProviderText + " desfavorable por viento, precipitacion, nubosidad o visibilidad";
        String sightseeingFit = sightseeingTimeMinutes > 0.0
                ? ", incluyendo " + minutesText(sightseeingTimeMinutes) + " de observacion escenica local"
                : "";
        String sunFit = " " + orientationAnalysis.favorableReason();
        String routeExperience = !InterIslandPolicy.isInterIslandRoute(route)
                ? ""
                : interIslandAllowed
                ? " Es una travesia entre islas: se propone porque las rutas locales no llegan a aprovechar el tiempo disponible o porque la has pedido."
                : " Es una travesia entre islas, por lo que se prioriza por debajo de rutas locales salvo preferencia explicita.";

        return "Esta ruta " + timeFit + ", tiene " + scenicFit
                + ", " + costFit + ", " + weatherFit + " y " + preferenceFit + ". Se estiman "
                + minutesText(estimatedTimeMinutes) + sightseeingFit + ", "
                + roundOneDecimal(estimatedFuelLiters) + " litros y "
                + roundTwoDecimals(estimatedCost) + " EUR." + sunFit + routeExperience;
    }

    private String weatherProvider(List<RecommendedRouteResponse> recommendations) {
        if (recommendations.stream().anyMatch(recommendation -> !recommendation.weatherIsMock())) {
            return "open-meteo";
        }

        return "mock";
    }

    private static String minutesText(double minutes) {
        long rounded = Math.max(1, Math.round(minutes));
        return rounded + (rounded == 1 ? " minuto" : " minutos");
    }

    /** Nombre legible de la preferencia para los textos; null para "cualquiera". */
    private String preferenceLabel(String preference) {
        if (preference == null || preference.isBlank()) {
            return null;
        }
        return switch (preference.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "any" -> null;
            case "coast" -> "costa";
            case "mountain" -> "montana";
            case "short" -> "corta";
            case "scenic" -> "escenica";
            case "inter-island" -> "entre islas";
            default -> preference.trim();
        };
    }

    private boolean routeMatchesPreference(FlightRoute route, String preference) {
        if (preference == null || preference.isBlank()) {
            return false;
        }

        return route.tags().stream()
                .anyMatch(tag -> tag.equalsIgnoreCase(preference.trim()));
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private double roundOneDecimal(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private double roundTwoDecimals(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record RecommendationRun(
            String preference,
            LocalDateTime plannedDeparture,
            Aircraft aircraft,
            Airport departureAirport,
            FuelPrice fuelPrice,
            double usefulTimeBeforeDaylightMinutes,
            double usefulAvailableTimeMinutes,
            DaylightLimit daylightLimit,
            RouteGenerationResult generationResult,
            List<ScoredRoute> scoredRoutes,
            List<ScoredRoute> usefulTimeViableRoutes,
            List<ScoredRoute> viableScoredRoutes,
            List<RecommendedRouteResponse> viableRecommendations,
            List<ScoredRoute> similarRoutes
    ) {
    }
}
