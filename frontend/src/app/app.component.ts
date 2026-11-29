import { AfterViewInit, Component, OnDestroy, OnInit, isDevMode } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { CurrencyPipe, DecimalPipe, NgFor, NgIf } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Subscription, forkJoin } from 'rxjs';
import * as L from 'leaflet';

import {
  AirportDaylight,
  CatalogAircraft,
  CatalogAirport,
  DaylightInfo,
  OpenMeteoForecastResponse,
  RainViewerFrame,
  RainViewerManifest,
  RecommendationDebugInfo,
  RecommendationRequest,
  RecommendationService,
  RecommendedRoute,
  RouteType,
  Waypoint
} from './recommendation.service';

type AirportLocation = Pick<CatalogAirport, 'code' | 'name' | 'latitude' | 'longitude'>;

interface WeatherTimelinePoint {
  latitude: number;
  longitude: number;
  routeRatio: number;
  temperatureCelsius: number;
  windKmh: number;
  windDirectionDegrees: number;
  cloudCoverPercent: number;
  precipitationProbability: number;
  visibilityKm: number;
}

type WeatherSamplePoint = Omit<
  WeatherTimelinePoint,
  'temperatureCelsius' | 'windKmh' | 'windDirectionDegrees' | 'cloudCoverPercent' | 'precipitationProbability' | 'visibilityKm'
>;

interface WeatherTimelineFrame {
  time: Date;
  elapsedMinutes: number;
  source: 'open-meteo' | 'mock';
  points: WeatherTimelinePoint[];
}

interface WeatherStripCell {
  index: number;
  level: 'good' | 'caution' | 'poor';
  inFlight: boolean;
  title: string;
}

/** Condiciones estimadas en la posicion del avion en el instante elegido de la linea temporal. */
interface AircraftConditions {
  timeLabel: string;
  phase: string;
  windKmh: number;
  windFrom: string;
  cloudCoverPercent: number;
  precipitationProbability: number;
  visibilityKm: number;
  temperatureCelsius: number;
  level: 'good' | 'caution' | 'poor';
  levelLabel: string;
}

interface MapLayerState {
  route: boolean;
  weather: boolean;
  wind: boolean;
  waypoints: boolean;
  sun: boolean;
  aircraft: boolean;
}


/**
 * Hora de salida por defecto: la proxima franja de 15 min si aun queda dia por delante
 * (entre las 07:00 y las 16:00); si no, mañana a las 10:00. Asi el formulario no propone
 * por defecto una salida nocturna sin rutas posibles.
 */
function defaultDepartureDateTimeValue(): string {
  const date = new Date();
  date.setSeconds(0, 0);
  const hour = date.getHours();
  if (hour >= 7 && hour < 16) {
    date.setMinutes(Math.ceil(date.getMinutes() / 15) * 15);
  } else {
    if (hour >= 16) {
      date.setDate(date.getDate() + 1);
    }
    date.setHours(10, 0, 0, 0);
  }
  const offsetMilliseconds = date.getTimezoneOffset() * 60_000;
  return new Date(date.getTime() - offsetMilliseconds).toISOString().slice(0, 16);
}

/** Ultimas elecciones del formulario (sin la hora de salida, que siempre se propone de nuevo). */
const SAVED_FORM_KEY = 'flight-discovery.form.v1';
type SavedForm = Partial<Omit<RecommendationRequest, 'plannedDepartureDateTime'>>;

function loadSavedForm(): SavedForm {
  try {
    const parsed = JSON.parse(localStorage.getItem(SAVED_FORM_KEY) ?? '{}') as Record<string, unknown>;
    const saved: SavedForm = {};
    const text = (key: string) => typeof parsed[key] === 'string' ? parsed[key] as string : undefined;
    const positive = (key: string) => typeof parsed[key] === 'number' && (parsed[key] as number) > 0
      ? parsed[key] as number
      : undefined;
    saved.departureAirport = text('departureAirport');
    saved.aircraftId = text('aircraftId');
    saved.preference = text('preference');
    saved.availableFlightTimeMinutes = positive('availableFlightTimeMinutes');
    saved.cruiseSpeedKmh = positive('cruiseSpeedKmh') ?? null;
    saved.fuelBurnLitersPerHour = positive('fuelBurnLitersPerHour') ?? null;
    saved.fuelPricePerLiter = positive('fuelPricePerLiter') ?? null;
    if (typeof parsed['safetyMarginPercent'] === 'number'
      && parsed['safetyMarginPercent'] >= 0 && parsed['safetyMarginPercent'] <= 100) {
      saved.safetyMarginPercent = parsed['safetyMarginPercent'];
    }
    if (parsed['weatherProvider'] === 'open-meteo' || parsed['weatherProvider'] === 'mock') {
      saved.weatherProvider = parsed['weatherProvider'];
    }
    return Object.fromEntries(Object.entries(saved).filter(([, value]) => value !== undefined)) as SavedForm;
  } catch {
    return {};
  }
}

/** Distancia ortodromica en km (haversine). */
function distanceKm(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const toRad = (degrees: number) => degrees * Math.PI / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 6371 * 2 * Math.asin(Math.sqrt(a));
}

function saveForm(request: RecommendationRequest): void {
  try {
    const { plannedDepartureDateTime: _ignored, ...rest } = request;
    localStorage.setItem(SAVED_FORM_KEY, JSON.stringify(rest));
  } catch {
    // Almacenamiento no disponible (modo privado, cuota): no es imprescindible.
  }
}

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CurrencyPipe, DecimalPipe, FormsModule, NgFor, NgIf],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css'
})
export class AppComponent implements OnInit, AfterViewInit, OnDestroy {
  protected form: RecommendationRequest = {
    departureAirport: 'GCLP',
    availableFlightTimeMinutes: 75,
    aircraftId: 'cessna-172',
    // Vacio (null) = se usa el valor del catalogo del avion / precio del aeropuerto.
    cruiseSpeedKmh: null,
    fuelBurnLitersPerHour: null,
    fuelPricePerLiter: null,
    preference: 'coast',
    safetyMarginPercent: 15,
    plannedDepartureDateTime: defaultDepartureDateTimeValue(),
    weatherProvider: 'open-meteo',
    ...loadSavedForm()
  };

  /** Catalogo cargado desde el backend (GET /api/airports y /api/aircraft). */
  protected airports: CatalogAirport[] = [];
  protected aircraftOptions: CatalogAircraft[] = [];
  protected catalogError = '';
  protected readonly quickDurations = [30, 45, 60, 90, 120];
  protected readonly preferences = [
    { value: 'any', label: 'Cualquiera' },
    { value: 'coast', label: 'Costa' },
    { value: 'mountain', label: 'Montana' },
    { value: 'short', label: 'Corta' },
    { value: 'scenic', label: 'Escenica' },
    { value: 'inter-island', label: 'Entre islas' }
  ];

  protected recommendations: RecommendedRoute[] = [];
  protected debugInfo?: RecommendationDebugInfo;
  protected daylight?: DaylightInfo;
  protected responseWarnings: string[] = [];
  protected readonly showDebugInfo = isDevMode();
  protected selectedRouteIndex = 0;
  protected isLoading = false;
  /** Ya se ha hecho al menos una busqueda (para distinguir "sin buscar" de "sin resultados"). */
  protected hasSearched = false;
  protected errorMessage = '';
  protected fuelType = '';
  protected mapLayers: MapLayerState = {
    route: true,
    weather: false,
    wind: false,
    waypoints: false,
    sun: false,
    aircraft: true
  };
  protected weatherTimelineFrames: WeatherTimelineFrame[] = [];
  protected selectedWeatherFrameIndex = 0;
  protected weatherTimelineLoading = false;
  protected weatherTimelineError = '';
  protected timelinePlaying = false;
  protected mapExpanded = false;
  protected radarStatus = 'Radar real RainViewer disponible solo para frames recientes.';

  private shouldFitMapOnNextRender = true;
  private weatherTimelineKey = '';
  private weatherTimelineSubscription?: Subscription;
  private rainViewerSubscription?: Subscription;
  private rainViewerManifest?: RainViewerManifest;
  private rainViewerLayer?: L.TileLayer;
  private timelineTimer?: number;

  private map?: L.Map;
  private readonly routesLayer = L.layerGroup();
  /** Capas que cambian con la linea temporal (avion, recorrido y meteorologia); se redibujan solas. */
  private readonly dynamicLayer = L.layerGroup();
  /** Franja de colores con la evolucion meteorologica en la posicion del avion. */
  protected weatherStripCells: WeatherStripCell[] = [];
  /** Luz del dia de salida en el aeropuerto elegido, para avisar antes de buscar. */
  protected departureDaylight?: AirportDaylight;
  private daylightKey = '';
  private daylightSubscription?: Subscription;

  constructor(private readonly recommendationService: RecommendationService) {}

  ngOnInit(): void {
    this.loadCatalog();
  }

  /** Carga aeropuertos y aviones del backend y aplica los valores por defecto del avion elegido. */
  private loadCatalog(): void {
    this.catalogError = '';
    forkJoin({
      airports: this.recommendationService.airports(),
      aircraft: this.recommendationService.aircraft()
    }).subscribe({
      next: ({ airports, aircraft }) => {
        this.airports = airports;
        this.aircraftOptions = aircraft;
        if (!airports.some((airport) => airport.code === this.form.departureAirport) && airports.length) {
          this.form.departureAirport = airports[0].code;
        }
        if (!aircraft.some((option) => option.id === this.form.aircraftId) && aircraft.length) {
          // Avion guardado que ya no existe: se vuelve al primero y a sus datos de catalogo.
          this.form.aircraftId = aircraft[0].id;
          this.applyAircraftDefaults();
        }
        if (!this.preferences.some((preference) => preference.value === this.form.preference)) {
          this.form.preference = 'any';
        }
        this.fuelType = this.selectedAircraft()?.fuelType ?? '';
        this.refreshDepartureDaylight();
        this.renderMap();
      },
      error: () => {
        this.catalogError = 'No se ha podido cargar el catalogo de aeropuertos y aviones. Comprueba que el backend esta en marcha y recarga la pagina.';
      }
    });
  }

  ngAfterViewInit(): void {
    this.map = L.map('route-map', {
      zoomControl: true
    }).setView([27.95, -15.55], 8);

    // Mapa base topografico de Esri: muestra el relieve (util para vuelo visual) con menos ruido
    // que el estandar de OSM. No requiere clave; revisar sus condiciones antes de un uso comercial.
    L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}', {
      attribution: 'Tiles &copy; Esri &mdash; Esri, HERE, Garmin, USGS, &copy; OpenStreetMap contributors',
      maxZoom: 18
    }).addTo(this.map);

    this.routesLayer.addTo(this.map);
    this.dynamicLayer.addTo(this.map);
    this.renderMap();
  }

  ngOnDestroy(): void {
    this.stopTimelinePlayback();
    this.weatherTimelineSubscription?.unsubscribe();
    this.rainViewerSubscription?.unsubscribe();
    this.daylightSubscription?.unsubscribe();
    this.removeRainViewerLayer();
    this.map?.remove();
  }

  protected recommendRoutes(): void {
    this.isLoading = true;
    this.hasSearched = true;
    this.errorMessage = '';
    this.recommendations = [];
    this.debugInfo = undefined;
    this.daylight = undefined;
    this.responseWarnings = [];
    this.selectedRouteIndex = 0;
    this.shouldFitMapOnNextRender = true;
    this.resetWeatherTimeline();
    this.renderMap();

    const request = this.recommendationRequest();
    saveForm(request);
    this.recommendationService.recommend(request).subscribe({
      next: (response) => {
        this.recommendations = response.recommendations;
        this.debugInfo = response.debugInfo;
        this.daylight = response.daylight;
        this.responseWarnings = response.warnings ?? [];
        this.selectedRouteIndex = 0;
        this.shouldFitMapOnNextRender = true;
        this.resetWeatherTimeline();
        this.isLoading = false;
        this.renderMap();
      },
      error: (error: HttpErrorResponse) => {
        this.errorMessage = this.resolveErrorMessage(error);
        this.debugInfo = undefined;
        this.resetWeatherTimeline();
        this.isLoading = false;
        this.renderMap();
      }
    });
  }

  /** Hora HH:mm de una fecha local yyyy-MM-ddTHH:mm. */
  protected clockTime(localDateTime?: string): string {
    return localDateTime?.split('T')[1]?.slice(0, 5) ?? '--:--';
  }

  protected selectRoute(index: number): void {
    this.selectedRouteIndex = index;
    this.shouldFitMapOnNextRender = true;
    this.resetWeatherTimeline();
    this.renderMap();
  }

  protected onMapLayerChanged(): void {
    this.renderMap();
  }

  protected toggleMapExpanded(): void {
    this.mapExpanded = !this.mapExpanded;
    this.shouldFitMapOnNextRender = true;
    setTimeout(() => {
      this.map?.invalidateSize();
      this.renderMap();
    }, 0);
  }

  protected selectedWeatherFrame(): WeatherTimelineFrame | undefined {
    return this.weatherTimelineFrames[this.selectedWeatherFrameIndex];
  }

  protected weatherTimelineLabel(): string {
    const frame = this.selectedWeatherFrame();
    if (!frame) {
      return 'Sin datos temporales';
    }

    const prefix = frame.elapsedMinutes < 0 ? '' : '+';
    const clock = frame.time.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    return `${clock} (${prefix}${Math.round(frame.elapsedMinutes)} min)`;
  }

  protected weatherTimelineSourceLabel(): string {
    const frame = this.selectedWeatherFrame();
    if (!frame) {
      return 'La visualizacion se carga al seleccionar una ruta.';
    }

    if (frame.source === 'mock') {
      return 'Visualizacion simulada desde weather mock; no es radar ni satelite.';
    }

    return 'Forecast Open-Meteo horario interpolado espacial y temporalmente; no es imagen Meteosat/radar.';
  }

  protected onWeatherFrameChanged(value: string | number): void {
    this.selectedWeatherFrameIndex = Number(value);
    this.renderDynamicLayers();
  }

  protected trackStripCell(_: number, cell: WeatherStripCell): number {
    return cell.index;
  }

  protected toggleTimelinePlayback(): void {
    if (this.timelinePlaying) {
      this.stopTimelinePlayback();
      return;
    }

    if (this.weatherTimelineFrames.length <= 1) {
      return;
    }

    if ((this.selectedWeatherFrame()?.elapsedMinutes ?? 0) < 0) {
      this.selectedWeatherFrameIndex = this.firstDepartureFrameIndex();
    }

    this.timelinePlaying = true;
    this.timelineTimer = window.setInterval(() => {
      this.selectedWeatherFrameIndex = (this.selectedWeatherFrameIndex + 1) % this.weatherTimelineFrames.length;
      if ((this.selectedWeatherFrame()?.elapsedMinutes ?? 0) < 0) {
        this.selectedWeatherFrameIndex = this.firstDepartureFrameIndex();
      }
      this.renderDynamicLayers();
    }, 400);
  }

  protected selectedRoute(): RecommendedRoute | undefined {
    return this.recommendations[this.selectedRouteIndex];
  }

  protected selectedAircraft(): CatalogAircraft | undefined {
    return this.aircraftOptions.find((option) => option.id === this.form.aircraftId);
  }

  protected routeTypeLabel(routeType?: RouteType): string {
    switch (routeType) {
      case 'PREDEFINED':
        return 'Manual';
      case 'GENERATED_ONE_WAYPOINT':
        return 'Escenica simple';
      case 'GENERATED_TWO_WAYPOINTS':
        return 'Escenica corta';
      case 'GENERATED_THREE_OR_MORE_WAYPOINTS':
        return 'Escenica con referencias';
      default:
        return 'Manual';
    }
  }

  protected durationCategoryLabel(category?: string): string {
    switch (category) {
      case 'TOO_SHORT':
        return 'Muy corta';
      case 'SHORT':
        return 'Corta';
      case 'GOOD_FIT':
        return 'Duracion ideal';
      case 'LONG':
        return 'Larga';
      case 'SLIGHTLY_OVER_TIME':
        return 'Algo justa de tiempo';
      case 'TOO_LONG':
        return 'Demasiado larga';
      default:
        return category ?? '';
    }
  }

  protected fuelPriceSourceLabel(source?: 'MANUAL' | 'MOCK'): string {
    return source === 'MANUAL' ? 'Manual' : 'Catalogo del aeropuerto';
  }

  protected weatherProviderLabel(route: RecommendedRoute): string {
    return route.weatherIsMock ? 'mock' : (route.weatherProvider ?? 'open-meteo');
  }

  protected aviationWeatherAgeText(ageMinutes?: number): string {
    if (ageMinutes === undefined || ageMinutes === null) {
      return 'edad no disponible';
    }

    if (ageMinutes < 60) {
      return `${ageMinutes} min`;
    }

    return `${Math.floor(ageMinutes / 60)} h ${ageMinutes % 60} min`;
  }

  protected aviationWindText(windDirectionDegrees?: number | string, windSpeedKt?: number, windGustKt?: number): string {
    if (windSpeedKt === undefined || windSpeedKt === null) {
      return 'sin viento decodificado';
    }

    const direction = windDirectionDegrees === undefined || windDirectionDegrees === null ? 'VRB' : windDirectionDegrees;
    const gust = windGustKt === undefined || windGustKt === null ? '' : ` G${windGustKt}`;

    return `${direction}/${windSpeedKt}${gust} kt`;
  }

  protected cloudLayersText(clouds?: { cover?: string; baseFeet?: number; type?: string }[]): string {
    if (!clouds?.length) {
      return 'Sin capas';
    }

    return clouds
      .map((cloud) => [cloud.cover, cloud.baseFeet ? `${cloud.baseFeet} ft` : undefined, cloud.type].filter(Boolean).join(' '))
      .join(', ');
  }

  protected sideLabel(side?: string): string {
    switch (side) {
      case 'LEFT':
        return 'izquierda';
      case 'RIGHT':
        return 'derecha';
      case 'BEHIND':
        return 'detras';
      case 'FRONT':
        return 'frente';
      case 'LOW_LIGHT':
        return 'luz baja';
      default:
        return 'sin determinar';
    }
  }

  protected frontalSunLegsText(route: RecommendedRoute): string {
    return route.frontalSunLegs?.length
      ? route.frontalSunLegs.join(', ')
      : 'Sin tramos frontales relevantes';
  }

  protected usefulFlightTimeMinutes(): number {
    const availableAfterReserveMinutes = Math.max(
      0,
      this.form.availableFlightTimeMinutes - (this.selectedAircraft()?.recommendedReserveMinutes ?? 0)
    );

    return availableAfterReserveMinutes * (100 - this.form.safetyMarginPercent) / 100;
  }

  protected routeUsefulTimeUsagePercent(route: RecommendedRoute): number {
    const usefulTimeMinutes = this.usefulFlightTimeMinutes();

    if (usefulTimeMinutes <= 0) {
      return 0;
    }

    return route.estimatedTimeMinutes / usefulTimeMinutes * 100;
  }

  protected routeTimeUsageText(route: RecommendedRoute): string {
    const usagePercent = Math.round(this.routeUsefulTimeUsagePercent(route));
    const sightseeingMinutes = route.sightseeingTimeMinutes ?? 0;
    const sightseeingText = sightseeingMinutes > 0
      ? ` Incluye ${Math.round(sightseeingMinutes)} min de observacion escenica local.`
      : '';

    if (usagePercent < 50) {
      return `Ruta corta: usa el ${usagePercent}% de tu tiempo util disponible.${sightseeingText}`;
    }

    return `Esta ruta usa el ${usagePercent}% de tu tiempo util disponible.${sightseeingText}`;
  }

  protected isTooShortByUsefulTime(route: RecommendedRoute): boolean {
    return this.routeUsefulTimeUsagePercent(route) < 50;
  }

  /** Al elegir avion se vuelve a los datos del catalogo: nada que escribir a mano. */
  protected applyAircraftDefaults(): void {
    const aircraft = this.selectedAircraft();
    if (!aircraft) {
      return;
    }
    this.form.cruiseSpeedKmh = null;
    this.form.fuelBurnLitersPerHour = null;
    this.form.fuelPricePerLiter = null;
    this.fuelType = aircraft.fuelType;
  }

  protected onDepartureAirportChanged(): void {
    this.refreshDepartureDaylight();
    this.renderMap();
  }

  protected readonly geolocationAvailable = typeof navigator !== 'undefined' && 'geolocation' in navigator;
  protected locatingAirport = false;
  protected nearestAirportMessage = '';

  /** Elige el aeropuerto del catalogo mas cercano a la ubicacion del navegador. */
  protected useNearestAirport(): void {
    if (!this.geolocationAvailable || !this.airports.length) {
      return;
    }
    this.locatingAirport = true;
    this.nearestAirportMessage = '';
    navigator.geolocation.getCurrentPosition(
      (position) => {
        this.locatingAirport = false;
        const { latitude, longitude } = position.coords;
        const nearest = this.airports
          .map((airport) => ({ airport, km: distanceKm(latitude, longitude, airport.latitude, airport.longitude) }))
          .sort((a, b) => a.km - b.km)[0];
        this.form.departureAirport = nearest.airport.code;
        this.nearestAirportMessage = `${nearest.airport.name}, a ${Math.round(nearest.km)} km de ti.`;
        this.onDepartureAirportChanged();
      },
      () => {
        this.locatingAirport = false;
        this.nearestAirportMessage = 'No se pudo obtener tu ubicacion; elige el aeropuerto en la lista.';
      },
      { enableHighAccuracy: false, timeout: 10_000, maximumAge: 600_000 }
    );
  }

  /** Pide la luz del dia de salida solo cuando cambian aeropuerto o fecha (no la hora). */
  protected refreshDepartureDaylight(): void {
    const airport = this.form.departureAirport;
    const date = this.form.plannedDepartureDateTime?.slice(0, 10);
    if (!airport || !date || date.length !== 10) {
      return;
    }
    const key = `${airport}|${date}`;
    if (key === this.daylightKey) {
      return;
    }
    this.daylightKey = key;
    this.daylightSubscription?.unsubscribe();
    this.daylightSubscription = this.recommendationService.daylight(airport, date).subscribe({
      next: (daylight) => this.departureDaylight = daylight,
      error: () => {
        this.departureDaylight = undefined;
        this.daylightKey = '';
      }
    });
  }

  /** Minutos de vuelo con luz desde la hora de salida elegida (null si no se sabe). */
  protected minutesOfDaylightLeft(): number | null {
    const latest = this.departureDaylight?.latestLandingTime;
    const departure = this.form.plannedDepartureDateTime;
    if (!latest || !departure || this.departureDaylight?.date !== departure.slice(0, 10)) {
      return null;
    }
    return Math.round((new Date(latest).getTime() - new Date(departure).getTime()) / 60_000);
  }

  protected departsBeforeDawn(): boolean {
    const dawn = this.departureDaylight?.civilDawn;
    const departure = this.form.plannedDepartureDateTime;
    return !!dawn && !!departure && new Date(departure).getTime() < new Date(dawn).getTime();
  }

  protected daylightHint(): string {
    const daylight = this.departureDaylight;
    const minutesLeft = this.minutesOfDaylightLeft();
    if (!daylight || minutesLeft === null) {
      return '';
    }
    const sun = `Amanece ${this.clockTime(daylight.sunrise)}, se pone ${this.clockTime(daylight.sunset)}; aterrizaje antes de ${this.clockTime(daylight.latestLandingTime)}.`;
    if (this.departsBeforeDawn()) {
      return `${sun} Tu salida es antes del amanecer civil (${this.clockTime(daylight.civilDawn)}).`;
    }
    if (minutesLeft <= 0) {
      return `${sun} A esa hora ya no queda luz para volar.`;
    }
    const cut = minutesLeft < this.form.availableFlightTimeMinutes
      ? ` Tu tiempo disponible se recortara por la luz.`
      : '';
    return `${sun} Quedan ${this.durationText(minutesLeft)} de luz desde tu salida.${cut}`;
  }

  protected daylightProblem(): boolean {
    const minutesLeft = this.minutesOfDaylightLeft();
    return this.departsBeforeDawn() || (minutesLeft !== null && minutesLeft < 30);
  }

  /** Propone salir manana a las 10:00 cuando la hora elegida no deja luz suficiente. */
  protected departTomorrowMorning(): void {
    const base = this.form.plannedDepartureDateTime ? new Date(this.form.plannedDepartureDateTime) : new Date();
    if (!this.departsBeforeDawn()) {
      base.setDate(base.getDate() + 1);
    }
    base.setHours(10, 0, 0, 0);
    this.setDeparture(base);
  }

  /** Atajos de salida: ahora (redondeado al siguiente cuarto de hora), en 1 h o manana a las 10:00. */
  protected departAt(option: 'now' | 'in-1h' | 'tomorrow'): void {
    const date = new Date();
    if (option === 'tomorrow') {
      date.setDate(date.getDate() + 1);
      date.setHours(10, 0, 0, 0);
    } else {
      if (option === 'in-1h') {
        date.setHours(date.getHours() + 1);
      }
      date.setMinutes(Math.ceil(date.getMinutes() / 15) * 15, 0, 0);
    }
    this.setDeparture(date);
  }

  private setDeparture(date: Date): void {
    const offset = date.getTimezoneOffset() * 60_000;
    this.form.plannedDepartureDateTime = new Date(date.getTime() - offset).toISOString().slice(0, 16);
    this.refreshDepartureDaylight();
  }

  private durationText(minutes: number): string {
    const hours = Math.floor(minutes / 60);
    const rest = minutes % 60;
    return hours ? `${hours} h ${String(rest).padStart(2, '0')} min` : `${rest} min`;
  }

  protected effectiveCruiseSpeed(): number {
    return this.numberOrNull(this.form.cruiseSpeedKmh) ?? this.selectedAircraft()?.cruiseSpeedKmh ?? 0;
  }

  protected effectiveFuelBurn(): number {
    return this.numberOrNull(this.form.fuelBurnLitersPerHour) ?? this.selectedAircraft()?.fuelBurnLitersPerHour ?? 0;
  }

  /** Algun dato del avion o el precio se ha escrito a mano en "Ajustes avanzados". */
  protected aircraftDataAdjusted(): boolean {
    return this.numberOrNull(this.form.cruiseSpeedKmh) !== null
      || this.numberOrNull(this.form.fuelBurnLitersPerHour) !== null
      || this.numberOrNull(this.form.fuelPricePerLiter) !== null;
  }

  protected fuelPriceSummary(): string {
    const manualPrice = this.numberOrNull(this.form.fuelPricePerLiter);
    if (manualPrice !== null) {
      return `${manualPrice.toFixed(2)} EUR/L (manual)`;
    }
    const airportPrice = this.airportFuelPriceForSelection();
    return airportPrice === null ? 'Estimado' : `${airportPrice.toFixed(2)} EUR/L`;
  }

  protected durationLabel(minutes: number): string {
    if (minutes < 60) {
      return `${minutes} min`;
    }
    const hours = Math.floor(minutes / 60);
    const rest = minutes % 60;
    return rest ? `${hours} h ${rest}` : `${hours} h`;
  }

  /** "AVGAS_100LL" -> "AVGAS 100LL": cabe en las tarjetas y se lee mejor. */
  fuelTypeLabel(fuelType: string | null | undefined): string {
    return (fuelType ?? '').replace(/_/g, ' ');
  }

  /** Precio conocido del combustible del avion elegido en el aeropuerto de salida, o null. */
  protected airportFuelPriceForSelection(): number | null {
    const fuelType = this.selectedAircraft()?.fuelType;
    if (!fuelType) {
      return null;
    }
    return this.selectedDepartureAirport()?.fuelPrices
      .find((price) => price.fuelType === fuelType)?.pricePerLiter ?? null;
  }

  private selectedDepartureAirport(): CatalogAirport | undefined {
    const code = this.form.departureAirport.trim().toUpperCase();
    return this.airports.find((airport) => airport.code === code);
  }

  /** Un campo numerico vaciado llega como null o ''; ambos significan "automatico". */
  private numberOrNull(value: number | null | string | undefined): number | null {
    return value === null || value === undefined || value === '' ? null : Number(value);
  }

  private recommendationRequest(): RecommendationRequest {
    return {
      ...this.form,
      cruiseSpeedKmh: this.numberOrNull(this.form.cruiseSpeedKmh),
      fuelBurnLitersPerHour: this.numberOrNull(this.form.fuelBurnLitersPerHour),
      fuelPricePerLiter: this.numberOrNull(this.form.fuelPricePerLiter)
    };
  }

  private renderMap(): void {
    if (!this.map) {
      return;
    }

    this.routesLayer.clearLayers();
    this.removeRainViewerLayer();

    const departureAirport = this.departureAirport();

    if (!departureAirport) {
      setTimeout(() => this.map?.invalidateSize(), 0);
      return;
    }

    this.addAirportMarker(departureAirport);

    if (this.mapLayers.route) {
      this.recommendations.forEach((route, index) => {
        if (index !== this.selectedRouteIndex) {
          this.addAlternativeRoute(route, index, this.simplifiedRoutePoints(route, departureAirport));
        }
      });
    }

    const selectedRoute = this.selectedRoute();
    if (selectedRoute) {
      this.ensureWeatherTimeline(selectedRoute, departureAirport);
      if (this.mapLayers.route) {
        this.addSightseeingManeuvers(selectedRoute);
        this.addSelectedRoutePath(selectedRoute, departureAirport);
        this.addWaypointMarkers(selectedRoute, this.mapLayers.waypoints);
      }
      if (this.mapLayers.sun) {
        this.addSunDirection(selectedRoute, departureAirport);
      }
      if (this.mapLayers.route) {
        this.addFlightDirectionMarkers(selectedRoute, departureAirport);
      }
    }

    this.renderDynamicLayers();

    const selectedBounds = selectedRoute
      ? this.routeBounds(this.routePoints(selectedRoute, departureAirport))
      : L.latLngBounds([[departureAirport.latitude, departureAirport.longitude]]);

    if (selectedBounds.isValid() && this.shouldFitMapOnNextRender) {
      // Sin animacion: el invalidateSize diferido de abajo, si cae en mitad de la animacion de zoom,
      // la deja a medias y Leaflet se queda mostrando la tesela del zoom anterior ampliada y borrosa.
      this.map.invalidateSize(false);
      this.map.fitBounds(selectedBounds, {
        padding: [48, 48],
        maxZoom: 11,
        animate: false
      });
      this.shouldFitMapOnNextRender = false;
    }

    setTimeout(() => this.map?.invalidateSize(), 0);
  }

  /** Redibuja solo lo que depende del instante de la linea temporal. */
  private renderDynamicLayers(): void {
    this.dynamicLayer.clearLayers();
    this.removeRainViewerLayer();
    const departureAirport = this.departureAirport();
    const route = this.selectedRoute();
    if (!this.map || !departureAirport || !route) {
      return;
    }
    if (this.mapLayers.weather) {
      this.addWeatherOverlay(route, departureAirport);
    }
    if (this.mapLayers.aircraft) {
      this.addAnimatedAircraftMarker(route, departureAirport);
    }
  }

  private departureAirport(): AirportLocation | undefined {
    return this.selectedDepartureAirport();
  }

  private routePoints(route: RecommendedRoute, departureAirport: AirportLocation): L.LatLngExpression[] {
    if (route.flightPath?.length) {
      return route.flightPath.map((point) => [point.latitude, point.longitude] as L.LatLngExpression);
    }

    const departurePoint: L.LatLngExpression = [departureAirport.latitude, departureAirport.longitude];
    const points: L.LatLngExpression[] = [
      departurePoint,
      ...route.waypoints.map((waypoint: Waypoint) => [waypoint.latitude, waypoint.longitude] as L.LatLngExpression)
    ];

    if (route.waypoints.length > 0) {
      points.push(departurePoint);
    }

    return points;
  }

  private routeBounds(points: L.LatLngExpression[]): L.LatLngBounds {
    const bounds = L.latLngBounds([]);
    points.forEach((point) => bounds.extend(point));

    return bounds;
  }

  /** Aeropuerto, waypoints y regreso, sin las orbitas de observacion (para dibujar alternativas sin ruido). */
  private simplifiedRoutePoints(route: RecommendedRoute, departureAirport: AirportLocation): L.LatLngExpression[] {
    const departurePoint: L.LatLngExpression = [departureAirport.latitude, departureAirport.longitude];
    return [
      departurePoint,
      ...route.waypoints.map((waypoint) => [waypoint.latitude, waypoint.longitude] as L.LatLngExpression),
      departurePoint
    ];
  }

  /** Ruta alternativa: linea gris discontinua; al pulsarla se selecciona. */
  private addAlternativeRoute(route: RecommendedRoute, index: number, points: L.LatLngExpression[]): void {
    if (points.length <= 1) {
      return;
    }

    L.polyline(points, {
      color: '#475569',
      weight: 2.5,
      opacity: 0.4,
      dashArray: '5 7',
      lineCap: 'round',
      lineJoin: 'round'
    })
      .bindTooltip(`${index + 1}. ${route.name}<br><small>Pulsa para verla</small>`, { sticky: true })
      .on('click', () => this.selectRoute(index))
      .addTo(this.routesLayer);
  }

  /** Ruta seleccionada: halo blanco y linea azul continua (incluye las zonas de observacion). */
  private addSelectedRoutePath(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const points = this.routePoints(route, departureAirport);
    if (points.length <= 1) {
      return;
    }

    L.polyline(points, {
      color: '#ffffff',
      weight: 9,
      opacity: 0.9,
      lineCap: 'round',
      lineJoin: 'round',
      interactive: false
    }).addTo(this.routesLayer);
    L.polyline(points, {
      color: '#1d4ed8',
      weight: 4,
      opacity: 0.95,
      lineCap: 'round',
      lineJoin: 'round'
    })
      .bindTooltip(route.name, { sticky: true })
      .addTo(this.routesLayer);
  }

  private addWeatherOverlay(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const frame = this.selectedWeatherFrame();
    if (frame?.points.length) {
      this.addTemporalWeatherOverlay(route, frame);
      this.addRainViewerRadarLayer(frame);
      return;
    }

    const routePoints = this.routePoints(route, departureAirport);
    const midpoint = this.pointAtRouteRatio(routePoints, 0.5);
    if (!midpoint) {
      return;
    }

    const precipitation = route.routeWeatherSummary?.maxPrecipitationProbability ?? route.precipitationProbability ?? 0;
    const cloudCover = route.routeWeatherSummary?.averageCloudCoverPercent ?? route.cloudCoverPercent ?? 0;
    const wind = route.routeWeatherSummary?.averageWindKmh ?? route.windKmh ?? 0;
    const visibility = route.routeWeatherSummary?.minVisibilityKm ?? route.visibilityKm ?? 0;
    const weatherScore = route.routeWeatherSummary?.weatherScore ?? route.weatherScore ?? 0;
    const color = this.weatherOverlayColor(weatherScore, precipitation, cloudCover, wind, visibility);
    const popupText = this.weatherPopupText(route, wind, precipitation, cloudCover, visibility, weatherScore);

    L.circle(midpoint, {
      radius: this.weatherOverlayRadiusMeters(weatherScore, precipitation, cloudCover, wind, visibility),
      color,
      weight: 2,
      opacity: 0.8,
      fillColor: color,
      fillOpacity: 0.16
    })
      .bindPopup(popupText)
      .addTo(this.dynamicLayer);

    L.marker(midpoint, {
      icon: this.weatherVisualIcon(route, wind, precipitation, cloudCover, visibility, weatherScore),
      zIndexOffset: 600
    })
      .bindTooltip(popupText, { direction: 'top', offset: [0, -14] })
      .addTo(this.dynamicLayer);

    [0.22, 0.78].forEach((ratio) => {
      const point = this.pointAtRouteRatio(routePoints, ratio);
      if (!point) {
        return;
      }

      L.circleMarker(point, {
        radius: 8,
        color,
        weight: 2,
        opacity: 0.9,
        fillColor: color,
        fillOpacity: 0.55
      })
        .bindPopup(popupText)
        .addTo(this.dynamicLayer);
    });
  }

  private weatherVisualIcon(
    route: RecommendedRoute,
    windKmh: number,
    precipitationProbability: number,
    cloudCoverPercent: number,
    visibilityKm: number,
    weatherScore: number
  ): L.DivIcon {
    const level = this.weatherLevel(weatherScore);
    const label = this.weatherPopupText(route, windKmh, precipitationProbability, cloudCoverPercent, visibilityKm, weatherScore)
      .replace(/<br>/g, '. ');
    return L.divIcon({
      className: `wx-chip wx-${level}`,
      html: `<span role="img" aria-label="${label}">${this.weatherGlyph(cloudCoverPercent, precipitationProbability)}</span>`,
      iconSize: [30, 30],
      iconAnchor: [15, 15]
    });
  }

  /** Simbolo sencillo segun lluvia y nubosidad: sol, sol con nubes, nubes o lluvia. */
  private weatherGlyph(cloudCoverPercent: number, precipitationProbability: number): string {
    const sun = '<circle cx="9" cy="9" r="4" fill="#facc15"/>';
    const cloud = '<path d="M7 18h10a3.5 3.5 0 0 0 0-7 5 5 0 0 0-9.6 1.2A3 3 0 0 0 7 18z" fill="#ffffff" stroke="#64748b" stroke-width="1.2"/>';
    const rain = '<path d="M9 20l-1 2.5M13 20l-1 2.5M17 20l-1 2.5" stroke="#2563eb" stroke-width="1.6" stroke-linecap="round"/>';
    let content: string;
    if (precipitationProbability >= 40) {
      content = cloud + rain;
    } else if (cloudCoverPercent >= 60) {
      content = cloud;
    } else if (cloudCoverPercent >= 25) {
      content = sun + cloud;
    } else {
      content = '<circle cx="12" cy="12" r="5" fill="#facc15"/>'
        + '<path d="M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6l1.4 1.4M17 17l1.4 1.4M5.6 18.4L7 17M17 7l1.4-1.4" stroke="#f59e0b" stroke-width="1.6" stroke-linecap="round"/>';
    }
    return `<svg viewBox="0 0 24 24" aria-hidden="true">${content}</svg>`;
  }

  private weatherOverlayColor(
    weatherScore: number,
    precipitationProbability: number,
    cloudCoverPercent: number,
    windKmh: number,
    visibilityKm: number
  ): string {
    if (weatherScore < 50 || precipitationProbability >= 50 || windKmh >= 35 || visibilityKm < 10) {
      return '#b42318';
    }

    if (weatherScore < 75 || cloudCoverPercent >= 70 || precipitationProbability >= 25 || windKmh >= 25) {
      return '#d9480f';
    }

    return '#0f766e';
  }

  private weatherOverlayRadiusMeters(
    weatherScore: number,
    precipitationProbability: number,
    cloudCoverPercent: number,
    windKmh: number,
    visibilityKm: number
  ): number {
    const risk = Math.max(
      0,
      100 - weatherScore,
      precipitationProbability,
      cloudCoverPercent - 40,
      windKmh * 1.6,
      (20 - visibilityKm) * 4
    );

    return 4500 + Math.min(8500, risk * 90);
  }

  private weatherPopupText(
    route: RecommendedRoute,
    windKmh: number,
    precipitationProbability: number,
    cloudCoverPercent: number,
    visibilityKm: number,
    weatherScore: number
  ): string {
    return `Meteo ruta: ${Math.round(weatherScore)}/100<br>`
      + `Viento medio: ${Math.round(windKmh)} km/h<br>`
      + `Lluvia max.: ${Math.round(precipitationProbability)}%<br>`
      + `Nubes: ${Math.round(cloudCoverPercent)}%<br>`
      + `Visibilidad min.: ${Math.round(visibilityKm)} km<br>`
      + `Proveedor: ${this.weatherProviderLabel(route)}`;
  }

  private addSunDirection(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const sunAzimuth = route.sunAzimuthDegrees ?? 0;
    if (sunAzimuth <= 0) {
      return;
    }

    const start: L.LatLngExpression = [departureAirport.latitude, departureAirport.longitude];
    const lengthKm = 22;
    const radians = sunAzimuth * Math.PI / 180;
    const latitudeOffset = Math.cos(radians) * lengthKm / 111.32;
    const longitudeScale = 111.32 * Math.cos(departureAirport.latitude * Math.PI / 180);
    const longitudeOffset = longitudeScale === 0 ? 0 : Math.sin(radians) * lengthKm / longitudeScale;
    const end: L.LatLngExpression = [
      departureAirport.latitude + latitudeOffset,
      departureAirport.longitude + longitudeOffset
    ];

    L.polyline([start, end], {
      color: '#f59e0b',
      weight: 4,
      opacity: 0.8,
      dashArray: '3 8'
    })
      .bindPopup(`Direccion aproximada del sol: ${Math.round(sunAzimuth)} grados`)
      .addTo(this.routesLayer);

    L.marker(end, {
      icon: L.divIcon({
        className: 'sun-direction-marker',
        html: '<span>Sol</span>',
        iconSize: [46, 24],
        iconAnchor: [23, 12]
      })
    })
      .bindPopup(`Direccion aproximada del sol: ${Math.round(sunAzimuth)} grados`)
      .addTo(this.routesLayer);
  }

  private addFlightDirectionMarkers(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const legs = this.selectedRouteNormalLegs(route, departureAirport);
    legs.forEach((leg, index) => {
      const midpoint = this.midpoint(leg[0], leg[1]);
      const bearing = route.legOrientations?.[index]?.aircraftBearingDegrees ?? this.bearing(leg[0], leg[1]);
      const legInfo = route.legOrientations?.[index];
      const popup = legInfo
        ? `${legInfo.fromName} -> ${legInfo.toName}<br>Rumbo ${Math.round(legInfo.aircraftBearingDegrees)} grados<br>Sol ${this.sideLabel(legInfo.sunPosition)}`
        : `Direccion de vuelo ${Math.round(bearing)} grados`;

      L.marker(midpoint, {
        icon: L.divIcon({
          className: 'route-arrow',
          html: `<svg viewBox="0 0 16 16" style="transform: rotate(${bearing}deg)" aria-hidden="true">`
            + '<path d="M8 2 L13 12 L8 9.5 L3 12 Z" /></svg>',
          iconSize: [18, 18],
          iconAnchor: [9, 9]
        }),
        zIndexOffset: 500
      })
        .bindTooltip(popup)
        .addTo(this.routesLayer);
    });
  }

  private addTemporalWeatherOverlay(route: RecommendedRoute, frame: WeatherTimelineFrame): void {
    frame.points.forEach((point) => {
      const weatherScore = this.estimatedWeatherScore(point);
      const color = this.weatherOverlayColor(
        weatherScore,
        point.precipitationProbability,
        point.cloudCoverPercent,
        point.windKmh,
        point.visibilityKm
      );
      const radius = 1800
        + Math.min(4200, point.cloudCoverPercent * 18 + point.precipitationProbability * 34 + point.windKmh * 36);
      const popupText = this.weatherTimelinePopupText(route, frame, point);

      L.circle([point.latitude, point.longitude], {
        radius,
        color,
        weight: 1,
        opacity: 0.42,
        fillColor: color,
        fillOpacity: 0.035 + Math.min(0.10, point.cloudCoverPercent / 900)
      })
        .bindPopup(popupText)
        .addTo(this.dynamicLayer);

      L.marker([point.latitude, point.longitude], {
        icon: this.weatherVisualIcon(
          route,
          point.windKmh,
          point.precipitationProbability,
          point.cloudCoverPercent,
          point.visibilityKm,
          weatherScore
        ),
        zIndexOffset: 610
      })
        .bindTooltip(popupText, { direction: 'top', offset: [0, -14] })
        .addTo(this.dynamicLayer);

      if (this.mapLayers.wind) {
        this.addWindMarker(point, popupText);
      }
    });
  }

  private addWindMarker(point: WeatherTimelinePoint, popupText: string): void {
    L.marker([point.latitude, point.longitude], {
      icon: L.divIcon({
        className: 'wind-vector-marker',
        html: `<span style="transform: rotate(${(point.windDirectionDegrees + 180) % 360}deg)">&uarr;</span><strong>${Math.round(point.windKmh)}</strong>`,
        iconSize: [46, 42],
        iconAnchor: [23, 21]
      }),
      zIndexOffset: 620
    })
      .bindPopup(`${popupText}<br>Flecha: direccion aproximada hacia donde sopla el viento.`)
      .addTo(this.dynamicLayer);
  }

  private addRainViewerRadarLayer(frame: WeatherTimelineFrame): void {
    if (!this.map || frame.source !== 'open-meteo') {
      return;
    }

    if (!this.rainViewerManifest) {
      this.loadRainViewerManifest();
      return;
    }

    const radarFrame = this.closestRainViewerFrame(frame.time);
    if (!radarFrame) {
      this.radarStatus = 'Sin radar RainViewer para esta hora; se muestra visualizacion Open-Meteo interpolada.';
      return;
    }

    const url = `${this.rainViewerManifest.host}${radarFrame.path}/256/{z}/{x}/{y}/2/1_1.png`;
    this.rainViewerLayer = L.tileLayer(url, {
      opacity: 0.38,
      attribution: 'Weather radar data by RainViewer',
      maxNativeZoom: 7,
      zIndex: 350
    }).addTo(this.map);
    this.radarStatus = 'Capa de precipitacion radar real RainViewer para frame reciente; resto de variables son forecast Open-Meteo.';
  }

  private loadRainViewerManifest(): void {
    if (this.rainViewerSubscription) {
      return;
    }

    this.rainViewerSubscription = this.recommendationService.rainViewerManifest().subscribe({
      next: (manifest) => {
        this.rainViewerManifest = manifest;
        this.rainViewerSubscription = undefined;
        this.renderMap();
      },
      error: () => {
        this.rainViewerSubscription = undefined;
        this.radarStatus = 'No se pudo cargar RainViewer; se mantiene la visualizacion Open-Meteo interpolada.';
      }
    });
  }

  private closestRainViewerFrame(time: Date): RainViewerFrame | null {
    const frames = [
      ...(this.rainViewerManifest?.radar?.past ?? []),
      ...(this.rainViewerManifest?.radar?.nowcast ?? [])
    ];
    if (!frames.length) {
      return null;
    }

    let closestFrame: RainViewerFrame | null = null;
    let closestDistance = Number.MAX_SAFE_INTEGER;
    const targetSeconds = Math.round(time.getTime() / 1000);
    frames.forEach((frame) => {
      const distance = Math.abs(frame.time - targetSeconds);
      if (distance < closestDistance) {
        closestDistance = distance;
        closestFrame = frame;
      }
    });

    return closestDistance <= 30 * 60 ? closestFrame : null;
  }

  private removeRainViewerLayer(): void {
    if (this.map && this.rainViewerLayer) {
      this.map.removeLayer(this.rainViewerLayer);
    }
    this.rainViewerLayer = undefined;
  }

  private weatherTimelinePopupText(route: RecommendedRoute, frame: WeatherTimelineFrame, point: WeatherTimelinePoint): string {
    const source = frame.source === 'mock'
      ? 'mock simulado'
      : 'Open-Meteo forecast interpolado';
    return `Meteo visual ruta: ${Math.round(this.estimatedWeatherScore(point))}/100<br>`
      + `Hora: ${frame.time.toLocaleString()}<br>`
      + `Punto ruta: ${Math.round(point.routeRatio * 100)}%<br>`
      + `Viento: ${Math.round(point.windKmh)} km/h desde ${Math.round(point.windDirectionDegrees)} grados<br>`
      + `Precipitacion: ${Math.round(point.precipitationProbability)}%<br>`
      + `Nubosidad: ${Math.round(point.cloudCoverPercent)}%<br>`
      + `Visibilidad: ${Math.round(point.visibilityKm)} km<br>`
      + `Fuente visual: ${source}<br>`
      + `METAR/TAF: separado, solo en panel aeronautico.`;
  }

  private estimatedWeatherScore(point: WeatherTimelinePoint): number {
    const windScore = 100 - Math.min(100, point.windKmh / 45 * 100);
    const cloudScore = point.cloudCoverPercent <= 55
      ? 100 - Math.abs(point.cloudCoverPercent - 30) * 0.7
      : 82.5 - (point.cloudCoverPercent - 55) * 1.5;
    const precipitationScore = 100 - point.precipitationProbability * 1.35;
    const visibilityScore = point.visibilityKm >= 20 ? 100 : Math.max(0, point.visibilityKm / 20 * 100);

    return Math.max(0, Math.min(100, windScore * 0.3 + cloudScore * 0.2 + precipitationScore * 0.3 + visibilityScore * 0.2));
  }

  private addAnimatedAircraftMarker(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const points = this.routePoints(route, departureAirport);
    const frame = this.selectedWeatherFrame();
    const elapsedMinutes = frame ? Math.max(0, Math.min(route.estimatedTimeMinutes, frame.elapsedMinutes)) : 0;
    const ratio = route.estimatedTimeMinutes <= 0 ? 0 : elapsedMinutes / route.estimatedTimeMinutes;
    const point = this.pointAtRouteRatio(points, ratio);
    if (!point) {
      return;
    }

    const nextPoint = this.pointAtRouteRatio(points, Math.min(1, ratio + 0.01)) ?? point;
    const bearing = this.bearing(point, nextPoint);
    const trailPoints = this.routeProgressPoints(points, ratio);

    if (trailPoints.length > 1) {
      L.polyline(trailPoints, {
        color: '#1e3a8a',
        weight: 6,
        opacity: 0.9,
        lineCap: 'round',
        lineJoin: 'round'
      })
        .bindPopup(`Tramo recorrido estimado: +${Math.round(elapsedMinutes)} min`)
        .addTo(this.dynamicLayer);
    }

    L.marker(point, {
      icon: L.divIcon({
        className: 'aircraft-icon',
        html: `<svg viewBox="0 0 32 32" style="transform: rotate(${bearing}deg)" aria-hidden="true">`
          + '<path d="M16 2c1.3 0 2 1.3 2 3v7l11 6v3l-11-3v6l3 2.5V29l-5-1.5-5 1.5v-2.5l3-2.5v-6l-11 3v-3l11-6V5c0-1.7.7-3 2-3z"/>'
          + '</svg>',
        iconSize: [30, 30],
        iconAnchor: [15, 15]
      }),
      zIndexOffset: 2000
    })
      .bindPopup(`Avion estimado +${Math.round(elapsedMinutes)} min de ${Math.round(route.estimatedTimeMinutes)} min`)
      .addTo(this.dynamicLayer);
  }

  private routeProgressPoints(points: L.LatLngExpression[], ratio: number): L.LatLngExpression[] {
    if (points.length === 0) {
      return [];
    }

    const clampedRatio = Math.max(0, Math.min(1, ratio));
    const latLngs = points.map((point) => L.latLng(point));
    const segmentDistances = latLngs.slice(1).map((point, index) => latLngs[index].distanceTo(point));
    const totalDistance = segmentDistances.reduce((total, distance) => total + distance, 0);
    let targetDistance = totalDistance * clampedRatio;
    const progressPoints: L.LatLngExpression[] = [[latLngs[0].lat, latLngs[0].lng]];

    for (let index = 0; index < segmentDistances.length; index++) {
      const segmentDistance = segmentDistances[index];
      if (targetDistance >= segmentDistance) {
        progressPoints.push([latLngs[index + 1].lat, latLngs[index + 1].lng]);
        targetDistance -= segmentDistance;
        continue;
      }

      const start = latLngs[index];
      const end = latLngs[index + 1];
      const segmentRatio = segmentDistance === 0 ? 0 : targetDistance / segmentDistance;
      progressPoints.push([
        start.lat + (end.lat - start.lat) * segmentRatio,
        start.lng + (end.lng - start.lng) * segmentRatio
      ]);
      break;
    }

    return progressPoints;
  }

  private pointAtRouteRatio(points: L.LatLngExpression[], ratio: number): L.LatLngExpression | null {
    if (points.length === 0) {
      return null;
    }

    const latLngs = points.map((point) => L.latLng(point));
    const segmentDistances = latLngs.slice(1).map((point, index) => latLngs[index].distanceTo(point));
    const totalDistance = segmentDistances.reduce((total, distance) => total + distance, 0);
    let targetDistance = totalDistance * ratio;

    for (let index = 0; index < segmentDistances.length; index++) {
      const segmentDistance = segmentDistances[index];
      if (targetDistance <= segmentDistance) {
        const start = latLngs[index];
        const end = latLngs[index + 1];
        const segmentRatio = segmentDistance === 0 ? 0 : targetDistance / segmentDistance;

        return [
          start.lat + (end.lat - start.lat) * segmentRatio,
          start.lng + (end.lng - start.lng) * segmentRatio
        ];
      }

      targetDistance -= segmentDistance;
    }

    const lastPoint = latLngs[latLngs.length - 1];
    return [lastPoint.lat, lastPoint.lng];
  }

  private midpoint(first: L.LatLngExpression, second: L.LatLngExpression): L.LatLngExpression {
    const start = L.latLng(first);
    const end = L.latLng(second);

    return [(start.lat + end.lat) / 2, (start.lng + end.lng) / 2];
  }

  private bearing(first: L.LatLngExpression, second: L.LatLngExpression): number {
    const start = L.latLng(first);
    const end = L.latLng(second);
    const fromLatitude = start.lat * Math.PI / 180;
    const toLatitude = end.lat * Math.PI / 180;
    const longitudeDelta = (end.lng - start.lng) * Math.PI / 180;
    const y = Math.sin(longitudeDelta) * Math.cos(toLatitude);
    const x = Math.cos(fromLatitude) * Math.sin(toLatitude)
      - Math.sin(fromLatitude) * Math.cos(toLatitude) * Math.cos(longitudeDelta);

    return (Math.atan2(y, x) * 180 / Math.PI + 360) % 360;
  }

  private selectedRouteNormalLegs(route: RecommendedRoute, departureAirport: AirportLocation): L.LatLngExpression[][] {
    const departurePoint: L.LatLngExpression = [departureAirport.latitude, departureAirport.longitude];
    const normalPoints: L.LatLngExpression[] = [
      departurePoint,
      ...route.waypoints.map((waypoint) => [waypoint.latitude, waypoint.longitude] as L.LatLngExpression),
      departurePoint
    ];
    const legs: L.LatLngExpression[][] = [];

    for (let index = 0; index < normalPoints.length - 1; index++) {
      legs.push([normalPoints[index], normalPoints[index + 1]]);
    }

    return legs;
  }

  /**
   * Zonas de observacion sugeridas. El bucle ya forma parte de la linea de la ruta (flightPath);
   * aqui solo se anade una zona invisible con la explicacion al pasar el raton.
   */
  private addSightseeingManeuvers(route: RecommendedRoute): void {
    route.sightseeingManeuvers?.forEach((maneuver) => {
      const waypoint = route.waypoints.find((candidate) => candidate.name === maneuver.waypointName);
      if (!waypoint) {
        return;
      }

      L.circle([waypoint.latitude, waypoint.longitude], {
        radius: maneuver.radiusKm * 1000,
        stroke: false,
        fillOpacity: 0
      })
        .bindTooltip(`Zona de observacion: ${waypoint.name} (~${Math.round(maneuver.minutes)} min)`, { sticky: true })
        .bindPopup(maneuver.description)
        .addTo(this.routesLayer);
    });
  }

  /** Waypoints numerados en orden de paso; el nombre se ve al pasar el raton o siempre con la capa "Waypoints". */
  private addWaypointMarkers(route: RecommendedRoute, showLabels: boolean): void {
    route.waypoints.forEach((waypoint, index) => {
      L.marker([waypoint.latitude, waypoint.longitude], {
        icon: L.divIcon({
          className: 'route-waypoint-badge',
          html: `<span>${index + 1}</span>`,
          iconSize: [24, 24],
          iconAnchor: [12, 12]
        }),
        zIndexOffset: 800
      })
        .bindTooltip(`${index + 1}. ${waypoint.name}`, {
          permanent: showLabels,
          direction: 'top',
          offset: [0, -12],
          className: 'route-waypoint-label'
        })
        .addTo(this.routesLayer);
    });
  }

  /** Aeropuerto de salida como etiqueta con su codigo ICAO. */
  private addAirportMarker(airport: AirportLocation): void {
    L.marker([airport.latitude, airport.longitude], {
      icon: L.divIcon({
        // Punto exacto del aeropuerto a la izquierda y etiqueta desplazada a la derecha: el avion,
        // que se dibuja centrado en el aeropuerto al despegar y aterrizar, no tapa el codigo.
        className: 'route-airport-badge',
        html: `<i class="airport-dot"></i><span>&#9992; ${airport.code}</span>`,
        iconSize: [96, 26],
        iconAnchor: [7, 13]
      }),
      zIndexOffset: 900
    })
      .bindTooltip(`${airport.code} - ${airport.name}<br><small>Salida y llegada</small>`, { direction: 'top', offset: [0, -14] })
      .addTo(this.routesLayer);
  }

  private ensureWeatherTimeline(route: RecommendedRoute, departureAirport: AirportLocation): void {
    const key = this.weatherTimelineCacheKey(route, departureAirport);
    if (this.weatherTimelineKey === key || this.weatherTimelineLoading) {
      return;
    }

    this.weatherTimelineKey = key;
    this.weatherTimelineFrames = [];
    this.selectedWeatherFrameIndex = 0;
    this.weatherTimelineError = '';

    if (route.weatherIsMock || route.routeWeatherSummary?.isMock || this.weatherProviderLabel(route) === 'mock') {
      this.weatherTimelineFrames = this.mockWeatherTimeline(route, departureAirport);
      this.onTimelineLoaded(route);
      return;
    }

    const samplePoints = this.weatherSamplePoints(route, departureAirport);
    const departureTime = this.departureTime(route);
    const endTime = new Date(departureTime.getTime() + (route.estimatedTimeMinutes + 60) * 60_000);
    const startTime = new Date(departureTime.getTime() - 60 * 60_000);
    this.weatherTimelineLoading = true;
    this.weatherTimelineSubscription?.unsubscribe();
    this.weatherTimelineSubscription = this.recommendationService.weatherForecast(
      samplePoints.map((point) => point.latitude),
      samplePoints.map((point) => point.longitude),
      this.isoDateOnly(startTime),
      this.isoDateOnly(endTime)
    ).subscribe({
      next: (response) => {
        const forecasts = Array.isArray(response) ? response : [response];
        this.weatherTimelineFrames = this.openMeteoWeatherTimeline(route, departureAirport, forecasts);
        this.weatherTimelineLoading = false;
        this.onTimelineLoaded(route);
        this.renderMap();
      },
      error: () => {
        this.weatherTimelineError = 'No se pudo cargar la evolucion Open-Meteo; se mantiene el resumen meteorologico de ruta.';
        this.weatherTimelineLoading = false;
        this.renderMap();
      }
    });
  }

  private resetWeatherTimeline(): void {
    this.stopTimelinePlayback();
    this.weatherTimelineSubscription?.unsubscribe();
    this.weatherTimelineSubscription = undefined;
    this.weatherTimelineKey = '';
    this.weatherTimelineFrames = [];
    this.weatherStripCells = [];
    this.selectedWeatherFrameIndex = 0;
    this.weatherTimelineLoading = false;
    this.weatherTimelineError = '';
    this.radarStatus = 'Radar real RainViewer disponible solo para frames recientes.';
    this.removeRainViewerLayer();
  }

  private stopTimelinePlayback(): void {
    if (this.timelineTimer !== undefined) {
      window.clearInterval(this.timelineTimer);
    }
    this.timelineTimer = undefined;
    this.timelinePlaying = false;
  }

  private weatherTimelineCacheKey(route: RecommendedRoute, departureAirport: AirportLocation): string {
    return [
      route.id,
      route.plannedDepartureDateTime ?? this.form.plannedDepartureDateTime,
      route.estimatedTimeMinutes,
      this.weatherProviderLabel(route),
      departureAirport.code
    ].join(':');
  }

  private openMeteoWeatherTimeline(
    route: RecommendedRoute,
    departureAirport: AirportLocation,
    forecasts: OpenMeteoForecastResponse[]
  ): WeatherTimelineFrame[] {
    const samplePoints = this.weatherSamplePoints(route, departureAirport);
    const departureTime = this.departureTime(route);

    return this.timelineElapsedMinutes(route).map((elapsedMinutes) => {
      const frameTime = new Date(departureTime.getTime() + elapsedMinutes * 60_000);
      return {
        time: frameTime,
        elapsedMinutes,
        source: 'open-meteo',
        points: samplePoints.map((samplePoint, index) => this.openMeteoPointAtTime(
          samplePoint,
          forecasts[Math.min(index, forecasts.length - 1)],
          frameTime
        ))
      };
    });
  }

  private mockWeatherTimeline(route: RecommendedRoute, departureAirport: AirportLocation): WeatherTimelineFrame[] {
    const samplePoints = this.weatherSamplePoints(route, departureAirport);
    const departureTime = this.departureTime(route);
    const baseWind = route.routeWeatherSummary?.averageWindKmh ?? route.windKmh ?? 12;
    const baseCloud = route.routeWeatherSummary?.averageCloudCoverPercent ?? route.cloudCoverPercent ?? 30;
    const basePrecipitation = route.routeWeatherSummary?.maxPrecipitationProbability ?? route.precipitationProbability ?? 5;
    const baseVisibility = route.routeWeatherSummary?.minVisibilityKm ?? route.visibilityKm ?? 30;
    const baseTemperature = route.routeWeatherSummary?.averageTemperatureCelsius ?? route.temperatureCelsius ?? 22;

    return this.timelineElapsedMinutes(route).map((elapsedMinutes) => {
      const frameTime = new Date(departureTime.getTime() + elapsedMinutes * 60_000);
      return {
        time: frameTime,
        elapsedMinutes,
        source: 'mock',
        points: samplePoints.map((samplePoint, index) => {
          const phase = elapsedMinutes / Math.max(route.estimatedTimeMinutes, 1) + index * 0.35;
          return {
            ...samplePoint,
            temperatureCelsius: this.round(baseTemperature + Math.sin(phase) * 1.2),
            windKmh: this.round(Math.max(0, baseWind + Math.sin(phase * 1.7) * 4)),
            windDirectionDegrees: (70 + index * 38 + elapsedMinutes * 0.8) % 360,
            cloudCoverPercent: this.clampPercent(baseCloud + Math.sin(phase * 1.2) * 16),
            precipitationProbability: this.clampPercent(basePrecipitation + Math.max(0, Math.sin(phase * 1.5)) * 18),
            visibilityKm: this.round(Math.max(1, baseVisibility - Math.max(0, Math.sin(phase * 1.5)) * 5))
          };
        })
      };
    });
  }

  private openMeteoPointAtTime(samplePoint: WeatherSamplePoint, forecast: OpenMeteoForecastResponse, time: Date): WeatherTimelinePoint {
    const hourly = forecast.hourly;
    const interpolation = this.hourlyInterpolation(hourly.time, time);

    return {
      ...samplePoint,
      temperatureCelsius: this.interpolateHourly(hourly.temperature_2m, interpolation, 22),
      windKmh: this.interpolateHourly(hourly.wind_speed_10m, interpolation, 12),
      windDirectionDegrees: this.interpolateHourly(hourly.wind_direction_10m, interpolation, 0),
      cloudCoverPercent: this.clampPercent(this.interpolateHourly(hourly.cloud_cover, interpolation, 30)),
      precipitationProbability: this.clampPercent(this.interpolateHourly(hourly.precipitation_probability, interpolation, 0)),
      visibilityKm: this.round(this.interpolateHourly(hourly.visibility, interpolation, 10000) / 1000)
    };
  }

  private hourlyInterpolation(times: string[], time: Date): { startIndex: number; endIndex: number; ratio: number } {
    if (!times?.length) {
      return { startIndex: 0, endIndex: 0, ratio: 0 };
    }

    const target = time.getTime();
    const parsedTimes = times.map((value) => new Date(value).getTime());
    for (let index = 0; index < parsedTimes.length - 1; index++) {
      if (target >= parsedTimes[index] && target <= parsedTimes[index + 1]) {
        const span = parsedTimes[index + 1] - parsedTimes[index];
        return {
          startIndex: index,
          endIndex: index + 1,
          ratio: span <= 0 ? 0 : (target - parsedTimes[index]) / span
        };
      }
    }

    const closestIndex = parsedTimes.reduce((closest, value, index) => (
      Math.abs(value - target) < Math.abs(parsedTimes[closest] - target) ? index : closest
    ), 0);
    return { startIndex: closestIndex, endIndex: closestIndex, ratio: 0 };
  }

  private interpolateHourly(
    values: number[] | undefined,
    interpolation: { startIndex: number; endIndex: number; ratio: number },
    fallback: number
  ): number {
    if (!values?.length) {
      return fallback;
    }

    const start = values[interpolation.startIndex] ?? fallback;
    const end = values[interpolation.endIndex] ?? start;
    return this.round(start + (end - start) * interpolation.ratio);
  }

  private weatherSamplePoints(route: RecommendedRoute, departureAirport: AirportLocation): WeatherSamplePoint[] {
    const points = this.routePoints(route, departureAirport);
    return [0.05, 0.2, 0.35, 0.5, 0.65, 0.8, 0.95]
      .map((routeRatio) => {
        const point = this.pointAtRouteRatio(points, routeRatio);
        return point ? { latitude: L.latLng(point).lat, longitude: L.latLng(point).lng, routeRatio } : null;
      })
      .filter((point): point is WeatherSamplePoint => point !== null);
  }

  private timelineElapsedMinutes(route: RecommendedRoute): number[] {
    // Desde 30 min antes de salir hasta 30 min despues de aterrizar, con unos 150 pasos como maximo.
    const stepMinutes = Math.max(1, Math.ceil((route.estimatedTimeMinutes + 60) / 150));
    const endMinute = Math.ceil((route.estimatedTimeMinutes + 30) / stepMinutes) * stepMinutes;
    const minutes: number[] = [];
    for (let minute = -30; minute <= endMinute; minute += stepMinutes) {
      minutes.push(minute);
    }

    return minutes;
  }

  private departureTime(route: RecommendedRoute): Date {
    return new Date(route.plannedDepartureDateTime ?? this.form.plannedDepartureDateTime);
  }

  private isoDateOnly(date: Date): string {
    const offsetMilliseconds = date.getTimezoneOffset() * 60_000;
    return new Date(date.getTime() - offsetMilliseconds).toISOString().slice(0, 10);
  }

  private clampPercent(value: number): number {
    return this.round(Math.max(0, Math.min(100, value)));
  }

  private round(value: number): number {
    return Math.round(value * 100) / 100;
  }

  /** Tras cargar la linea temporal: situarla en la salida y preparar la franja de condiciones. */
  private onTimelineLoaded(route: RecommendedRoute): void {
    this.selectedWeatherFrameIndex = this.firstDepartureFrameIndex();
    this.weatherStripCells = this.weatherTimelineFrames.map((frame, index) => {
      const point = this.weatherAtAircraft(route, frame);
      const level = this.weatherLevel(this.estimatedWeatherScore(point));
      const clock = frame.time.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
      return {
        index,
        level,
        inFlight: frame.elapsedMinutes >= 0 && frame.elapsedMinutes <= route.estimatedTimeMinutes,
        title: `${clock}: viento ${Math.round(point.windKmh)} km/h, nubes ${Math.round(point.cloudCoverPercent)} %, `
          + `lluvia ${Math.round(point.precipitationProbability)} %`
      };
    });
  }

  /** Condiciones meteorologicas estimadas donde esta el avion en el instante elegido. */
  protected aircraftConditions(): AircraftConditions | undefined {
    const route = this.selectedRoute();
    const frame = this.selectedWeatherFrame();
    if (!route || !frame || !frame.points.length) {
      return undefined;
    }

    const point = this.weatherAtAircraft(route, frame);
    const level = this.weatherLevel(this.estimatedWeatherScore(point));
    const phase = frame.elapsedMinutes < 0
      ? `En tierra, ${Math.round(-frame.elapsedMinutes)} min antes de salir`
      : frame.elapsedMinutes > route.estimatedTimeMinutes
        ? 'Ya en tierra tras el vuelo'
        : `En vuelo, ${Math.round(frame.elapsedMinutes / Math.max(1, route.estimatedTimeMinutes) * 100)} % del recorrido`;

    return {
      timeLabel: frame.time.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }),
      phase,
      windKmh: Math.round(point.windKmh),
      windFrom: this.cardinalDirection(point.windDirectionDegrees),
      cloudCoverPercent: Math.round(point.cloudCoverPercent),
      precipitationProbability: Math.round(point.precipitationProbability),
      visibilityKm: Math.round(point.visibilityKm),
      temperatureCelsius: Math.round(point.temperatureCelsius),
      level,
      levelLabel: level === 'good' ? 'Buenas' : level === 'caution' ? 'Precaucion' : 'Desfavorables'
    };
  }

  /** Interpola las muestras de la ruta en la fraccion recorrida por el avion en ese instante. */
  private weatherAtAircraft(route: RecommendedRoute, frame: WeatherTimelineFrame): WeatherTimelinePoint {
    const ratio = route.estimatedTimeMinutes <= 0
      ? 0
      : Math.max(0, Math.min(1, frame.elapsedMinutes / route.estimatedTimeMinutes));
    const points = [...frame.points].sort((a, b) => a.routeRatio - b.routeRatio);
    if (ratio <= points[0].routeRatio) {
      return points[0];
    }
    const last = points[points.length - 1];
    if (ratio >= last.routeRatio) {
      return last;
    }
    const upperIndex = points.findIndex((point) => point.routeRatio >= ratio);
    const lower = points[upperIndex - 1];
    const upper = points[upperIndex];
    const t = (ratio - lower.routeRatio) / Math.max(1e-6, upper.routeRatio - lower.routeRatio);
    const mix = (a: number, b: number) => a + (b - a) * t;
    return {
      latitude: mix(lower.latitude, upper.latitude),
      longitude: mix(lower.longitude, upper.longitude),
      routeRatio: ratio,
      temperatureCelsius: mix(lower.temperatureCelsius, upper.temperatureCelsius),
      windKmh: mix(lower.windKmh, upper.windKmh),
      windDirectionDegrees: t < 0.5 ? lower.windDirectionDegrees : upper.windDirectionDegrees,
      cloudCoverPercent: mix(lower.cloudCoverPercent, upper.cloudCoverPercent),
      precipitationProbability: mix(lower.precipitationProbability, upper.precipitationProbability),
      visibilityKm: mix(lower.visibilityKm, upper.visibilityKm)
    };
  }

  private weatherLevel(score: number): 'good' | 'caution' | 'poor' {
    return score >= 75 ? 'good' : score >= 50 ? 'caution' : 'poor';
  }

  private cardinalDirection(degrees: number): string {
    const names = ['N', 'NE', 'E', 'SE', 'S', 'SO', 'O', 'NO'];
    return names[Math.round(((degrees % 360) + 360) % 360 / 45) % 8];
  }

  private firstDepartureFrameIndex(): number {
    const index = this.weatherTimelineFrames.findIndex((frame) => frame.elapsedMinutes >= 0);
    return index >= 0 ? index : 0;
  }

  private resolveErrorMessage(error: HttpErrorResponse): string {
    if (error.error?.errors?.length) {
      return error.error.errors.join(' ');
    }

    if (error.error?.message) {
      return error.error.message;
    }

    return 'No se han podido obtener recomendaciones.';
  }
}
