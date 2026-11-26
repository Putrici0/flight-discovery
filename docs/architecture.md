# Architecture

Flight Discovery es un proyecto full stack con backend Spring Boot y frontend Angular. El backend concentra la logica de recomendacion y el frontend consume la API para mostrar rutas y mapas.

## Backend

El codigo del backend vive bajo `src/main/java/flightdiscovery/paull`.

Capas principales:

- `flightdiscovery.paull.Main`: arranque de Spring Boot.
- `flightdiscovery.paull.api`: controladores REST y DTOs de entrada/salida.
- `flightdiscovery.paull.api.health`: endpoint de salud.
- `flightdiscovery.paull.api.recommendation`: endpoints de recomendaciones y diagnostico.
- `flightdiscovery.paull.application.recommendation`: orquestacion de recomendaciones, generacion de candidatas, tiempo/duracion, seleccion final, sightseeing, exposicion solar, resumen meteorologico de ruta, diversidad y descartes.
- `flightdiscovery.paull.domain.calculation`: calculos de distancia, tiempo, combustible y coste.
- `flightdiscovery.paull.domain.model`: modelos de aeropuerto, avion, ruta, waypoint, meteorologia, precio y score.
- `flightdiscovery.paull.domain.repository`: repositorios mock en memoria.
- `flightdiscovery.paull.domain.scoring`: scoring de rutas.
- `flightdiscovery.paull.domain.weather`: meteorologia mock y proveedor Open-Meteo opcional.
- `flightdiscovery.paull.domain.aviationweather`: cliente AviationWeather.gov para METAR/TAF, separado de Open-Meteo.

## Flujo de Recomendacion

1. `RecommendationController` valida la request.
2. `RecommendationService` resuelve aeropuerto, avion, velocidad, consumo y precio de combustible, y coordina servicios especializados sin cambiar el contrato publico.
3. `RecommendationTimeService` calcula `usefulAvailableTimeMinutes` restando la reserva recomendada del avion y aplicando el margen de seguridad. Este valor funciona como limite operativo y orientacion, no como obligacion de rellenar minutos.
4. `targetDurationMinutes` es una referencia interna para scoring temporal. Actualmente equivale a `usefulAvailableTimeMinutes * 0.85`, pero la seleccion final puede preferir rutas locales mas cortas cuando tienen mas sentido recreativo.
5. `RouteCandidateGenerator` genera candidatas con busqueda en haz sobre los waypoints de la isla del aeropuerto (isla calculada por coordenadas con `CanaryIsland`), aplicando reglas geometricas (giro maximo, sin cruces, sin pasar sobre el aeropuerto, tortuosidad) y el limite de tiempo. Si la isla no ofrece 3 rutas distintas que usen el 70% del tiempo util, anade rutas entre islas.
6. Las candidatas se valoran por encaje temporal (incluida la observacion escenica), interes visual y preferencia, y se eligen hasta 60 con MMR evitando las casi iguales (`RouteSimilarityService`). Se devuelven tambien en sentido inverso.
7. `RecommendationTimeService` limita el tiempo util por la luz diurna y clasifica la duracion de cada ruta.
8. Las rutas que no aterrizan antes del limite de luz o superan la tolerancia de tiempo se descartan.
9. Para cada ruta `RouteWeatherSummaryService` consulta hasta 3 puntos meteorologicos y crea `RouteWeatherSummary`.
10. `RouteAviationWeatherService` consulta METAR y TAF del aeropuerto de salida y aeropuertos mock cercanos/relevantes. Sus errores se convierten en warnings y no bloquean el scoring ni la respuesta.
10. `SunExposureService` obtiene la posicion astronomica real del sol (azimut y altura) mediante `SolarPositionService` (commons-suncalc) en las coordenadas del aeropuerto de salida, y calcula rumbo de cada tramo, angulo relativo, lado del sol, penalizacion frontal, lado visual recomendado y `orientationScore`.
10. `RouteScoringService` calcula `weatherScore`, `timeFitScore`, `preferenceScore`, `scenicScore`, `visualOrientationScore`, `costScore` y `totalScore`.
10. `SightseeingService` calcula tiempo de observacion escenica local, maniobras y `flightPath`.
10. `RecommendationSelectionService` aplica la seleccion final diversa, descarta rutas demasiado similares y devuelve hasta 5 recomendaciones.
11. Las rutas que superan el tiempo util pero no el 125% se permiten con warning.

## Scoring

El `totalScore` se mantiene entre 0 y 100.

Pesos actuales:

- Meteorologia multi-punto: 23%.
- Encaje temporal: 30%.
- Interes visual base: 22%.
- Calidad visual/orientacion: 12%.
- Preferencia del usuario: 8%.
- Coste: 5%.

`timeFitScore` usa una duracion objetivo, no solo un filtro de maximo:

```text
targetDurationMinutes = usefulAvailableTimeMinutes * 0.85
```

Las rutas entre 70% y 100% del tiempo util puntuan alto, con maximo cerca del 85%. Las rutas entre 100% y 125% se permiten pero se penalizan. Por encima de 125% se descartan.

El `weatherScore` sale de `RouteWeatherSummary`: viento alto, precipitacion alta, nubosidad muy alta y visibilidad baja penalizan; condiciones suaves puntuan alto. El score se limita siempre a 0-100. El `totalScore` penaliza rutas con tag `inter-island` salvo que la preferencia sea `inter-island`, `islands`, `cross-country` o `adventure`.

La calidad visual/orientacion se calcula en `SunExposureService` con reglas graduales, no binarias. Para cada tramo se obtiene rumbo del avion, azimut solar, angulo relativo, posicion del sol (`FRONT`, `BEHIND`, `LEFT`, `RIGHT`), penalizacion por sol frontal y lado recomendado de vistas cuando puede inferirse desde `VisualWaypoint.preferredViewingBearingDegrees` o, como fallback, desde rutas de costa. `orientationScore` combina exposicion solar y calidad del lado visual; pesa un 12% en el total para que pueda decidir entre variantes parecidas sin dominar meteorologia, tiempo o valor escenico. La respuesta conserva `sunExposureScore` y `sunExposureSummary`, y anade `legOrientations`, `predominantSunPosition`, `recommendedViewingSide`, `frontalSunLegs` y `orientationFavorableReason`.

## Weather

`weather.provider=mock` es el valor backend por defecto y selecciona `MockWeatherService`. `weather.provider=open-meteo` selecciona `OpenMeteoWeatherService`.

La request tambien puede incluir `weatherProvider=mock` o `weatherProvider=open-meteo`. Ese valor permite que el frontend active o desactive meteorologia real sin cambiar `application.properties`; si no llega, se usa el proveedor configurado en backend.

`OpenMeteoWeatherService` consulta forecast horario con latitud, longitud y fecha/hora local planificada. Mantiene cache en memoria usando latitud, longitud y hora redondeadas. Si Open-Meteo falla durante una recomendacion, el servicio cae a datos mock controlados para conservar una respuesta explicable.

`RouteWeatherSummaryService` combina hasta 3 puntos por ruta: salida, waypoint principal/intermedio y ultimo waypoint antes del regreso. Incluye viento medio/maximo, nubosidad media, precipitacion maxima, visibilidad minima, temperatura media, provider e indicador `isMock`.

El frontend anade una visualizacion meteorologica temporal separada del scoring. Para la ruta seleccionada muestrea `flightPath`, solicita Open-Meteo una vez para un rango alrededor de `plannedDepartureDateTime`, interpola los datos horarios en el slider/Play y etiqueta la capa como forecast/interpolacion. Si hay frames RainViewer cercanos a la hora mostrada, superpone precipitacion radar real con atribucion; si no, no presenta radar. METAR/TAF sigue separado como informacion aeroportuaria y no alimenta esta capa visual.

## METAR/TAF

METAR y TAF se tratan como meteorologia aeronautica aeroportuaria y no se mezclan con `OpenMeteoWeatherService`.

- `AviationWeatherClient` usa la Data API actual de AviationWeather.gov: `/api/data/metar?ids=ICAO&format=json` y `/api/data/taf?ids=ICAO&format=json`.
- El cliente conserva `rawOb`/`rawTAF` y mapea una representacion estructurada para frontend: timestamps, edad, viento, visibilidad, categoria, nubes y periodos TAF.
- Cache en memoria por aeropuerto: METAR 5 minutos, TAF 10 minutos.
- `RouteAviationWeatherService` selecciona el aeropuerto de salida y hasta 2 aeropuertos mock cercanos a puntos de la ruta.
- Ausencia de TAF, `204 No Content`, respuestas vacias o errores de red terminan como warnings en `RouteAviationWeatherSummary`.
- `RouteAviationWeatherSummary.operationalUseAllowed=false` deja explicito que la informacion es informativa y no sustituye herramientas oficiales de planificacion.
- El `weatherScore` sigue viniendo de `RouteWeatherSummary`/Open-Meteo/mock; METAR/TAF no modifican el ranking.

## Fuel

El modelo `AirportFuelPrice` representa precios por aeropuerto y tipo de combustible: `airportCode`, `fuelType`, `pricePerLiter`, `currency`, `source`, `lastUpdated` e `isMock`.

Si el usuario envia `fuelPricePerLiter`, ese valor manual tiene prioridad. Si lo omite, el backend busca el precio mock por `departureAirport + aircraft.fuelType`. La respuesta expone `fuelPricePerLiter`, `fuelPriceSource`, `fuelPriceIsMock`, `fuelTypeUsed` y `fuelPriceAirportCode`.

Las rutas demasiado cortas se tratan de forma explicita:

- Si usan menos del 40% de `usefulAvailableTimeMinutes`, su `routeDurationCategory` es `TOO_SHORT`.
- Si usan entre 40% y 70%, se clasifican como `SHORT`.
- Si `preference` no es `short`, las rutas por debajo del 40% reciben una penalizacion fuerte en `timeFitScore`, y las que estan entre 40% y 60% una penalizacion moderada.
- Si `preference` es `short`, las rutas cortas no se penalizan por duracion y reciben un `timeFitScore` alto.
- En la seleccion final, una ruta local corta puede superar a una travesia entre islas si la alternativa larga solo mejora el encaje temporal.

`routeDurationCategory` resume como usa la ruta el tiempo util:

- `TOO_SHORT`: menos de 40%.
- `SHORT`: 40% - 70%.
- `GOOD_FIT`: 70% - 90%.
- `LONG`: 90% - 100%.
- `SLIGHTLY_OVER_TIME`: 100% - 125%.
- `TOO_LONG`: mas de 125% o sin tiempo util.

## Generacion de Rutas

`RouteCandidateGenerator` genera rutas circulares con una busqueda en haz (beam search):

- Nodos: waypoints visuales sin casi duplicados (< 3 km con el mismo paisaje). Locales = misma isla que el aeropuerto segun `CanaryIsland`; remotos = otras islas o mar, si estan en el catalogo del aeropuerto o a menos de 150 km.
- Ampliacion: hasta 8 waypoints; cada paso debe poder volver al aeropuerto dentro de `usefulAvailableTimeMinutes * maxOverrunRatio`, girar como mucho 150 grados, no cruzar tramos anteriores y no pasar un tramo largo (> 60 km) a menos de 20 km del aeropuerto.
- Haz: 160 caminos por nivel, ordenados por interes visual, preferencia y progreso hacia la duracion objetivo, con un maximo por sector (8 sectores alrededor del aeropuerto) para repartir el recorrido por toda la isla.
- Cierre: el regreso no puede cruzar el recorrido y la tortuosidad debe ser <= 1,35.
- Valoracion: `timeFitScore` (con el tiempo de observacion estimado por `SightseeingService`), `scenicScore` y `preferenceScore` ponderados como en el `totalScore`.
- Rutas entre islas: solo si el usuario las pide o la isla no ofrece al menos 3 rutas distintas que usen el 70% del tiempo util. En ese caso no se penalizan en el scoring y reciben la mitad de las plazas.
- Seleccion: MMR (lambda 0,75) sobre las 600 mejores, hasta 60 candidatas, descartando similitud >= 0,62; se anade el sentido inverso de cada una.
- Rendimiento: matrices de distancias/rumbos y claves de bits; los objetos `FlightRoute` solo se crean para las finalistas.

`RecommendationSelectionService` elige el top 5 con MMR (lambda 0,7) por grupos de duracion: primero rutas que aprovechan el tiempo, despues cortas y por ultimo demasiado cortas. Nunca elige rutas casi iguales y limita cuantas veces aparece un mismo waypoint (2, 3 si faltan alternativas, 4 solo para evitar rutas que no aprovechan el tiempo).

Las rutas locales de alto valor visual pueden recibir `sightseeingTimeMinutes`: minutos explicitos de observacion escenica. No se usan para alargar artificialmente el vuelo; aumentan el tiempo estimado, combustible y coste de forma transparente. Los limites actuales son 12 minutos por waypoint, 30 minutos por ruta y un maximo del 85% del tiempo base.

Cuando una ruta incluye observacion escenica, la respuesta devuelve `sightseeingManeuvers` con waypoint, duracion, radio e instruccion, y `flightPath` con puntos intermedios de orbita para que el mapa pinte la maniobra en vez de representar solo lineas rectas entre waypoints.

## Servicios internos de recomendacion

La API externa no cambia, pero la logica interna se divide en responsabilidades mas pequenas:

- `RecommendationService`: orquesta la request, fusiona rutas predefinidas/generadas y construye la respuesta.
- `RecommendationTimeService`: tiempo util, tolerancia del 125%, categoria de duracion y textos de encaje temporal.
- `RecommendationSelectionService`: seleccion final MMR por grupos de duracion, sin rutas casi iguales y con limite de repeticion de waypoints.
- `RouteCandidateGenerator`: busqueda en haz con reglas geometricas, rutas entre islas cuando hacen falta y seleccion MMR de candidatas.
- `RouteGeometry`: rumbos, angulo de giro, cruces de tramos, distancia punto-segmento y envolvente convexa.
- `CanaryIsland` / `InterIslandPolicy`: isla por coordenadas y reglas comunes sobre rutas entre islas.
- `RouteSimilarityService`: similitud por waypoints compartidos, proximidad geografica y geometria aproximada.
- `SightseeingService`: tiempo de observacion, orbitas escenicas y `flightPath`.
- `SolarPositionService` (`domain/sun`): azimut y altura del sol reales para fecha, hora local (zona Atlantic/Canary) y coordenadas.
- `SunExposureService`: luz util segun altura solar real, orientacion por tramo, penalizacion frontal, lado visual recomendado y resumen textual.
- `RouteWeatherSummaryService`: puntos meteorologicos por ruta, fallback y agregado multipunto.
- `RouteAviationWeatherService`: METAR/TAF aeroportuario separado, cacheado por cliente y con fallback a warnings.

## Debug

`POST /api/recommendations/debug` devuelve informacion de desarrollo:

- Request recibida.
- `plannedDepartureDateTime`.
- Proveedor weather usado y puntos consultados.
- Resumenes METAR/TAF consultados, aeropuertos incluidos, avisos y casos sin TAF.
- Tipo/precio/fuente de combustible usados.
- `targetDurationMinutes`.
- Avion resuelto.
- Tiempo util.
- Waypoints compatibles.
- Numero total de candidatas generadas.
- Candidatas evaluadas con scores y motivos de descarte.
- Descartes por generacion, filtro temporal, similitud y seleccion final.
- Recomendaciones finales.

## Frontend

El frontend vive en `frontend/` y usa Angular con Leaflet.

Responsabilidades actuales:

- Capturar parametros de busqueda.
- Llamar al backend mediante proxy `/api`.
- Mostrar recomendaciones, desglose de score, costes, selector de proveedor meteorologico y avisos.
- Visualizar rutas sobre mapa.

## Datos

El proyecto no usa base de datos. Los datos se cargan desde repositorios mock en memoria:

- Aeropuertos.
- Aviones.
- Rutas predefinidas.
- Waypoints visuales.
- Precios de combustible.
- Meteorologia simulada.
