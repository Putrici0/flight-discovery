# Flight Discovery

Flight Discovery es un MVP para recomendar rutas aereas recreativas a pilotos privados usando datos mock por defecto. Parte de un aeropuerto de salida y combina tiempo disponible, avion, consumo, precio de combustible, meteorologia y preferencia de ruta para proponer rutas viables y atractivas.

El tiempo disponible se usa como limite operativo y orientacion, no como una obligacion de rellenar minutos. El backend calcula un tiempo util, prioriza rutas recreativas locales con valor visual y solo promueve travesias entre islas cuando el usuario las pide explicitamente o faltan alternativas locales.

Flight Discovery es una herramienta orientativa de recomendacion recreativa. No sustituye la planificacion aeronautica oficial, documentacion operacional, NOTAM, METAR/TAF ni la responsabilidad del piloto.

## Requisitos

- Java 21
- Maven 3.9 o superior
- Node.js 20 o superior
- npm

## Arranque y parada rapidos

Con Python 3.8+ (solo libreria estandar) se puede arrancar y parar todo desde cualquier IDE o terminal:

```bash
python start.py                      # arranca backend y frontend, espera a que respondan y abre el navegador
python start.py --weather open-meteo # igual, con meteorologia real
python start.py --no-browser         # sin abrir el navegador
python stop.py                       # para todo lo arrancado con start.py
python stop.py --force-ports         # ademas libera los puertos 8080 y 4200
```

`start.py` usa `mvnw` si existe, si no `mvn` del PATH y, como ultimo recurso, el Maven de `.tools/`. Ejecuta `npm install` la primera vez. Los logs y el registro de procesos se guardan en `.run/` (ignorado por git).

## Estructura

- `src/main/java/flightdiscovery/paull/`: backend Spring Boot.
- `src/test/java/flightdiscovery/paull/`: tests del backend.
- `frontend/`: aplicacion Angular con Leaflet para buscar y visualizar recomendaciones.
- `docs/`: documentacion de arquitectura, datos y proximos pasos.
- `pom.xml`: configuracion Maven del backend.

## Ejecutar Backend

```bash
mvn spring-boot:run
```

El backend queda disponible en:

```text
http://localhost:8080
```

Por defecto el backend usa meteorologia mock si la request no indica proveedor:

```properties
weather.provider=mock
```

Para activar meteorologia real orientativa via Open-Meteo:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--weather.provider=open-meteo"
```

Tambien puede configurarse en `src/main/resources/application.properties`:

```properties
weather.provider=open-meteo
```

Valores admitidos:

- `mock`: usa `MockWeatherService`. Es el valor por defecto.
- `open-meteo`: usa `OpenMeteoWeatherService` y consulta Open-Meteo con `latitude`, `longitude` y `plannedDepartureDateTime`.

Para cada recomendacion se consultan hasta 3 puntos de la ruta: aeropuerto de salida, waypoint principal/intermedio y ultimo waypoint antes de volver. Open-Meteo usa una cache simple en memoria con latitud/longitud y hora redondeadas para evitar llamadas repetidas. Si una consulta Open-Meteo falla durante la recomendacion, se usa una respuesta mock controlada para no romper todo el calculo.

El frontend incluye un selector `Meteorologia`:

- `Open-Meteo real orientativa`: envia `weatherProvider=open-meteo` en la request y usa datos reales orientativos cuando la API responde.
- `Simulada/mock`: envia `weatherProvider=mock` para desarrollo, demos sin red o fallback controlado.

El mapa incluye una visualizacion meteorologica temporal opcional para la ruta seleccionada:

- Muestrea hasta 5 puntos a lo largo de `flightPath`.
- Carga datos horarios discretos de Open-Meteo para nubosidad, probabilidad de precipitacion, viento, direccion de viento, visibilidad y temperatura.
- Interpola visualmente entre horas y entre puntos de ruta; la interfaz lo etiqueta como forecast Open-Meteo interpolado, no como imagen Meteosat/radar.
- Anade un slider y Play/Pausa para ver desde 60 minutos antes de la salida hasta despues de la duracion estimada.
- Anima un avion sobre `flightPath` usando `estimatedTimeMinutes`, sin realizar peticiones por frame.
- Mantiene capas opcionales de ruta, meteorologia, viento, waypoints, sol y avion.
- Si la hora seleccionada cae dentro de la ventana reciente de RainViewer, superpone una capa de precipitacion radar real con atribucion Leaflet `Weather radar data by RainViewer`; fuera de esa ventana mantiene solo la visualizacion Open-Meteo interpolada.

Ademas, el backend consulta METAR/TAF mediante AviationWeather.gov para mostrar informacion aeronautica aeroportuaria separada:

- METAR: observacion real reciente del aeropuerto de salida y, cuando aplica, aeropuertos mock cercanos/relevantes para la ruta.
- TAF: pronostico aeroportuario cuando existe; aeropuertos sin TAF se muestran como tal.
- Esta informacion no entra en `weatherScore` ni sustituye un briefing o herramienta oficial de planificacion.
- Si AviationWeather.gov falla o no devuelve datos, la recomendacion sigue generandose y se muestran warnings.

## Ejecutar Frontend

```bash
cd frontend
npm install
npm start
```

El frontend queda disponible en:

```text
http://localhost:4200
```

Angular usa `frontend/proxy.conf.json` para reenviar `/api` al backend en `http://localhost:8080`.

## Tests y Build

Backend:

```bash
mvn test
```

Frontend:

```bash
cd frontend
npm run build
```

## Endpoints

### GET /api/health

Respuesta:

```json
{
  "status": "ok"
}
```

### POST /api/recommendations

Ejemplo de peticion:

```json
{
  "departureAirport": "GCLP",
  "availableFlightTimeMinutes": 120,
  "aircraftId": "cessna-172",
  "cruiseSpeedKmh": 226,
  "fuelBurnLitersPerHour": 34,
  "fuelPricePerLiter": 2.3,
  "preference": "coast",
  "safetyMarginPercent": 15,
  "plannedDepartureDateTime": "2026-08-25T10:00",
  "weatherProvider": "open-meteo"
}
```

Validaciones basicas:

- `departureAirport` obligatorio.
- `availableFlightTimeMinutes` mayor que 0.
- `aircraftId` debe coincidir con un avion mock conocido.
- `cruiseSpeedKmh` opcional; si se omite se usa el valor del avion.
- `fuelBurnLitersPerHour` opcional; si se omite se usa el valor del avion.
- `fuelPricePerLiter` mayor o igual que 0.
- Si `fuelPricePerLiter` se omite o llega como `null`, el backend busca precio mock por `departureAirport` y `aircraft.fuelType`.
- `preference` obligatoria.
- `safetyMarginPercent` opcional; si se omite se usa 15%.
- `plannedDepartureDateTime` opcional, fecha/hora local prevista de salida en formato `yyyy-MM-ddTHH:mm`; si se omite se usa la fecha/hora actual.
- `weatherProvider` opcional: `open-meteo` o `mock`. Si se omite se usa el proveedor configurado en backend.

Respuesta resumida:

```json
{
  "recommendations": [
    {
      "id": "gclp-panoramic-central",
      "name": "Panoramica central de Gran Canaria",
      "description": "Ruta panoramica hacia el interior...",
      "waypoints": [
        {
          "name": "Telde",
          "latitude": 27.9955,
          "longitude": -15.4174
        }
      ],
      "flightPath": [
        {
          "name": "GCLP",
          "latitude": 27.9319,
          "longitude": -15.3866
        },
        {
          "name": "Telde",
          "latitude": 27.9955,
          "longitude": -15.4174
        }
      ],
      "sightseeingManeuvers": [
        {
          "waypointName": "Telde",
          "maneuverType": "CLOCKWISE_ORBIT",
          "minutes": 6.0,
          "radiusKm": 3.0,
          "description": "Zona de observacion sugerida alrededor de Telde (unos 6.0 min, radio orientativo 3.0 km). La luz lateral es mas favorable observando desde el sector de 222 grados. La forma, altura y sentido de cualquier maniobra son decision del piloto segun la normativa, el espacio aereo y las alturas minimas aplicables."
        }
      ],
      "approximateDistanceKm": 120.5,
      "baseFlightTimeMinutes": 32.0,
      "sightseeingTimeMinutes": 8.0,
      "plannedDepartureDateTime": "2026-08-25T10:00",
      "sunAzimuthDegrees": 132.0,
      "sunExposureScore": 85.0,
      "sunExposureSummary": "Buena orientacion solar: la ruta evita tramos largos con sol frontal.",
      "visualOrientationScore": 82.0,
      "orientationScore": 83.8,
      "predominantSunPosition": "LEFT",
      "recommendedViewingSide": "RIGHT",
      "orientationFavorableReason": "En esta variante el sol queda principalmente a la izquierda, con mejores vistas estimadas por el lado derecha y sin tramos largos claramente frontales.",
      "frontalSunLegs": [],
      "legOrientations": [
        {
          "fromName": "GCLP",
          "toName": "Maspalomas",
          "distanceKm": 27.4,
          "aircraftBearingDegrees": 221.0,
          "sunAzimuthDegrees": 132.0,
          "relativeSunAngleDegrees": -89.0,
          "sunPosition": "LEFT",
          "frontalSunPenalty": 0.0,
          "recommendedViewingSide": "RIGHT",
          "viewingQualityScore": 82.0,
          "explanation": "sol por la izquierda, vista recomendada por derecha, penalizacion frontal 0.0, calidad visual 82.0."
        }
      ],
      "estimatedTimeMinutes": 40.0,
      "estimatedTimeHours": 0.53,
      "routeDurationCategory": "GOOD_FIT",
      "estimatedFuelLiters": 18.1,
      "fuelPricePerLiter": 2.3,
      "fuelPriceSource": "MANUAL",
      "fuelPriceIsMock": false,
      "fuelTypeUsed": "AVGAS_100LL",
      "fuelPriceAirportCode": "GCLP",
      "estimatedCost": 41.63,
      "totalScore": 88.2,
      "weatherScore": 80.0,
      "weatherProvider": "mock",
      "weatherIsMock": true,
      "windKmh": 12.0,
      "cloudCoverPercent": 35.0,
      "precipitationProbability": 5.0,
      "visibilityKm": 30.0,
      "temperatureCelsius": 23.0,
      "routeWeatherSummary": {
        "averageWindKmh": 14.0,
        "maxWindKmh": 18.0,
        "averageCloudCoverPercent": 42.0,
        "maxPrecipitationProbability": 15.0,
        "minVisibilityKm": 18.0,
        "averageTemperatureCelsius": 23.5,
        "weatherScore": 80.0,
        "provider": "mock",
        "isMock": true
      },
      "aviationWeather": {
        "provider": "AviationWeather.gov",
        "sourceUrl": "https://aviationweather.gov/data/api/",
        "operationalUseAllowed": false,
        "airports": [
          {
            "airportCode": "GCLP",
            "airportName": "Gran Canaria",
            "distanceFromRouteKm": 0.0,
            "metar": {
              "rawText": "METAR GCLP 271130Z 02006KT 9999 FEW025 26/23 Q1018",
              "observedAt": "2026-09-27T11:30:00Z",
              "ageMinutes": 30,
              "flightCategory": "VFR",
              "windSpeedKt": 6
            },
            "tafAvailable": true,
            "taf": {
              "rawText": "TAF GCLP 271000Z 2710/2809 04004KT CAVOK",
              "issuedAt": "2026-09-27T10:00:00Z",
              "ageMinutes": 120
            },
            "warnings": []
          }
        ],
        "warnings": []
      },
      "scoreBreakdown": {
        "weatherScore": 80.0,
        "timeFitScore": 100.0,
        "preferenceScore": 100.0,
        "scenicScore": 88.0,
        "visualOrientationScore": 83.8,
        "costScore": 100.0,
        "totalScore": 88.2
      },
      "explanation": "Esta ruta aprovecha bien el tiempo disponible...",
      "warnings": [
        "La meteorologia usada es simulada/mock"
      ]
    }
  ],
  "warnings": [],
  "debugInfo": {
    "generatedCandidateRoutes": 210,
    "discardedByTimeRoutes": 0,
    "recommendedRoutes": 5,
    "aviationWeatherAirports": 5,
    "aviationWeatherWarnings": 0
  }
}
```

### POST /api/recommendations/debug

Endpoint de diagnostico para desarrollo. Esta desactivado por defecto (responde 404); se activa con `flight-discovery.debug-endpoint-enabled=true`, por ejemplo `mvn spring-boot:run -Dspring-boot.run.arguments=--flight-discovery.debug-endpoint-enabled=true`. Devuelve la request recibida, `plannedDepartureDateTime`, proveedor meteorologico usado, puntos consultados para weather, resumenes METAR/TAF consultados, avion resuelto, fuel usado, precio usado, origen del precio, tiempo util disponible, objetivo temporal, numero de waypoints compatibles, candidatas generadas, descartes, candidatas puntuadas y recomendaciones finales.

Campos destacados:

- `usefulAvailableTimeMinutes`: tiempo disponible despues de reserva y margen de seguridad. Es la base para decidir si una ruta cabe y para orientar el encaje temporal sin forzar duraciones artificiales.
- `weatherLookupPoints`: puntos de salida/intermedios usados para el resumen meteorologico multi-punto.
- `aviationWeatherSummaries`: METAR/TAF por recomendacion, con aeropuertos consultados, raw text, campos estructurados, edad del dato y warnings.
- `fuelTypeUsed`, `fuelPriceUsed`, `fuelPriceSource`, `fuelPriceIsMock`, `fuelPriceAirportCode`: diagnostico del precio final usado para estimar coste.
- `candidates`: candidatas evaluadas y descartadas, con `totalScore`, `timeFitScore`, `costScore`, fase de descarte y motivo cuando aplica.
- `discards`: descartes por generacion, filtro de tiempo, similitud o seleccion final.
- `recommendations`: recomendaciones finales.

## Calculos Actuales

- Distancia: Haversine desde el aeropuerto de salida, pasando por waypoints y cerrando de vuelta al aeropuerto.
- Tiempo base: distancia / velocidad de crucero, expresado en minutos.
- Tiempo escenico: minutos adicionales explicitos de observacion local sobre puntos de alto interes visual, con limites conservadores por ruta y por waypoint.
- Tiempo estimado: tiempo base + tiempo escenico.
- `flightPath`: trayectoria dibujable para el mapa. Incluye aeropuerto, waypoints, regreso y puntos intermedios de orbita cuando hay observacion escenica.
- La animacion del avion en frontend interpola posicion sobre `flightPath` segun `estimatedTimeMinutes`; es una representacion visual aproximada, no tracking real.
- `sightseeingManeuvers`: zonas de observacion sugeridas, con waypoint, duracion, radio orientativo y una descripcion no imperativa (no son instrucciones de maniobra).
- `plannedDepartureDateTime`: fecha y hora local prevista de salida, opcional, en formato `yyyy-MM-ddTHH:mm`. Si no se envia, el backend usa la fecha/hora actual. Se interpreta como hora local de Canarias (Atlantic/Canary) y se usa para calcular la posicion astronomica real del sol (azimut y altura, con commons-suncalc) en el aeropuerto de salida y comparar la orientacion de cada tramo. Con el sol bajo el horizonte la orientacion se trata como luz baja.
- `sunExposureScore`: puntuacion aproximada de exposicion solar. Baja gradualmente cuando una parte significativa de la ruta queda con el sol de frente.
- `legOrientations`: analisis por tramo con rumbo del avion, azimut solar, angulo relativo, posicion del sol (`FRONT`, `BEHIND`, `LEFT`, `RIGHT`), penalizacion frontal y lado recomendado de vistas cuando se puede inferir.
- `visualOrientationScore` y `orientationScore`: puntuaciones graduales de calidad visual/orientacion. `orientationScore` combina exposicion solar y lado visual recomendado, y entra en el `totalScore` con peso limitado para no dominar meteorologia, tiempo, interes visual ni coste.
- `predominantSunPosition`, `recommendedViewingSide`, `frontalSunLegs` y `orientationFavorableReason`: resumen explicable de la orientacion de la ruta.
- Combustible: tiempo en horas * consumo por hora.
- Coste: combustible estimado * precio por litro.
- `usefulAvailableTimeMinutes`: tiempo disponible menos reserva recomendada del avion y margen de seguridad.
- `targetDurationMinutes`: referencia interna para `timeFitScore`. Se calcula como `usefulAvailableTimeMinutes * 0.85`, pero la seleccion final puede preferir rutas locales mas cortas si son recreativamente mas coherentes.
- Generacion dinamica (`RouteCandidateGenerator`): busqueda en haz (beam search) sobre los waypoints visuales. Amplia caminos desde el aeropuerto hasta 8 waypoints; en cada nivel conserva los 160 caminos mas prometedores repartidos por 8 sectores alrededor del aeropuerto. Trabaja con matrices de distancias y rumbos precalculadas, por eso tarda del orden de 100-600 ms.
- Coherencia geografica: una ampliacion solo es valida si puede volver al aeropuerto dentro del limite de tiempo, no gira mas de 150 grados (sin idas y vueltas sobre el mismo tramo), no cruza su propio recorrido, no pasa un tramo largo por encima del aeropuerto y no separa menos de 3 km dos puntos. Al cerrar la ruta se exige que el regreso no cruce el recorrido y que la tortuosidad (distancia / perimetro de la envolvente) no supere 1,35.
- Islas por coordenadas: la isla de cada waypoint y del aeropuerto se calcula con `CanaryIsland`, no con etiquetas fijas. Asi, saliendo de Tenerife, el Teide o Anaga son puntos locales (antes se trataban como "otra isla" y quedaban fuera).
- Valoracion de candidatas: encaje con el tiempo util (incluido el tiempo de observacion que se anadira despues), interes visual y preferencia, con los mismos pesos que el `totalScore`.
- Rutas entre islas automaticas: si la isla no ofrece al menos 3 rutas distintas que usen el 70% del tiempo util (o el usuario pide `inter-island`), se repite la busqueda con waypoints de otras islas (los del catalogo para ese aeropuerto o a menos de 150 km). Entonces no se penalizan y reciben la mitad de las plazas de candidatas.
- Diversidad (MMR): el generador elige hasta 60 candidatas equilibrando puntuacion y parecido con las ya elegidas, y descarta las casi iguales (similitud >= 0,62). Cada una se devuelve tambien en sentido inverso para que la orientacion solar decida el mejor.
- Meteorologia por ruta recomendada: ademas del valor meteorologico representativo usado por el scoring, se calcula `routeWeatherSummary` consultando hasta 3 puntos: aeropuerto de salida, primer waypoint como waypoint principal y ultimo waypoint antes de volver. Si hay waypoints repetidos o menos puntos disponibles, se reducen las consultas.
- `routeWeatherSummary`: agrega viento medio y maximo, nubosidad media, probabilidad maxima de precipitacion, visibilidad minima, temperatura media, `weatherScore`, `provider` e `isMock`.
- `weatherScore`: se calcula desde el resumen de ruta multi-punto. Penaliza viento alto, precipitacion alta, nubosidad muy alta y visibilidad baja, y siempre se limita a 0-100.
- La capa meteorologica temporal del frontend no cambia el scoring. Sirve para explorar condiciones estimadas alrededor de `plannedDepartureDateTime` y diferencia visualmente forecast Open-Meteo, datos mock, radar RainViewer real reciente y METAR/TAF aeronautico.
- METAR/TAF: se consulta mediante AviationWeather.gov para aeropuerto de salida y aeropuertos cercanos/relevantes. Se muestra como informacion aeronautica separada con cache, raw text, estructura util y edad del dato. No modifica `weatherScore`.
- Scoring: combina `weatherScore`, `timeFitScore`, `preferenceScore`, interes visual, calidad visual/orientacion y coste. Las rutas `inter-island` reciben una penalizacion salvo preferencia explicita o cuando el generador las justifica porque la isla no aprovecha el tiempo.
- `timeFitScore`: puntua mejor las rutas cercanas a `targetDurationMinutes`, permite rutas hasta el 125% del tiempo util y descarta el encaje temporal por encima de ese margen.
- Penalizacion de rutas demasiado cortas: si `preference` no es `short`, las rutas por debajo del 40% del tiempo util penalizan mucho y las de 40%-60% penalizan moderadamente. Si `preference` es `short`, esas rutas no se penalizan por duracion.
- `routeDurationCategory`: clasifica cada recomendacion como `TOO_SHORT`, `SHORT`, `GOOD_FIT`, `LONG`, `SLIGHTLY_OVER_TIME` o `TOO_LONG` segun la proporcion entre `estimatedTimeMinutes` y `usefulAvailableTimeMinutes`.
- Seleccion final (`RecommendationSelectionService`, MMR): primero rutas que aprovechan el tiempo (GOOD_FIT, LONG, SLIGHTLY_OVER_TIME), despues cortas y solo al final demasiado cortas. Nunca dos rutas casi iguales (ni una ruta y su sentido inverso). Un waypoint aparece en 2 recomendaciones como maximo mientras haya alternativas, 3 si faltan, y 4 solo para no recurrir a rutas que no aprovechan el tiempo.
- Aviso de catalogo: si ninguna ruta llega al 65% del tiempo util (por ejemplo 4 horas saliendo de Tenerife), la respuesta lo dice en lugar de ocultarlo.
- Tolerancia de tiempo: por defecto se permiten rutas hasta 125% del tiempo util; por encima se descartan. Se configura con `flight-discovery.engine.max-overrun-ratio` en `application.properties`, igual que el resto de parametros y pesos del motor.
- Explicacion: indica si la ruta aprovecha poco, bien o demasiado el tiempo disponible, y muestra los minutos de observacion escenica local cuando se han anadido. La geometria operativa aparece en `flightPath`.

## Datos Mock

El catalogo esta en ficheros JSON en `src/main/resources/catalog/` y se carga y valida al arrancar (`CatalogLoader`):

| Fichero | Contenido |
|---|---|
| `airports.json` | aeropuertos: codigo ICAO, nombre, latitud, longitud |
| `aircraft.json` | perfiles de avion: velocidad, consumo, combustible, autonomia, reserva |
| `waypoints.json` | puntos visuales: coordenadas, etiquetas de paisaje, `scenicValue` (0-100), aeropuertos compatibles y orientacion de vista opcional |
| `fuel-prices.json` | precios por defecto por tipo de combustible y precios por aeropuerto |
| `routes.json` | rutas predefinidas |

Para anadir o corregir datos basta con editar esos ficheros y reiniciar. Si hay datos incoherentes (codigos repetidos, coordenadas fuera de rango, `scenicValue` fuera de 0-100, referencias a aeropuertos inexistentes, valores negativos...) la aplicacion no arranca y el error lista todos los problemas. La isla de cada punto se calcula por coordenadas, no hace falta indicarla.

El catalogo incluye:

- aeropuertos
- aviones
- rutas predefinidas
- waypoints visuales para rutas generadas
- precios de combustible
- precios mock por aeropuerto y tipo de combustible (`GCLP`, `GCTS`, `GCXO`; `AVGAS_100LL`, `JET_A1`, `MOGAS`)
- meteorologia simulada por defecto; opcionalmente Open-Meteo con `weather.provider=open-meteo`
- METAR/TAF real via AviationWeather.gov para aeropuertos soportados por la fuente
- radar de precipitacion RainViewer solo como capa real reciente en el mapa cuando hay frame temporal compatible

No hay base de datos. Las integraciones externas actuales son Open-Meteo y AviationWeather.gov.

## Limitaciones Actuales

- Sin OpenAIP ni PostGIS.
- Sin persistencia.
- Sin restricciones reales de espacio aereo.
- Sin validacion aeronautica profesional.
- Sin navegacion ni planificacion operacional.
- Catalogo pequeno de aeropuertos, aviones y rutas predefinidas. El catalogo mock de waypoints visuales de Gran Canaria es mas amplio para generar variedad desde GCLP, pero sigue siendo orientativo.
- Meteorologia mock por defecto; Open-Meteo es opcional y no debe usarse como fuente aeronautica operacional. La visualizacion meteorologica del mapa es forecast/interpolacion salvo cuando se indique explicitamente radar RainViewer reciente. METAR/TAF se muestra como informacion aeroportuaria, pero Flight Discovery no es una herramienta oficial de planificacion. Precios por aeropuerto simulados/mock salvo precio manual del usuario.

## Proximos Pasos

Ver [docs/todo.md](docs/todo.md).
