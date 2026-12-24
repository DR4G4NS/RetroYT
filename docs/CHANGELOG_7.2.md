# Novedades de RetroYT 7.2

## 7.2.8-streaming · 11 de noviembre de 2026

Versión `10728`. Esta entrega aborda los fallos del reporte de RetroYT por prioridad
y adapta los cambios recientes del repositorio original. Las notas describen el
comportamiento implementado; la validación de compilación y dispositivo se registra
por separado y no se infiere de esta lista.

### Reproducción y cola

- «Quitar de esta playlist» aparece únicamente en la playlist local visible y
  conserva su identificador al abrir el menú; una búsqueda no modifica una lista oculta.
- La cola muestra **Ahora**, **A continuación** e **Historial** según el orden de
  reproducción efectivo. Reordenar, quitar y deshacer usan la identidad de cada
  entrada, conservando duplicados y la posición de la entrada restaurada.
- **Repetir todo** permite cargar páginas pendientes de playlists. La paginación
  conserva sus entradas repetidas y se separa de la continuación de radio.
- Cambiar entre portada, letras y video conserva el audio cuando la fuente es la
  misma. La restauración distingue una cola pendiente de lectura de una vaciada.
- «Ver video» de la canción actual conserva la cola. Otra canción ofrece una
  decisión explícita para reproducir ahora o añadir después.
- La radio pasa a fuentes públicas si falla el mix de la cuenta o no devuelve pistas.

### Inicio, búsqueda y biblioteca

- **Continúa escuchando** y **Selección rápida** ocupan el inicio de la pantalla.
  Cuando ya no hay sesión, la tarjeta ofrece reproducir de nuevo desde el historial.
  Al volver de música local recupera la cola retenida y su posición.
- Progreso, favorito, anterior, reproducir/pausar, siguiente y cola permanecen
  juntos en una zona fija, con Play centrado. Descargas, calidad, temporizador
  y Jam son acciones secundarias.
- Cambiar entre Inicio y Biblioteca conserva consulta, resultados y posición.
  El acceso a videos mantiene el filtro correspondiente.
- Los reintentos conservan la dirección y el cursor fallidos, sin borrar los
  resultados existentes. Las páginas vacías con continuación avanzan con un límite.
- Los favoritos del invitado confirman el guardado en el dispositivo. Las acciones
  pendientes de otras cuentas se conservan, también al cerrar y reabrir la app.
- La importación distingue completada, parcial y fallida, con opciones de reanudar
  o reiniciar. Reiniciar conserva la copia anterior hasta disponer del reemplazo.
- La persistencia conserva una copia recuperable y aparta los archivos dañados.
  Los cambios frecuentes de la biblioteca usan un archivo separado para evitar
  reescribir colecciones grandes en cada interacción; no se migra la biblioteca offline.

### Descargas y Jam

- La identidad de un trabajo MP3 incluye el motor: Fidelidad y Rápido pueden tener
  trabajos distintos al mismo bitrate. Las actualizaciones reconocen trabajos antiguos.
- Al consultar o añadir descargas se reconcilian el registro y WorkManager. Un
  trabajo interrumpido entre ambos registros recupera su identidad y sus archivos.
- Transferencia y conversión tienen presupuestos separados. Se reutilizan fases
  completadas después de reinicios; un archivo convertido parcialmente no se publica.
  La conversión dispone de hasta 30 minutos como trabajo en primer plano; si Android
  impide esa promoción, conserva una ejecución programada limitada a ocho minutos.
- Una actualización tardía del worker no revierte una cancelación. El gestor de
  videos ofrece cambiar la selección cuando Android concede acceso parcial.
- Jam distingue **Cargando audio**, **Reproduciendo** y **En pausa**, sin confundir
  la intención de reproducir con audio ya audible. El protocolo pasa a v3: ambos
  participantes deben actualizarse.
- El deslizador de Jam acepta teclado y TalkBack y confirma los saltos aceptados.
  Reintentar una página de búsqueda conserva los resultados y el cursor que falló.
- Se documenta el permiso de red local necesario antes de subir a target SDK 37.
  Esta entrega mantiene target SDK 36.

### Identidad y repositorio original

- «Para ti» muestra **Explorar RetroYT**. Acerca de incorpora a **DR4G4NS** como
  **RetroYT - Developer**, con accesos y descripción actualizados.
- README y changelog presentan RetroYT con sus créditos y licencia originales.
- Revisión de los siete commits de Retro Music Player hasta `a99a49421`:
  pantalla de bloqueo, retirada de canciones eliminadas, nombres como AC/DC y
  ajuste opcional de desplazamiento automático. Los arreglos ya presentes se
  conservan; el desplazamiento automático queda desactivado por defecto.
  Detalle y atribución en [UPSTREAM_SYNC.md](UPSTREAM_SYNC.md).

## Mejoras previas 7.2.3–7.2.7

Resumen acumulado de las revisiones anteriores, sin asignar fechas de publicación
no documentadas. La evidencia histórica se conserva en
[la especificación de Liquid Glass](LIQUID_GLASS_SPEC.md) y
las pruebas de streaming.

- Continuidad de portada y ambiente al minimizar, navegar y usar el gesto de atrás;
  correcciones de cápsulas, insets y cabeceras con Liquid Glass.
- Búsqueda de versiones y ediciones concretas; separación del descubrimiento musical
  y la búsqueda general, y conservación del orden del proveedor en radio.
- Recomendaciones y mixes de la cuenta, con administración de sincronización de
  favoritos y recuperación del consentimiento mediante ReVanced GmsCore.
- Jam con descubrimiento Wi-Fi, permisos del anfitrión, identidad de entradas,
  administración de participantes y búsqueda adaptable al teclado.
- Mayor transparencia de Liquid Glass, búsqueda de Jam en una vista propia y
  correcciones al rotar o ampliar la fuente.
- Portadas locales estables al pausar o cambiar aleatorio; correcciones del carrusel,
  del espacio bajo las barras y de las cápsulas flotantes.
- Metadatos sin una clave Last.fm obligatoria, configuración opcional de clave
  personal, inventario de licencias y preparación de publicaciones reproducibles.

---

## 7.2.0-streaming — historial

Entrega histórica sobre `c55b0d5` (7.1.0-streaming). Conserva la biblioteca local y la corrección original del cierre del slider en Android 16. Código GPLv3; no es una distribución oficial de Retro Music ni de YouTube.

### Interfaz de streaming

- Pantalla completa con **Descubrir** y **Biblioteca**; búsqueda, búsquedas recientes, categorías musicales y estados de carga, vacío y error.
- Minirreproductor persistente al navegar por Retro, con portada, título, intérprete, pausa, siguiente y progreso. Respeta navegación del sistema, recortes de pantalla y teclado. La última fuente elegida evita que los controles locales se superpongan al streaming.
- Reproductor completo nativo con portada centrada, contenido desplazable, posición/duración, búsqueda segura, anterior/siguiente, favoritos, repetición, aleatorio, calidad, temporizador y acceso al ecualizador del sistema cuando exista.
- Cola editable: reordenar, eliminar, reproducir una posición concreta, vaciar con confirmación y guardar como playlist. Las canciones repetidas en la cola se manejan por su posición. La cola admite hasta 100 canciones; al abrir colecciones mayores se avisa y se conserva la canción elegida dentro de esa ventana.
- Controles de reproducción en la notificación y pantalla bloqueada mediante Media3. Abrir la notificación lleva al reproductor completo. Una sesión compartida conecta las pantallas y evita crear un controlador por vista.
- Diseño adaptable a vertical/horizontal, márgenes simétricos, etiquetas accesibles y controles táctiles de al menos 48 dp. Recursos nuevos en español e inglés.

### Biblioteca y cuenta

- Favoritos, historial, búsquedas y playlists locales de streaming: crear, renombrar, eliminar y añadir/quitar canciones. Menús para reproducir después, añadir a cola, compartir y abrir el enlace original.
- Cola, posición, repetición y aleatorio persistidos. La restauración empieza **en pausa**, sin iniciar tráfico de audio al abrir la app.
- Puente de cuenta para **ReVanced GmsCore**: detección de instalación, selector de Android, consentimiento del proveedor, obtención y renovación de token y desconexión. Retro no pide contraseñas ni guarda tokens en archivos.
- Consulta de playlists de la cuenta mediante acceso de solo lectura. Importación explícita de las primeras 100 entradas de una playlist a la biblioteca de streaming para reproducirlas dentro de Retro. No modifica playlists de Google.
- Los errores de proveedor, sesión caducada, red o permisos aparecen en pantalla. La conexión de cuenta y la extracción de audio son rutas separadas: iniciar sesión no implica acceso Premium ni desbloquea canciones restringidas.

### Calidad de audio

| Modo | Selección |
| --- | --- |
| **Máxima** (predeterminado) | La mejor pista original compatible ofrecida por el extractor, según el bitrate informado por el extractor. |
| **Alta** | La mejor variante disponible hasta 160 kbps; si no existe, la menor disponible. |
| **Ahorro de datos** | La mejor variante disponible hasta 64 kbps; si no existe, la menor disponible. |
| **Automática** | Alta en conexión medida; Máxima en conexión no medida. Se evalúa al cargar la fuente. |

Se muestra el formato/codec y bitrate informado por la fuente. Se corrige la preferencia anterior por AAC/M4A aunque hubiera una pista original con mayor bitrate. No se recodifica ni se promete audio sin pérdida. Cambiar de calidad conserva cola y posición y vuelve a abrir la fuente; puede requerir un breve buffering. La disponibilidad depende de la canción y del proveedor.

### Optimización y estabilidad

- Pool HTTP compartido, cancelación real y tiempos máximos; cachés acotadas de búsquedas y metadatos de resolución, con caducidad y separación por calidad.
- Un acierto de caché no espera a que termine una búsqueda lenta. Se descartan los detalles de calidad de cargas antiguas.
- Los enlaces de audio se resuelven al cargar la pista; no se persisten enlaces firmados ni credenciales. Vaciar la caché de metadatos conserva favoritos y playlists.
- Lecturas y escrituras de biblioteca fuera del hilo principal, con exclusión mutua y reemplazo atómico. Recuperación de escrituras interrumpidas y límites de tamaño.
- Checkpoints de cola/posición en un archivo pequeño separado, evitando reescribir toda la colección cada 15 segundos. El checkpoint periódico solo funciona durante reproducción.
- El refresco visual de progreso se detiene cuando la pantalla está en segundo plano o no necesita actualizaciones. El temporizador pausa la reproducción al vencer.
- Gestión de foco de audio y desconexión de auriculares. La reproducción local y online se pausan mutuamente, también durante buffering.
- Las órdenes nuevas de pausa, cambio de fuente o cola invalidan restauraciones y preparaciones anteriores: una respuesta tardía no vuelve a reproducir una canción que ya se había descartado.
- Limpieza de portadas segura durante cambios de fuente, idioma y recreación de pantalla: reutiliza el gestor de imágenes existente y evita consultar una actividad destruida.
- Protección de duración desconocida, cero o negativa y descarte de gestos de búsqueda sobre una pista anterior. Se conserva el arreglo del error `Cannot coerce value to an empty range` reportado en Android 16.

### Propuestas del repositorio

Se implementaron **todos los cinco grupos seleccionados** en esta revisión:

1. **#2008 / #2000:** metadatos OPUS/M4A y valores de calidad inválidos. Lector común con respaldo Android, lectura asíncrona y caché en los 18 estilos locales y el diálogo de detalles. Las estimaciones llevan `≈` y lo desconocido se muestra como `—`.
2. **#1986 / #1955:** Historial y Más reproducidas se actualizan al borrar archivos, con estados vacíos correctos.
3. **#1999:** tarjetas de géneros centradas, portada recta y espacio útil para el nombre.
4. **#1972:** aviso correcto de canciones duplicadas; conserva identidad y orden al añadir a playlists.
5. **#2021:** sustitución correcta del nombre en la confirmación de borrado en chino simplificado.

Continúan las mejoras previas **#1966, #2045 y #2053**. La selección, evidencias y propuestas no elegidas están en PROPUESTAS_V2.md. Esto no equivale a implementar todas las incidencias abiertas del proyecto.

### Validación histórica

Los resultados finales, APK verificado, capturas y límites de la prueba se registran en VALIDACION_V2.md. El modo interno de fixtures de streaming existe únicamente en el tipo de compilación debug, permanece desactivado por defecto y no forma parte de release. Permiten probar Media3 real sin confundir esa prueba con acceso real a YouTube o a una cuenta de Google.
