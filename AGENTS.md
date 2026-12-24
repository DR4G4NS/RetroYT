# RetroYT · Guía para cambios en el reproductor Android

## Contratos del reproductor

- Trabaja desde la raíz con el wrapper, JDK 21 y el SDK y NDK fijados en Gradle. La aplicación usa vistas XML, Fragments, ViewBinding, Koin y Media3. Mantén las consultas en los repositorios y la composición de dependencias en MainModule.
- Una pista es distinta de una entrada de cola. Al modificar la cola prueba pistas locales, streaming, una canción repetida y una Jam con permisos limitados. Cambiar de portada a vídeo o abrir letras debe conservar posición, selección y estado de reproducción.
- Al tocar el servicio, verifica bloqueo de pantalla, pérdida del foco de audio, desconexión de auriculares, notificación y Android Auto. Elimina suscripciones al destruir la vista. Mantén MediaStore, red, carátulas y escrituras Room fuera del hilo principal.
- Antes de tocar Liquid Glass consulta `docs/LIQUID_GLASS_SPEC.md`. Revisa retrato, paisaje, interfaz pequeña, tema oscuro y contraste. Un cambio de esquema en RetroDatabase exige migración registrada y prueba de biblioteca existente. Nunca uses la colección personal para demostrar el resultado.
- Conserva el identificador público de la aplicación, el crédito del proyecto original, su licencia y las fuentes correspondientes de las dependencias incluidas. Revisa los avisos si cambia una dependencia.

## Verificación local

Ejecuta primero la clase afectada con `./gradlew :app:testNormalDebugUnitTest --tests '*NombreDeLaClase*'`, sustituyendo el nombre. Antes de integrar prueba `./gradlew lint :app:testNormalDebugUnitTest :app:assembleNormalRelease`. En Windows usa `.\gradlew.bat`. Para distribución comprueba además `docs/SOURCE_DISTRIBUTION.md` y el certificado de firma. Una compilación de desarrollo no acredita una versión estable.

## Alcance de cada contribución

- Trabaja sobre el estado real del repositorio. Lee las instrucciones del módulo, revisa `git status --short` y conserva cualquier trabajo ajeno. Antes de editar, escribe qué cambia para la persona usuaria, qué debe seguir igual y cómo reproducir el problema.
- Limita cada PR a un comportamiento verificable y reversible. Como guía, si el cambio supera 300 líneas de lógica escritas a mano o cruza más de dos módulos, identifica cortes independientes. Si dividirlo rompe el contrato entre módulos, explica por qué deben viajar juntos. Cuenta pruebas, traducciones y código generado por separado.
- Separa las actualizaciones de dependencias, movimientos de archivos y reformateos generales. Prefiere ampliar un punto de extensión existente. Evita crear una capa de abstracción para un único caso o añadir otra responsabilidad a un archivo grande.
- Sigue la llamada desde la entrada hasta los datos y de vuelta a la interfaz. Anota consumidores, valores por defecto, permisos, persistencia y tareas concurrentes afectados. Revisa al menos un flujo vecino que comparte el mismo estado.
- Para corregir un fallo, reproduce el caso antes y añade una prueba que falle por la causa correcta. Verifica el camino esperado, una interrupción o error y la recuperación. No rebajes aserciones, ignores pruebas ni desactives controles para conseguir una ejecución verde.
- Si cambia un formato persistente, prueba la actualización desde datos de una versión anterior y conserva una salida segura para volver atrás. Distingue un cambio compatible de uno que exige migración.

## Antes de integrar

Revisa el diff completo y ejecuta `git diff --check`, también con `--cached` si hay cambios preparados. Mantén fuera claves de firma, datos de uso, credenciales, logs privados y salidas de compilación. Usa datos de prueba inventados y acotados. No registres tokens ni enlaces firmados.

En el PR deja una lista breve de los archivos o contratos afectados, la regresión que cubre cada prueba, los comandos y resultados reales, las plataformas pendientes de verificar y cómo deshacer el cambio. Si falla una comprobación requerida, documenta la causa y resuélvela antes de integrar. No publiques un binario desde una rama de contribución.
