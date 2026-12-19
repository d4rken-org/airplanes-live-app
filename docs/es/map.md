---
title: Mapa
description: "Usa el mapa en directo: detalles de aeronaves, etiquetas y filtros, seguir una aeronave, reproducir el historial y la vista AR."
permalink: /es/map
translation_key: map
lang: es
source_hash: 13733421537f972d
---
# Mapa
{: #map }

El mapa muestra las aeronaves que airplanes.live recibe en este momento. Con el zoom alejado, la app muestra solo una parte de las aeronaves visibles y lo indica ("Mostrando X de Y aeronaves. Acerca el zoom para ver más."). Acerca el zoom para verlas todas.

Los botones del borde del mapa:

- **Controles del mapa**: opciones de visualización y de etiquetas, ver más abajo.
- **Lista de aeronaves**: una lista de las aeronaves visibles. Fíltrala por texto, por aeronaves **Seguidas**, por **Militar**, **Categoría** y **Seleccionadas y fijadas**, y ordénala por indicativo, tipo, altitud o velocidad. Consulta los filtros más abajo.
- **Mi ubicación**: mueve el mapa hasta donde estás. La primera vez, la app te pide tu ubicación aproximada.
- **Vista AR**: consulta [Vista AR](#ar-view). Solo aparece en dispositivos con los sensores de movimiento necesarios.
- **Pantalla completa**: el mapa ocupa toda la pantalla.

## Detalles de la aeronave
{: #aircraft-details }

Toca una aeronave para abrir sus detalles: ruta (origen y destino), matrícula, código hex, modelo, operador, país, altitud, velocidad, squawk y más, con una foto de Planespotters.net cuando la hay. Un aviso alerta de los códigos squawk de emergencia 7500, 7600 y 7700. Toca la ⓘ junto al título de una sección, como **Aeronave** o **Datos de vuelo**, para ver qué significan sus términos.

<a class="guide-shot" href="/assets/images/map/aircraft-details.webp"><img src="/assets/images/map/aircraft-details.webp" width="540" height="1200" loading="lazy" alt="Detalles de una aeronave en el mapa, con sus datos de vuelo y su recorrido reciente"></a>

Desde los detalles puedes:

- **Seguir** la aeronave, para que el mapa la mantenga a la vista, hasta que toques **Dejar de seguir**.
- **Añadir a lista de seguimiento**. Cambia el nuevo seguimiento a **Notificar: activado** para recibir una alerta cuando la aeronave vuelva a ser detectada. Consulta [Lista de seguimiento y alertas](/es/watchlist).
- Compartir un enlace a la aeronave en globe.airplanes.live.
- Abrir su **Historial**, ver más abajo.

**Vuelos recientes** muestra los últimos 3 vuelos de la aeronave, del más reciente al más antiguo, y **Todos los vuelos** abre todos los vuelos de los últimos 7 días, agrupados por día. Toca un vuelo en **Vuelos recientes** o **Todos los vuelos** para abrir su **Historial**. Si la aeronave está en el aire, su vuelo actual aparece arriba y solo muestra lo que se vio: el aeropuerto de salida solo si se vio el despegue, y ningún destino hasta que termina el vuelo. Cada fila muestra los códigos de aeropuerto de un despegue o aterrizaje que se vio, «cerca de» y un código cuando la aeronave solo se vio cerca de ese aeropuerto, y «?» cuando no se conoce ningún aeropuerto. Si no se vio el despegue o el aterrizaje, **Visto** aparece delante de las horas, y las horas y la duración solo abarcan la parte que se vio. «+1» marca un aterrizaje al día siguiente, y **Historial anterior no conservado**, un vuelo que empezó antes de los 7 días conservados. Las horas están en la zona horaria de tu teléfono. La lista forma parte del plan Pro, consulta [Gratis y Pro](/es/getting-started#free-and-pro). En el plan gratuito, la sección muestra bloqueado cuántos vuelos hubo en los últimos 7 días. Tócalo para abrir la pantalla de mejora.

## Controles del mapa
{: #map-controls }

<a class="guide-shot" href="/assets/images/map/map-controls.webp"><img src="/assets/images/map/map-controls.webp" width="540" height="1200" loading="lazy" alt="Los controles del mapa con opciones de visualización y de etiquetas"></a>

**Leyenda del mapa**, arriba del todo, explica los colores y símbolos del mapa: los colores de altitud, el icono de las aeronaves de tipo desconocido, las insignias de militares y seguidas, la trayectoria recorrida, la trayectoria prevista, la línea discontinua sobre un tramo sin recepción y las áreas que sigues. Cuando el mapa en directo muestra la capa **Viento**, también explica las barbas de viento, el nivel que muestran y los colores de la corriente en chorro. Cuando el mapa en directo muestra la capa **SIGMET**, la leyenda también enumera los colores de cada fenómeno.

**Pantalla**

- **Todas las trayectorias**: muestra el recorrido reciente de cada aeronave.
- **Predecir la ruta de vuelo**: dibuja una línea de puntos desde la aeronave seleccionada hacia su destino, por donde fueron los vuelos anteriores con este indicativo o, si no, directa al aeropuerto de destino. Solo aparece mientras la aeronave está en el aire y va en esa dirección, y no en el historial. Puede ser incorrecta. Forma parte del plan Pro, consulta [Gratis y Pro](/es/getting-started#free-and-pro). En el plan gratuito aparece bloqueada y muestra **PRO**. Tócala para abrir la pantalla de mejora.
- **Resaltar militares**: marca las aeronaves militares con una insignia.
- **Resaltar seguidas**: marca con una insignia las aeronaves que coinciden con tus seguimientos y resalta el contorno de las áreas que sigues con sus etiquetas.

**Etiquetas**

- **Indicativo** (o el código hex si la aeronave no envía ninguno), **Tipo de aeronave**, **Altitud**, **Velocidad**, **Bandera del país**, **Matrícula** y **Aerolínea** eligen lo que muestran las etiquetas. Cada una se activa o desactiva por separado; en una instalación nueva todas empiezan desactivadas.
- **Bandera del país**, **Matrícula** y **Aerolínea** forman parte del plan Pro. Consulta [Gratis y Pro](/es/getting-started#free-and-pro). Una vez que la app ha cargado tu acceso actual, estas opciones aparecen bloqueadas en el plan gratuito. Toca una para abrir la pantalla de mejora.
- La bandera del país donde está matriculada la aeronave va delante de la primera línea de la etiqueta. Las aeronaves sin una dirección ICAO asignada no tienen bandera. El nombre de la aerolínea va en su propia línea bajo el indicativo, acortado si es largo, y solo los vuelos de aerolínea lo tienen. La matrícula va en la línea del tipo de aeronave, como "A320 D-AIUA".
- Con todas desactivadas, el mapa no muestra etiquetas de aeronaves, y una aeronave que toques sigue mostrando su indicativo. Las etiquetas de las áreas que sigues dependen de **Resaltar seguidas**.

**Capas**

- Las capas muestran información meteorológica y del espacio aéreo sobre el mapa, como **Radar de lluvia** y **Espacio aéreo**. La sección muestra las capas que se ofrecen en este momento, y no están disponibles en todas partes. Algunas capas forman parte del plan Pro. Si una capa muestra **PRO**, al tocarla se abre la pantalla de mejora. Consulta [Gratis y Pro](/es/getting-started#free-and-pro).
- **Viento**: barbas de viento cuyo nivel sigue al zoom: FL340 con el mapa alejado, FL180 y FL100 sobre un país o una región, **Suelo** a nivel de ciudad. Una pequeña etiqueta arriba a la izquierda del mapa, donde aparecen los créditos del mapa, indica el nivel, por ejemplo "Viento FL340". Con el mapa alejado, un sombreado de colores muestra la corriente en chorro, la franja de los vientos más fuertes a FL340. El viento es una previsión, y **Leyenda del mapa** muestra la hora para la que es válida. No la uses para navegar.
- **SIGMET**: avisos meteorológicos oficiales para aeronaves, emitidos en todo el mundo por los servicios meteorológicos nacionales. Marcan áreas de tormentas, turbulencia, engelamiento, ceniza volcánica y otros fenómenos peligrosos, coloreadas según el fenómeno, y **Leyenda del mapa** indica los colores. Con el mapa acercado a una región, una etiqueta indica el fenómeno y los niveles de vuelo, a veces con un calificativo, por ejemplo "EMBD TS FL480" para tormentas embebidas hasta FL480. Cada aviso es válido durante unas horas. Los SIGMET forman parte del plan Pro. No los uses para navegar.
- **Opacidad del radar de lluvia** en **Configuración** › **Mapa** define cuánto cubre el radar de lluvia el mapa, y una vista previa muestra el resultado.

**Selección**

- **Selección múltiple**: al tocar aeronaves, se fijan en lugar de abrir sus detalles. Puedes fijar hasta 100 aeronaves. Toca la etiqueta "fijadas" para quitarlas.

Abajo, **Abrir en airplanes.live** abre la misma vista en globe.airplanes.live en tu navegador, y **Restablecer mapa** quita las aeronaves fijadas y la selección y aleja el zoom hasta mostrar el mundo entero.

**Filtros de la lista de aeronaves**

- **Militar**: oculta las aeronaves que no son militares. Las aeronaves seleccionadas y fijadas siguen visibles.
- **Categoría**: un menú con **Aviones**, **Helicópteros**, **Planeadores**, **Globos**, **Drones**, **Vehículos terrestres** y **Desconocido**; el mapa muestra solo los tipos elegidos. **Todas las categorías** desactiva este filtro. Las aeronaves seleccionadas y fijadas siguen visibles.
- **Seleccionadas y fijadas**: oculta todas las demás aeronaves. Primero selecciona o fija aeronaves.

Cada filtro activo aparece como una etiqueta en el mapa; toca la etiqueta para desactivar el filtro. Si ninguna aeronave coincide, **Borrar filtros** en la lista los desactiva todos. **Militar** y **Categoría** se mantienen al reiniciar la app; el filtro de texto y **Seguidas** se restablecen.

El estilo base del mapa se elige en **Configuración** › **Mapa** › **Estilo de mapa**. **Automático (claro u oscuro)** sigue el tema de la app. Los demás estilos forman parte del plan Pro. Consulta [Gratis y Pro](/es/getting-started#free-and-pro).

## Historial
{: #history }

**Historial** reproduce por dónde voló una aeronave durante los últimos 7 días. Avanza por los días con **Día anterior** y **Día siguiente**, arrastra el control **Hora del día** o toca **Reproducir** y elige una velocidad de reproducción.

Con aeronaves fijadas, el botón de la aeronave seleccionada dice **Historial +N fijadas** y reproduce las aeronaves fijadas junto con ella. Sin nada seleccionado, **Historial de N fijadas** en el mapa reproduce solo las fijadas. La aeronave seleccionada empieza resaltada. Toca otra aeronave para resaltarla en su lugar, o toca el mapa para quitar el resaltado. La aeronave resaltada muestra su trayectoria de todo el día, o del vuelo que muestra **Estadísticas** (ver abajo), con la parte aún no volada atenuada. Las demás aeronaves muestran solo los últimos 20 minutos de su trayectoria. En una reproducción con varias aeronaves, toca ⋮ (**Más opciones de reproducción**) junto a **Seguir** y activa **Todo el día** para ver todas las trayectorias de todo el día. Sin nada resaltado, cada trayectoria muestra sus colores de altitud; con una resaltada, las demás trayectorias se vuelven grises. El historial que se abre desde una alerta o desde una hora de un seguimiento de aeronave muestra solo esa aeronave.

El historial se carga hora a hora. Las partes del día que aún se están cargando aparecen rayadas en la línea de tiempo, y si la carga falla aparece un botón para reintentarlo. Con muchísimas aeronaves, las trayectorias se simplifican y aparece un chip **Trayectorias simplificadas** debajo de la barra de fecha. Toca un chip para ver qué significa.

Con una aeronave resaltada, **Estadísticas** en el menú ⋮ muestra en sus detalles gráficas de su altitud y su velocidad a lo largo del vuelo en el momento de la reproducción, y la línea de tiempo atenúa el resto del día. Los vuelos son los mismos que **Vuelos recientes** y **Todos los vuelos** muestran para la aeronave. Las gráficas abarcan todo el vuelo con unos minutos antes y después, también pasada la medianoche, donde el eje de tiempo muestra la fecha. Toca o arrastra una gráfica para mover la reproducción, también a la fecha anterior o siguiente; los cortes de recepción interrumpen las líneas y las altitudes desconocidas aparecen rayadas. **Reproducir** continúa en la fecha siguiente mientras dura el vuelo. Desliza los detalles hacia arriba para ver **Este vuelo**: **Despegue**, **Aterrizaje**, **Tiempo de vuelo**, **Distancia recorrida**, **Altitud máx.** y **Velocidad máx.** Un despegue o aterrizaje que no se vio muestra "No visto", un despegue anterior al historial conservado "Historial anterior no conservado" y el aterrizaje de un vuelo que sigue en el aire "En vuelo". **Tiempo de vuelo** solo aparece cuando se vieron ambos. **Distancia recorrida**, **Altitud máx.** y **Velocidad máx.** aparecen cuando se han cargado las posiciones del vuelo, y las partes aún no cargadas aparecen rayadas en las gráficas. Mientras la lista de vuelos no está disponible, **Estadísticas** indica "Los vuelos aún no están listos" o "No se pudieron cargar los vuelos", y el botón para reintentarlo vuelve a pedirla. La reproducción del área de un seguimiento de ubicación no tiene **Estadísticas**.

Para reproducir todas las aeronaves del área de un seguimiento de ubicación, consulta [Detalles del seguimiento](/es/watchlist#details).

El historial forma parte del plan Pro. Consulta [Gratis y Pro](/es/getting-started#free-and-pro).

## Seguir un área
{: #watch-area }

Mantén pulsado el mapa para seguir el área alrededor de ese punto. La app abre **Seguir esta área** con la ubicación ya rellenada. Con **Resaltar seguidas** activado, cada área que sigues muestra su etiqueta junto al punto de su centro, debajo si hay espacio. Toca el punto o la etiqueta para abrir los detalles del seguimiento, o mantén pulsado el punto para cambiar el área. Si el punto está sobre un aeropuerto, al tocarlo se abre el aeropuerto; toca la etiqueta para abrir el seguimiento. Los seguimientos de ubicación forman parte del plan Pro. Consulta [Lista de seguimiento y alertas](/es/watchlist#location).

## Vista AR
{: #ar-view }

La vista AR muestra la imagen de la cámara con etiquetas para las aeronaves en esa dirección. Necesita acceso a la cámara para mostrar el cielo y acceso a la ubicación para encontrar aeronaves cerca de ti. Toca una etiqueta para abrir esa aeronave en el mapa.

Usa el control de alcance para elegir hasta qué distancia mirar, de 1 a 50 NM. Pro permite un alcance mayor que Gratis.

Si las etiquetas aparecen en la dirección equivocada, tienes que calibrar la brújula: toca **Ayuda** en la vista AR y mueve el teléfono dibujando un 8. Consulta [Las etiquetas AR apuntan en la dirección equivocada](/es/faq#ar-calibration).
