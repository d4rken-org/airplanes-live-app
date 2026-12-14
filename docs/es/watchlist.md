---
title: Lista de seguimiento y alertas
description: "Sigue aeronaves, vuelos, códigos squawk y áreas, y recibe una notificación cuando aparezcan."
permalink: /es/watchlist
translation_key: watchlist
lang: es
source_hash: 26c93039e7a29140
---
# Lista de seguimiento y alertas
{: #watchlist }

Un seguimiento vigila algo por ti: una aeronave, un vuelo, un código squawk o un área. La lista de seguimiento del servidor comprueba tus seguimientos, y la pestaña **Seguimiento** muestra cada uno con lo que encontró la última comprobación. Activa la notificación de un seguimiento y la app te avisará cuando aparezca.

## Añadir un seguimiento
{: #add }

<a class="guide-shot" href="/assets/images/watchlist/add-watch.webp"><img src="/assets/images/watchlist/add-watch.webp" width="540" height="1200" loading="lazy" alt="El diálogo para añadir un seguimiento, con los cuatro tipos"></a>

Toca el botón **+** en la pestaña Seguimiento y elige un tipo:

- **Aeronave (código hex)**: una aeronave por su código hex, la dirección ICAO de 24 bits, como `3C6589`. También puedes tocar **Añadir a lista de seguimiento** en los detalles de una aeronave en el mapa.
- **Vuelo (indicativo)**: un vuelo por el indicativo que emite, como `DLH400`.
- **Código de transpondedor (SQUAWK)**: cualquier aeronave que transmita un código squawk, como `7700` para emergencias.
- **Ubicación (radio)**: aeronaves cerca de un lugar, ver más abajo.

Cada seguimiento puede tener una nota, para que recuerdes por qué lo añadiste.

Los seguimientos de squawk y de ubicación forman parte del plan Pro. Consulta [Gratis y Pro](/es/getting-started#free-and-pro).

### Seguimientos de ubicación
{: #location }

Un seguimiento de ubicación cuenta las aeronaves dentro de un radio alrededor de un punto. Introduce coordenadas o el nombre de un lugar y toca **Resolver**, o toca **Usar mi ubicación**. Después ponle una etiqueta y elige el radio. El radio mínimo es de 2 km; el máximo depende de tu plan.

Para contar solo las aeronaves a ciertas altitudes, rellena **Mín.**, **Máx.** o ambos en **Altitud**. Un campo vacío muestra "Sin límite" y no pone ninguno. Las altitudes van de 0 a 60.000 ft y usan tus **Unidades de aeronave**: metros con Métrico, pies en los demás casos.

También puedes mantener pulsado el mapa para seguir el área alrededor de ese punto. Con **Resaltar seguidas** activado, el mapa muestra el área de cada seguimiento de ubicación con su etiqueta: toca el punto de su centro o la etiqueta para abrir los detalles del seguimiento, o mantén pulsado el punto para cambiar el área. Si el punto está sobre un aeropuerto, al tocarlo se abre el aeropuerto; toca la etiqueta para abrir el seguimiento. Si más tarde cambias el área o el rango de altitud, por ejemplo con **Editar** en la sección **Área** de los detalles del seguimiento, se recalculan los últimos 7 días y se descarta el historial anterior. Mientras la app espera el nuevo historial, **Actividad, últimos 7 días** muestra "Recalculando los últimos 7 días…".

## Recibir notificaciones
{: #notifications }

Las notificaciones están desactivadas en un seguimiento nuevo. Abre el seguimiento y toca **Notificar: desactivado** para cambiarlo a **Notificar: activado**.

Recibes una notificación cuando un seguimiento pasa de no encontrar nada a encontrar algo: se detecta una aeronave, un indicativo está en el aire, se transmite un código squawk o aparecen aeronaves en tu área. La notificación solo se repite si el seguimiento no ha visto nada entre medias. Si algo ya coincide la primera vez que se comprueba el seguimiento, esa primera coincidencia no genera aviso.

Una alerta muestra el tipo, la matrícula, la altitud y la velocidad de la aeronave cuando se conocen, y una foto con el nombre de su fotógrafo cuando la hay. Si la alerta identifica una aeronave, toca la alerta para abrir el mapa en esa aeronave.

Cuando llegan muchas alertas a la vez, la app muestra unas cuantas y resume el resto como "Alertas de seguimiento perdidas". Toca el resumen para abrir la Lista de seguimiento.

Las alertas usan el grupo de canales de notificaciones "Alertas de lista de seguimiento", con un canal por tipo de seguimiento: "Alertas de aeronave", "Alertas de indicativo", "Alertas de ubicación" y "Alertas de squawk". El resumen usa el canal "Alertas perdidas". Android debe permitir las notificaciones de la app. Consulta [No recibo alertas](/es/faq#no-alerts).

## Con qué frecuencia se sincroniza la app
{: #interval }

El servidor comprueba tus seguimientos, no la app. La app obtiene los resultados en segundo plano cuando tiene conexión a la red, y es entonces cuando llegan tus alertas. Elige la frecuencia en **Configuración** › **General** › **Sincronización en segundo plano**:

- **Rápida**: aproximadamente cada 15 minutos. Consume más batería. Solo con Pro.
- **Equilibrada**: aproximadamente cada hora.
- **Lenta**: aproximadamente cada 6 horas. Ahorra batería, pero las alertas llegan con retraso.

Hasta que elijas un nivel, Pro usa **Rápida** y Gratis usa **Equilibrada**.

La app también se sincroniza al abrir la Lista de seguimiento si la última sincronización tiene más de 15 minutos. Desliza la lista hacia abajo para sincronizar al instante.

Un seguimiento que el servidor aún no ha asumido muestra "Esperando al servidor". Si la lista de seguimiento del servidor no está disponible, la Lista de seguimiento muestra "Los seguimientos no se vigilan en este momento". La vigilancia se reanuda en cuanto la app llega al servidor.

## Detalles del seguimiento
{: #details }

Toca un seguimiento para ver:

- **Aeronaves coincidentes**: lo que encontró la última comprobación. Toca una para ver sus detalles.
- **Actividad, últimos 7 días**: una cuadrícula por horas de cuándo el seguimiento vio algo.
- **Máximo de aeronaves por hora, 30 días**: en los seguimientos de squawk y de ubicación, una columna por día con el máximo de aeronaves que contó el servidor en una hora de ese día. Encima del gráfico aparece la hora más activa de los 30 días.
- **Área**: en los seguimientos de ubicación, el centro, el radio y el rango de altitud. Toca **Editar** para cambiarlos.

En un seguimiento de ubicación, toca una hora en **Actividad, últimos 7 días** y luego **Mapa** en la tarjeta de la hora. El mapa se abre en pausa a esa hora y reproduce todas las aeronaves que volaron dentro del círculo del seguimiento. Pasa a los demás días de los últimos 7 días con **Día anterior** y **Día siguiente**. Un chip **Solo aeronaves en vuelo** debajo de la barra de fecha te recuerda que las aeronaves estacionadas en el área no se reproducen. Toca una aeronave para resaltarla y luego **Vuelo completo** muestra su vuelo entero, también fuera del círculo. Atrás vuelve a la reproducción del área en el mismo momento. Salvo la aeronave resaltada, cada aeronave muestra solo los últimos 20 minutos de su trayectoria. **Todo el día** en el menú ⋮ (**Más opciones de reproducción**) carga el resto del día y muestra todas las trayectorias de todo el día. La reproducción del área forma parte del plan Pro. Consulta [Gratis y Pro](/es/getting-started#free-and-pro).

El menú **Más** tiene **Editar nota**, **Editar área** para los seguimientos de ubicación y **Eliminar seguimiento**.

## Límites
{: #limits }

El plan gratuito comprueba un número limitado de seguimientos, que se muestra como "X de Y seguimientos gratuitos usados". Los seguimientos que superan el límite se quedan en tu lista como "No comprobado, por encima de tu límite". Se comprueban los primeros seguimientos que añadiste. Pro los comprueba todos.
