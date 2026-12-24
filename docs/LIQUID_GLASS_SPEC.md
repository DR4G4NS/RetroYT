# Liquid Glass · especificación de referencia v8.1

La referencia v1 fue compilada y validada el **10 de octubre de 2026**. Esta
especificación describe el comportamiento que debe conservarse al mejorar el tema.
No es una propuesta de rediseño ni una promesa de equivalencia con el framework de
Apple: es un material implementado con Views, Material Components y gráficos
nativos de Android.

## 1. Referencia que se conserva

- Aplicación: `7.2.2-streaming`, `versionCode 10722`, Android mínimo API 24.
- Base Git anterior a estos cambios: `17109b619f2beae60e21008451419c1a516e9aa3`.
  Ese commit por sí solo **no** contiene este efecto.
- Commit de implementación de referencia:
  `4377f66d5a5fc82a6a8dda625f7717f0aaa9e024`. Permite consultar o comparar el
  estado validado aunque el tema evolucione después.
- APK Normal Release validado e instalado, SHA-256:
  `83895bdd479035b42c04244925f177d46e303d47fb61c591a10f80d9cdf93f9b`.
- [Manifiesto de archivos de referencia](liquid-glass-baseline.json): identificadores
  Git de los archivos que definen el material, su integración y sus pruebas.
  Se calculan con `git hash-object -- <ruta>`; no son hashes de los APK ni de los
  bytes CRLF de un editor. Sirven para identificar qué cambió, no para prohibir
  mejoras deliberadas.

Los archivos de `validation/` son evidencia local ignorada por Git. No se necesitan
para compilar y no sustituyen a las pruebas versionadas. No se publican capturas
del dispositivo, datos del perfil ni archivos de firma como parte de esta referencia.

## 2. Contrato visual

1. El material deja ver el fondo y conserva texto, iconos y portadas nítidos.
2. La refracción sigue los cuatro lados y las esquinas redondeadas. No debe quedar
   limitada a franjas superiores e inferiores.
3. El centro de la lente permanece sin desplazamiento cromático adicional. Puede
   conservar el desenfoque de fondo que precede al shader.
4. El prisma toma colores de píxeles reales del fondo. La separación RGB aumenta
   en zonas con contraste; un fondo uniforme no debe producir un arcoíris pintado.
5. Al aumentar la transparencia disminuyen el velo y el desenfoque, y aumentan
   de forma acotada la refracción, la dispersión y el ancho óptico del borde.
   El valor 100 no elimina todas las capas de legibilidad.
6. Las barras flotantes muestran contenido que continúa por detrás de ellas.
   No debe aparecer una franja opaca horizontal que termine el fondo en su borde,
   ni un salto brusco entre la imagen refractada de una fila y la fila real.
7. Las tarjetas muestran el material desde su primera aparición y también al
   detenerse; no deben necesitar un desplazamiento rápido para actualizarse.
8. Los controles mantienen etiquetas centradas en su área visible y el segmento
   seleccionado permanece concéntrico con su contenedor. Los títulos editoriales,
   metadatos y listas conservan su alineación de lectura; no se aplica un centrado
   global a todos los `TextView`.
9. Cambiar a otro tema conserva su comportamiento original. El material se activa
   mediante `PreferenceUtil.isLiquidGlass`.
10. En reproducción local, pausar, reanudar o cambiar el orden de la cola mantiene
    la portada de la canción actual. Cambiar de canción actualiza su imagen sin
    desplazar la biblioteca. Las animaciones no cambian la proporción de la portada.

## 3. Modelo óptico exacto

Fuente: `LiquidGlassOptics.kt`. Para `t = clamp(porcentaje, 0, 100) / 100` y
`f = 1 - t`:

| Parámetro | Fórmula | 0 % | 25 % | 65 % (predeterminado) | 100 % |
| --- | --- | ---: | ---: | ---: | ---: |
| Multiplicador de alfa | `0.18 + 2.32 * f²` | 2.5 | 1.485 | 0.4642 | 0.18 |
| Sigma de desenfoque, dp | `6.5 - 5.7 * t` | 6.5 | 5.075 | 2.795 | 0.8 |
| Refracción, dp | `6 + 12 * t` | 6 | 9 | 13.8 | 18 |
| Dispersión, dp | `1.2 + 4.2 * t` | 1.2 | 2.25 | 3.93 | 5.4 |
| Banda del borde, dp | `12 + 14 * t` | 12 | 15.5 | 21.1 | 26 |

`LiquidGlassDrawable` aplica además estos límites geométricos:

- Refracción máxima: 24 % del lado corto de la lente.
- Dispersión máxima: 7.5 % del lado corto.
- Banda máxima: 38 % del lado corto, para preservar un centro tranquilo.
- Radio: mínimo de referencia de 12 dp si no hay uno válido; se limita a la mitad
  de cada dimensión. Las tarjetas respetan su radio Material actual.
- En controles `strong`, el sigma de la captura en dp es `1.2 * sigma`.
  Con captura activa el alfa de la cara es el de `materialColor`, calculado
  una sola vez como `clamp(trunc(alfaBase * multiplicador), 0, 255)`.
  Al 100 % queda el 18 % del alfa de la base, con la refracción intacta.
  El minirreproductor usa el material de tarjeta `glass_pane`.
- Margen de captura: `ceil(3 * sigma + (refractionDp + dispersionDp) * density)`.
  No reducirlo sin comprobar bordes: evita muestrear el límite del propio buffer.
- Escala del buffer: como máximo 0.5; ninguna dimensión supera 768 píxeles.
- Conversión de sigma a radio HWUI: `max(0.5, (sigma - 0.5) / 0.57735)`.

### Shaders

`LiquidGlassShaders.REFRACTION` usa la distancia a un rectángulo redondeado y su
normal exterior. La normal es continua entre lados y arcos; no depende de un eje
vertical privilegiado. El desplazamiento apunta hacia el interior, se atenúa al
entrar en el panel y se combina con tres muestras RGB limitadas al buffer.
La luminancia transmitida y el contraste entre muestras modulan la dispersión.
La salida conserva alfa premultiplicado. El centro usa una sola muestra.
En las cápsulas flotantes, el alfa de la lente llega a cero en el contorno con
una transición de hasta 4 dp (limitada al 12 % del lado corto). Esto une la
refracción con el fondo real sin afectar el centro ni cambiar la banda óptica.

`LiquidGlassShaders.FACE` comparte esa geometría y dibuja el velo, el brillo
direccional y la transición interior suave. El resplandor exterior se desvanece
según el espacio disponible; no se sustituye por un doble borde opaco. No usar
identificadores reservados de AGSL, como `flat`: deben compilar ambos shaders en
el runtime nativo, no solamente las clases Kotlin.
Las cápsulas flotantes omiten el brillo blanco, el contorno y su realce interior;
conservan el velo y una sombra suave. El fallback también omite su trazo.

## 4. Color, transparencia y persistencia

| Preferencia | Contrato |
| --- | --- |
| `liquid_glass_tint` | Entero de color opcional; ausencia de clave significa color predeterminado, distinto del acento de la interfaz. |
| `liquid_glass_transparency` | Entero limitado a 0–100 al leer y escribir; predeterminado 65. |

`LiquidGlass.materialColor` mezcla el color personalizado con la base al 28 %.
Solo `glass_pane` y `glass_control` multiplican su alfa por el perfil óptico y lo
limitan a 0–255. El tinte no convierte texto ni iconos en contenido translúcido.

Bases ARGB que deben conservarse salvo cambio visual deliberado:

| Recurso | Claro | Oscuro |
| --- | --- | --- |
| `glass_background` | `#EDF1F3` | `#0F171D` |
| `glass_surface` | `#E8F8FAFC` | `#E81D2B34` |
| `glass_pane` | `#24FFFFFF` | `#291D2B34` |
| `glass_control` | `#63F8FAFC` | `#751D2B34` |
| `glass_rim` | `#58FFFFFF` | heredado de claro |
| `glass_on_surface` | `#14212B` | `#F4F8FA` |
| `glass_secondary_text` | `#405263` | `#C5D4DB` |

`GlassColorDialog` ofrece rueda, hexadecimal RGB de seis caracteres, vista previa,
deslizador de 0 a 100 con botones de un punto y restauración. La muestra mezcla
el tinte en edición con `glass_control` sobre un degradado. Los cambios de tema
respetan la muestra en edición. Cambiar solo la transparencia debe conservar el tinte
predeterminado como `null`. Restaurar predeterminado elimina el tinte y vuelve a
65. Cancelar no guarda. El estado temporal sobrevive a recreación. Aplicar cierra
el diálogo antes de recrear la actividad; no debe reabrirlo ni perder la selección.
La vista previa refleja el color base real cuando no hay tinte personalizado.

## 5. Arquitectura y responsabilidades

Rutas de las clases de renderizado: `app/src/main/java/code/name/monkey/retromusic/util/theme/`.

| Componente | Responsabilidad e invariantes |
| --- | --- |
| `LiquidGlass` | Instalación e integración común, colores, barras, pestañas, diálogos y elección de la ventana de captura. |
| `LiquidGlassDrawable` | Material por superficie, radio, posición, selección de fuente, lente acotada y degradación compatible. |
| `LiquidGlassOptics` | Único perfil numérico derivado de transparencia. No duplicar fórmulas en pantallas. |
| `LiquidGlassShaders` | Geometría compartida, refracción y cara del material. |
| `GlassBackdrop` | Una captura GPU compartida por ventana; registro de superficies y actualización antes del dibujo. |
| `GlassAmbientDrawable` | Fondo ambiental y pequeña instantánea de portada existente; sin red ni decodificación adicional durante el dibujo. |
| `GlassMaterialCardView` | Mantiene estados, ripple y semántica de Material; dibuja el material detrás de sus hijos. |
| `GlassContentInsets` | Contenido hasta el borde inferior y espacio final de desplazamiento sin acumulaciones. |
| `GlassLibraryHeader` | La lista cubre el viewport completo; se reserva la altura de la cabecera al medir la primera fila. |
| `GlassMotion` | Resorte acotado y restauración del recorte temporal. |
| `GlassTabLayout` | Segmento activo, contraste y separación interior uniforme de 4 dp. |

Hay tres colocaciones, no una captura universal para todas las vistas:

- **LENS:** barras y controles flotantes capturan contenido vivo, excluyéndose a sí
  mismos y a las demás superficies flotantes para evitar ciclos de RenderNode.
- **AMBIENT:** tarjetas dentro del contenido desplazable usan el fondo ambiental
  compartido, sin sus propios hijos. Sus portadas y textos siguen apareciendo en
  la captura de las barras flotantes.
- **CLEAR:** controles anidados en otra superficie conservan una capa simple;
  no se apila una segunda lente sobre la del padre.

Las superficies exteriores de los diálogos usan el compositor de su ventana;
no capturan recursivamente el contenido de esa misma superficie. Las tarjetas
genéricas Material pueden usar el material compatible; no todas las vistas son
ni deben convertirse en una lente independiente.

## 6. Fallos resueltos que no deben volver

### Estiramiento infinito y retroalimentación

La captura compartida recorre explícitamente los `ViewGroup` visibles, sus fondos,
hijos, matrices, desplazamientos, alfa, orden Z y máscaras redondeadas. **No llamar
a `ViewGroup.draw()` para capturar el árbol completo:** el overscroll de Android
puede modificar el RenderNode del lienzo de grabación y estirar todas las lentes.
Las hojas pueden usar su dibujo normal. Mantener el descarte fuera del viewport y
la exclusión comprobada de la propia lente antes de muestrear.

### Cortes inferiores, hojas de pantalla completa y tarjetas recicladas

- `fragment_container` debe continuar detrás de la navegación flotante. El espacio
  de seguridad se añade al final del scroll, no recortando la altura del contenido.
- El padding inferior es `max(original, obstrucción + 16dp)`, no una suma repetida.
  El pie de paginación visible también cuenta como obstrucción. No aplicar de nuevo
  ese espacio a estantes horizontales ni listas anidadas del mismo scroll.
- Al pasar una hoja a `MATCH_PARENT`, su ambiente se mueve al contenedor exterior,
  incluyendo los insets del sistema. No dejar un panel de pantalla completa con
  esquinas/borde exterior que creen franjas en estado y navegación.
- `onShow` puede cambiar la altura después del primer layout. Conservar el listener
  persistente de layout, idempotente, con retirada al separar la vista y capacidad
  de registrarse de nuevo. Un único `doOnLayout` no cubre este caso.
- Actualizar coordenadas de lentes ambientales en `onPreDraw`, incluso sin una
  barra visible. RecyclerView puede mover hijos sin llamar a `onDraw`.
- Los adaptadores de álbumes, artistas y géneros no deben sobrescribir el material
  con colores opacos de paleta. Las tarjetas recicladas conservan su material.

### Movimiento, recorte y alineación

- Desplazamiento elástico: `m = distancia * 0.22`, salida
  `m / (1 + abs(m) / (18dp))`, acotado por eje. No acumular traducciones.
- Escalas hover/tap/drag: 1.01 / 0.98 / 1.02. Umbral de drag: 3 dp.
- Resorte de retorno: rigidez 300, amortiguación 10; escala: 550 y 30.
- La inversa de `animationMatrix` mantiene el fondo anclado a la pantalla.
- Relajar recorte solo en ancestros apropiados, con conteo de usuarios y restauración
  al terminar/cancelar/separar. Mantener máscaras redondeadas y límites del viewport
  de scroll. No desactivar globalmente `clipChildren`.
- Pestañas: margen vertical real de layout de 4 dp, no margen solo dibujado;
  indicador con 4 dp de separación por cada lado. No descentrar etiquetas respecto
  al panel visible. Pantallas completas no deben pulsar como una tarjeta pequeña.

El recorte normal del contenido al salir de su viewport sigue siendo válido;
no debe confundirse con un salto de color en el fondo del material.

## 7. Compatibilidad y rendimiento

| Entorno | Comportamiento de referencia |
| --- | --- |
| API 33+ con GPU y sin ahorro de energía | RenderNode + RenderEffect + AGSL para refracción y cara. |
| API 31–32 con GPU y sin ahorro de energía | Desenfoque nativo; no cargar RuntimeShader. |
| API 24–30, lienzo software o ahorro de energía | Material compatible; sin captura GPU viva. La lente flotante usa alfa de legibilidad limitado a 176–245. |
| API 29+ | Movimiento mediante `animationMatrix` con animaciones habilitadas. Al desactivarlas, los gestos se entregan al control nativo y se restablecen la geometría y el recorte. |
| AGSL rechazado por el dispositivo | Desactivar el shader fallido y mantener blur/cara compatible; no cerrar la aplicación. |
| Blur entre ventanas no disponible | Mantener contraste mediante dim; no asumir que API 31 garantiza ese blur. |

El ahorro de energía desactiva la captura y el desenfoque vivo, no necesariamente
el shader simple de la cara si el hardware lo admite. Las clases de APIs nuevas
permanecen encapsuladas detrás de sus comprobaciones para que API 24 pueda cargar
la pantalla sin errores de enlace.

- No añadir timers ni invalidaciones incondicionales desde `onPreDraw`: provocan
  repintado permanente con la reproducción pausada.
- Actualizar los RenderNode existentes antes del dibujo. La primera instalación
  puede invalidar una vez; no repetirlo mientras un padre esté recortado.
- Cachear ambiente por fondo/generación/tamaño; lentes por fuente, geometría,
  posición y matriz. Descartar display lists y listeners al separar la ventana.
- No decodificar bitmaps, acceder a disco/red ni hacer trabajo de biblioteca en el
  renderizado. Reutilizar la instantánea existente de portada.
- No volver a asignar progreso/texto idéntico en cada tick. No eliminar globalmente
  ticks de reproducción: otros consumidores, incluidas letras, dependen de ellos.

## 8. Comprobación antes de cambiar la referencia

Con Java 21 y el wrapper desde la raíz, en PowerShell:

```powershell
.\gradlew.bat :app:testNormalDebugUnitTest --tests 'code.name.monkey.retromusic.util.theme.*'
.\gradlew.bat :app:testNormalDebugUnitTest :app:lintNormalRelease :app:assembleNormalRelease
git diff --check
```

Pruebas versionadas que protegen el contrato:

| Prueba | Regresión cubierta |
| --- | --- |
| `LiquidGlassOpticsTest` | Rango 0–100 completo, límites, monotonía y preferencias fuera de rango. |
| `LiquidGlassRefractionTest` | Píxeles reales de los cuatro lados, centro estable y fuerza creciente 25/65/100. |
| `GlassBackdropTest` | Overscroll sin contaminar captura, descarte por viewport, máscaras y matrices. |
| `GlassContentInsetsTest` | Cambios repetidos de panel sin acumular padding ni acortar viewport; estantes anidados. |
| `GlassLibraryHeaderTest` | Primera fila completa desde el primer layout, viewport detrás de la barra y padding estable al medir y desplazar. |
| `CustomFragmentStatePagerAdapterTest` | La página de portada conserva su vista cuando la cola cambia su índice y se retira la página que ocupaba el destino. |
| `AlbumCoverTransformsTest` | La portada conserva su proporción al pasar de una página a otra y vuelve al centro sin arrastrar la transformación anterior. |
| `GlassSheetLayoutTest` | Altura completa tardía, idempotencia, detach y nuevo registro. |
| `GlassCompatibilityTest` | Carga en API 24, blur en API 31 y compilación nativa AGSL en API 35. |
| `GlassAmbientContinuityTest` | Portada propia independiente de Glide, cobertura de las cuatro esquinas en ambas orientaciones, fallback suave, espejo entre ventanas y ambiente estacionario durante transformaciones de atrás. |
| `StreamingHeaderInsetsTest` | Cabecera flotante con altura de pantalla completa, espacio superior idempotente, primera fila visible tras cambiar el título, conservación del desplazamiento y retirada de listeners. |
| `RetroYtLayoutTest` | Márgenes, centrado de filas y del botón de Wrapped, pestaña Cuenta y controles de historia con fuentes ampliadas. |
| `PlaybackControlsTest` | Alfa de los dos materiales, contraste y desactivación del color adaptativo, búsqueda y filtros de descargas, panel de video local, saltos y pantalla completa en dos orientaciones. |

Para probar shaders no basta con `Canvas(bitmap)`: esa ruta es software. Las pruebas
de píxeles usan RenderNode, RecordingCanvas y HardwareRenderer en el runtime nativo.
Estas pruebas no sustituyen la comprobación visual en GPU real.

Matriz manual mínima para cambios ópticos o de captura:

1. Claro y oscuro; color predeterminado y personalizado; transparencia 0/25/65/100.
2. Para ti, biblioteca local (álbumes/artistas/géneros), reproductor y cola offline,
   RetroYT, búsqueda, selección rápida, reproductor/cola online, Jam y Descargas.
3. Scroll lento y rápido, reposo y al menos tres arrastres sostenidos al final
   durante 3.5 segundos: sin estiramiento acumulado ni congelación del material.
4. Abrir/cerrar minirreproductores, última fila alcanzable, pestañas y botones
   centrados, bounce sin cortes nuevos y sin bloquear scroll o gestos de reproducción.
5. Hojas completas/parciales, cambios de altura tras `onShow`, apertura repetida y
   recreación de actividad. Sin bandas de fondo en los insets del sistema.
6. Aplicar/cancelar/restaurar color; cambiar solo transparencia; persistencia al
   reabrir sin que reaparezca el diálogo aplicado.
7. Ahorro de energía, animaciones deshabilitadas y un Android anterior a API 33.
   Registrar explícitamente qué combinaciones se probaron; no inferirlas del SDK.
8. Medir una pantalla pausada sin marquesina activa y repetir el mismo recorrido
   de scroll en el mismo dispositivo, con calentamiento previo y build equivalente.

### Evidencia de esta entrega

- `lint app:assemble` y pruebas Normal Debug: build correcto, 629 pruebas,
  622 aprobadas, 7 omitidas, cero fallos/errores de prueba; lint sin errores,
  con advertencias existentes. Cuatro APK generados.
- Dispositivo físico Android, API 36, 1440 × 3168, densidad 4.
  Ambos shaders compilados; revisados 25/65/100, tinte/restauración, paneles,
  alineación y arrastres sostenidos. Los Android anteriores se cubrieron mediante
  las pruebas indicadas, no mediante una flota de dispositivos físicos.
- Recorrido comparable en Para ti: cuatro swipes de calentamiento y cuatro medidos.
  Antes: 317 frames, 4 janky (1.26 %), p50 9 ms, p95 12 ms. Referencia final:
  320 frames, 4 janky (1.25 %), p50 11 ms, p95 16 ms.
  El contador legacy final fue 101/320; no es intercambiable con el contador moderno
  anterior. El prisma añade coste: estos datos no demuestran una aceleración general.
- Pantalla pausada Debug sin marquesina: 1 frame en aproximadamente un minuto,
  sin jank. Es una observación de reposo, no una garantía universal de consumo.

## 9. Cómo evolucionarlo

Leer esta referencia antes de tocar captura, óptica, insets, movimiento o ajustes.
Mantener módulos comunes y evitar correcciones distintas por pantalla para el mismo
defecto. Para un cambio deliberado, describir el antes/después, actualizar la prueba
que protege el comportamiento y aportar comparación visual y de rendimiento cuando
afecte al renderizado. Si se cambia el aspecto de referencia, versionar esta
especificación y su manifiesto en el mismo PR, explicando el motivo; no regenerar
los hashes únicamente para ocultar una diferencia inesperada.

No es necesario recompilar por editar solo documentación. Sí lo es cuando cambian
Kotlin, recursos, shaders o su integración. La versión anterior queda recuperable
mediante Git; no sustituir silenciosamente las expectativas de las pruebas.

Referencias de diseño y plataforma consultadas para la implementación:

- [Apple: Meet Liquid Glass, WWDC 2025](https://developer.apple.com/videos/play/wwdc2025/219/).
- [Android: Using AGSL](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl).

La referencia normativa de este repositorio es el código, las pruebas y este
documento; la apariencia ilustrada por Apple no implica paridad de plataforma.

## 10. Continuidad y cápsulas de RetroYT — revisión v2

Revisión del **12 de octubre de 2026**, motivada por las capturas del Android:
el fondo desaparecía al cerrar el reproductor o mostrar el teclado, la ruta
compatible escalaba píxeles de portada sin suavizarlos y el gesto de atrás
encogía el ambiente como un rectángulo superpuesto.

- La actividad conserva la instantánea de la canción actual. Liberar un target
  Glide, fallar una portada, ocultar el minirreproductor por el teclado o cerrar
  una hoja no la borra. Cambiar de canción conserva el ambiente anterior hasta
  que llegue la nueva imagen. Vaciar la cola o cambiar de propietario de
  reproducción sí permite retirarlo.
- Las ventanas nuevas heredan la portada actual y cambios futuros mediante
  referencias débiles. La portada copiada es propia y acotada a 128 píxeles;
  una variante suavizada se prepara una vez en el callback de artwork para
  lienzos software y ahorro de energía. No se difumina ni decodifica en `draw`.
- Una hoja completa coloca el ambiente en `android.R.id.content`, un host
  estacionario que incluye los insets. `design_bottom_sheet` mantiene sus
  transformaciones de gesto sobre el contenido. La captura de lentes convierte
  las coordenadas del ambiente al espacio de la hoja, incluyendo la inversa de
  los ancestros transformados. El reproductor translúcido no pinta dos veces
  la portada que ya se ve desde la actividad.
- RetroYT mantiene toolbar, pestañas y búsqueda como cápsulas independientes.
  La búsqueda conserva entrada, borrado y semántica Material; el scroll ocupa
  el viewport completo y su padding superior reserva la altura real de la
  cabecera más 12 dp. Los listeners se retiran al destruir la vista. Los títulos
  y tarjetas se compactan conservando objetivos táctiles de al menos 48 dp.

Se conservan las fórmulas ópticas, shaders AGSL, límites de captura, tintes y
transparencia de v1. Estos cambios son intencionales: eliminan cortes y mantienen
el ambiente de una sola portada durante navegación y minimización. Los hashes
v1 siguen recuperables en el commit indicado al principio; el manifiesto v2
identifica los archivos de esta revisión, sin atribuirle las pruebas físicas
de la entrega anterior.

Validación de v2: `lint app:assemble :app:testNormalDebugUnitTest` finalizó
correctamente con las cuatro variantes y 691 pruebas: 683 aprobadas, 8 live
opcionales omitidas, cero fallos/errores. En el Android/API 36 se
comprobó la continuidad al minimizar, el gesto de atrás sin rectángulo y la
cabecera sin accesos cortados. La hoja de Jam aplica una sola vez el inset
superior. Son recorridos enfocados; no repiten las mediciones de rendimiento
ni toda la matriz física de v1.

## 11. Claridad y búsqueda de Jam — revisión v3

Revisión del **19 de octubre de 2026**, solicitada para aumentar la transparencia
y corregir la búsqueda de Jam recortada al abrir el teclado.

- El perfil conserva el extremo opaco, la preferencia predeterminada 65 y los
  límites de refracción/dispersión. Reduce el velo de 0.5695 a 0.4642 al 65 % y
  de 0.30 a 0.18 al 100 %. El sigma mínimo pasa de 1.2 a 0.8 dp y el borde de
  `#70FFFFFF` a `#58FFFFFF`. No cambia el alfa de texto, iconos ni portadas.
  El fallback sin captura mantiene su límite de legibilidad de 176–245.
- Jam usa una vista de búsqueda independiente dentro de la misma hoja: campo
  completo, borrado, estado de carga/vacío/error y resultados que ocupan el
  espacio restante. No anida esa lista en el scroll de la sesión ni fija su
  altura a 240 dp. Volver conserva la sesión y la consulta; buscar desde el
  teclado lo cierra. Perder permiso de añadir o terminar la sesión cierra la
  búsqueda. Solo el botón + añade canciones, con nombre accesible por canción.
- `JamSheetInsets` reserva únicamente el solapamiento real entre hoja y teclado
  después de `adjustResize`, también tras cambios de layout. El ajuste se publica
  después del layout: cambiar padding dentro del callback dejaba hijos con medidas
  antiguas hasta la siguiente interacción en el teléfono de prueba. No suma el alto del
  teclado a una ventana ya reducida. Al destruir la vista retira sus listeners.
  Material sigue siendo responsable del inset superior.
- La sesión agrupa portada, canción, artista, progreso y controles en una tarjeta
  ambiental; la acción de añadir música tiene prioridad visual. La retroalimentación
  permanece visible tanto en la sesión como en la búsqueda.

Validación de v3: Normal Debug y F-Droid Debug compilados; 706 pruebas Normal
Debug, 698 aprobadas, 8 opcionales omitidas, cero fallos/errores. La prueba de
layout incluye fuente 1.3 y viewports de 360 × 420, 640 × 300 y 800 × 500 dp.
En el Android/API 36 se comprobó la primera apertura del teclado, búsqueda
real, añadir Short Circuit, retorno a la sesión, fuente 1.3 y rotación. Ajustes
originales restaurados. El análisis completo de lint se interrumpió tras terminar las pruebas, por petición
de priorizar instalación y merge. El gate de cuatro variantes `app:assemble` no
se completó. Normal Release (incluido lint vital) compilado e instalado sobre el paquete
existente como `7.2.6-streaming` / `10726`, conservando perfil, preferencias y cola.
La comprobación del teclado se repitió en ese APK minificado. El manifiesto incluye
su SHA-256 y la configuración local de compatibilidad; el paquete público del
repositorio no cambia. La Jam temporal de prueba quedó cerrada.
La evidencia física y las cifras de rendimiento de v1/v2 son históricas y no se
atribuyen a v3. No se cambian shaders, captura, movimiento ni propiedad de artwork.

## 12. Continuidad de las cápsulas y portadas locales — revisión v4

La biblioteca local terminaba justo bajo la barra superior y el material del
reproductor contraído cubría también la navegación. Al pulsar Aleatorio,
Canciones saltaba a la fila elegida y volvía a enlazar su portada, incluso al
pausar o reanudar. La cola reconstruía también la página del reproductor aunque
la canción y su imagen siguieran siendo las mismas.

- El viewport de la biblioteca pasa por detrás de la cabecera desde el primer
  layout. El padding inicial reserva la altura medida; se mantienen el scroll de
  la barra y el espacio final de la lista.
- La navegación y el minirreproductor tienen superficies independientes. El
  panel completo solo se dibuja con el contenido del reproductor. En las cápsulas
  se retira el trazo claro y la lente se mezcla suavemente con el fondo real.
- El resaltado de Canciones cambia con los metadatos, sin recargar la imagen
  ni hacer scroll. El minirreproductor reutiliza su petición mientras coincidan
  el archivo, la portada alternativa y la versión de los datos. La página
  visible del reproductor se conserva al reordenar la misma canción.
- Canciones y el carrusel de portadas no aplican el estiramiento del sistema al
  llegar a un extremo. Las animaciones de página conservan la misma escala en
  ambos ejes y restablecen el desplazamiento al volver al centro.

Validación en Android/API 37, 1440 × 3168, con el APK Normal Debug:
la primera fila quedó debajo de la cabecera al abrir Canciones y las filas se
vieron por debajo del vidrio durante el scroll. Las portadas visibles de la lista
coincidieron píxel por píxel antes y después de Aleatorio y al pausar. La portada
grande se mantuvo idéntica al activar y desactivar aleatorio, y cambió al avanzar
de canción. Se revisaron el tema oscuro con transparencia 65 y la variante
con tinte personalizado al 100. La copia de prueba se retiró del dispositivo.

Un recorrido de scroll, con cuatro gestos de calentamiento y cuatro medidos,
registró 318 frames, 0 janky, p50 12 ms y p95 16 ms. Es una medición de esta
compilación, sin comparación de rendimiento con la versión anterior. La revisión
física se limitó a estos flujos; no repitió toda la matriz de la sección 8.

Verificación automática: `lint app:assemble` completado para las cuatro variantes
y sin errores de lint. De 710 pruebas Normal Debug, 702 pasaron y 8 opcionales
quedaron omitidas.

La actualización local Normal Release, `7.2.7-streaming` / `10727`, pasó lint
vital y se instaló con `adb install -r` sobre `code.name.monkey.retromusic`. Se
verificaron la firma, la fecha de primera instalación y el SHA-256 del APK
instalado. Canciones abrió con la biblioteca existente y la primera fila
completa. El identificador y las versiones públicas del repositorio no cambiaron.

## 13. Controles persistentes y prioridad de escucha — revisión v5

Revisión del **11 de noviembre de 2026**, motivada por los controles de RetroYT
recortados al rotar con texto ampliado y por la dificultad de retomar una canción
desde Inicio. Esta revisión cambia la jerarquía de las pantallas, conservando el
material y el comportamiento óptico de v4.

- El reproductor mantiene un pie estacionario, fuera del contenido desplazable.
  Progreso y tiempos quedan inmediatamente encima de cinco acciones: Favorito,
  Anterior, Reproducir/Pausar, Siguiente y Cola. Reproducir/Pausar permanece en el
  centro horizontal de la pantalla; todos los controles mantienen un objetivo
  táctil de al menos 48 dp.
- Portada, Letras y Video comparten esa franja de reproducción. Aleatorio,
  Repetir, calidad, temporizador y descargas pasan al contenido secundario
  desplazable. Los accesos secundarios no reservan una franja fija que pueda
  expulsar los controles principales del viewport. Jam conserva su acceso desde
  las acciones secundarias de la barra del reproductor.
- La misma jerarquía se aplica en vertical y horizontal, tanto en el tema normal
  como en Liquid Glass. El contrato incluye fuentes 1.3 y 2.0 y rotación con la
  hoja abierta: progreso, controles principales y cola permanecen juntos y
  alcanzables; el contenido desplazable termina por encima del pie.
- Inicio sitúa «Continúa escuchando» antes de «Selección rápida» y compacta Radio.
  Cuenta y Descargas tienen su acceso principal en la barra superior de Inicio.
  La tarjeta de continuación comparte la acción de portada, título y botón y
  distingue una sesión conservada de «Reproducir de nuevo» desde el historial.
- Continuar distingue también la sesión retenida al pasar al reproductor local:
  su cola y posición se reanudan mediante el servicio aunque el controlador
  muestre temporalmente una cola vacía. El estado confirmado de restauración y
  retención decide entre reanudar y reproducir historial. Una cola confirmada
  como vaciada ignora el checkpoint anterior; una restauración sin terminar no
  puede sustituir la sesión por una canción del historial. Título, portada y
  acción utilizan la misma clasificación y la vuelven a consultar al pulsar.
- La cola presenta Ahora, A continuación e Historial según el orden efectivo del
  servicio, con identidades distintas para dos apariciones de la misma canción.
  Quitar una entrada pendiente permite deshacer y recuperar su posición. Esto
  conserva la misma interacción en ambos temas.
- La integración de upstream añade el ajuste opcional para desplazar Canciones
  hasta la pista actual. Su valor predeterminado en RetroYT es **desactivado**:
  se conserva la lista inmóvil y el cambio de resaltado sin recargar portadas.
  Activarlo permite el desplazamiento solo cuando cambia la canción. La
  procedencia y adaptación están documentadas en [UPSTREAM_SYNC.md](UPSTREAM_SYNC.md).

No cambian las fórmulas ópticas, los shaders AGSL, la captura compartida, sus
exclusiones, los límites de buffers ni el ciclo de vida del material. La revisión
no atribuye una mejora de rendimiento a esta reorganización. Los resultados de
v1–v4 y sus APK son evidencia histórica; el manifiesto conserva la validación y
los hashes de v4 en `reference_v4`, separados de los archivos actuales de v5.

### Validación de v5

La evidencia está consolidada en VALIDATION_7.2.8.md.
El gate público final `validation/retroyt-handoff-final-gate.log` terminó
correctamente en **10m 30s**, con lint y las cuatro variantes. La pasada
explícita de todas las clases de prueba, sin caché de configuración, terminó con
**757 pruebas: 749 aprobadas, 8 opcionales omitidas y cero fallos**.
Su log es `validation/retroyt-unfiltered-tests.log`.

El APK compatible 7.2.8/10728 se instaló mediante actualización, con la misma
firma e identificador que la instalación existente; una copia idéntica está en
el escritorio. Su SHA-256 se registra en el manifiesto. Los siete casos de
`StreamingContinueStateTest` pasaron. El recorrido físico de la última corrección
de cola retenida no se repitió después de esa recompilación.

- `StreamingPlayerLayoutTest` pasó con pie fijo, controles de al menos 48 dp,
  Reproducir/Pausar centrado, ausencia de recortes y separación del scroll en
  360 × 700 dp vertical y 792 × 360 dp horizontal, con fuentes 1.3/2.0 y ambos
  temas. Pasaron también las regresiones de orden de cola, conservación de la
  fuente de video, restauración y las pruebas ópticas y de insets existentes.
- En el Android/API 37 se comprobaron las ocho combinaciones de tema
  normal/Liquid Glass, vertical/horizontal y fuente 1.3/2.0. Los controles
  conservaron objetivos de al menos 48 dp y el botón central permaneció centrado;
  rotar con la hoja abierta mantuvo progreso y acceso a cola visibles. Evidencia:
  `validation/device-priority/normal-matrix.json` y `glass-matrix.json`, junto
  con sus árboles XML y capturas locales.
- En ese teléfono, Siguiente coincidió con la primera entrada de A continuación
  en los tres modos de aleatorio. Deshacer restauró una entrada pendiente en su
  posición exacta. La tarjeta de continuación reprodujo desde el historial tras
  vaciar la cola, y un favorito del invitado persistió después de cerrar y volver
  a iniciar la app.
- Cambiar de sección conservó la fila y su desplazamiento exacto en la búsqueda,
  verificados en `exact-scroll-before.xml` y `exact-scroll-after.xml`. El ajuste
  aplica la restauración antes del dibujo, cuando el viewport final ya está medido.
- La comprobación con catálogo real reprodujo audio y extendió la radio a
  31 entradas. Alternar Video, Portada y Letras mantuvo la posición de 25 segundos.
  Una descarga corta MP3 a 128 kbps se convirtió y se abrió en el reproductor local.
  Estos recorridos no equivalen a resistencia prolongada, fallo real de token,
  disco lleno físico ni una Jam entre dos dispositivos.
- En la release instalada antes del último ajuste de Continuar se repitió la
  comprobación del pie en tema normal y Liquid Glass. Con una cuenta real, se
  desactivó y volvió a activar el mismo favorito: la sincronización terminó
  mostrando «Sin cambios pendientes» y el corazón se conservó tras forzar el
  cierre y volver a abrir. La cola de 40 entradas permaneció intacta. Esto
  verifica ese recorrido de cuenta, no la renovación de un token vencido ni la
  corrección posterior de reanudación de la sesión retenida.

No se ejecutó un benchmark comparable de rendimiento; las cifras de frames de v4
no se reutilizan como mediciones de v5. La comprobación física enfocada tampoco
repite toda la matriz histórica de efectos y dispositivos de la sección 8. Los
hashes identifican la revisión actual y no reemplazan esas pruebas. Capturas,
árboles XML, logs y datos privados permanecen fuera de Git.

## 14. Minirreproductor y movimiento reducido · revisión v6

En RetroYT los botones de reproducción y avance tenían el mismo peso visual. Si
una pista fallaba, el botón seguía mostrando Reproducir aunque su acción fuera
reintentar. Además, al desactivar las animaciones de Android, las cápsulas de
Liquid Glass aún saltaban de escala al pulsarlas y seguían al dedo al arrastrar.

- En el tema normal y en Liquid Glass, la acción principal del minirreproductor
  tiene una superficie circular con los colores de superficie y contenido del
  tema invertidos. El icono mantiene un contraste mínimo de 4,5:1 sobre su propio
  fondo. Reproducir y Siguiente conservan objetivos independientes de 48 × 48 dp.
- Si falla la pista, la segunda línea muestra el fallo y la acción principal
  ofrece Reintentar con su propio icono. Pausar durante la carga devuelve el
  nombre del artista. Los controles deshabilitados en una Jam también se atenúan.
- Al explorar la tarjeta con un lector de pantalla, el título y la segunda línea
  comparten un solo foco. Su acción abre el reproductor o la Jam según la sesión.
  Los botones de reproducción y avance conservan sus propios focos y acciones.
- Con las animaciones de Android desactivadas, pulsar, arrastrar o pasar el puntero
  sobre una cápsula mantiene su geometría. Cambiar ese ajuste durante un gesto
  elimina la matriz temporal y restablece el recorte de los ancestros. Con las
  animaciones activadas siguen vigentes los parámetros de la sección 6.

La regresión `GlassMotionTest` cubre la entrega de gestos y la restauración del
recorte. `StreamingPlayerLayoutTest` amplía su matriz a los objetivos táctiles y
el contraste del minirreproductor. El manifiesto registra los resultados de la
ronda final y conserva la referencia a la validación histórica de v5.
Los hashes de integración incluyen también los cambios de la auditoría de reproducción
en `StreamingFragment`, `StreamingPlayerSheet` y la regresión de conservación de
la fuente de video, además del nuevo acceso al ecualizador desde la hoja.

### Validación de v6

Pasaron el caso de movimiento reducido y las dos pruebas de layout con los temas
normal y Liquid Glass, en vertical y horizontal y con fuentes a 1,3 y 2,0.
En el Android (Android, Android 17, 1440 × 3168), ambos temas mostraron título y
artista como una unidad en el árbol de accesibilidad. En ambos se reprodujo y
pausó la misma pista desde el minirreproductor y se abrió el reproductor al
pulsar la tarjeta. El botón principal midió 192 × 192 px (48 × 48 dp).

Con la música en pausa se midieron los colores del icono de reproducción y su
fondo en la captura del dispositivo. El contraste fue de 10,45:1 en Liquid Glass
y 12,53:1 en el tema normal claro. La comprobación física de accesibilidad usó
el árbol de controles. La recuperación tras un fallo y los permisos del invitado
en Jam quedaron fuera de este recorrido.

## 15. Fondo continuo, legibilidad y Wrapped · revisión v7

En una pantalla de 1440 × 3168, el fondo de portada terminaba cinco píxeles
antes del borde derecho. El búfer de desenfoque medía 174 píxeles de ancho,
pero el factor que lo devolvía a la pantalla suponía un ancho de 174,545.
Esto dejaba visible una línea del degradado base en Inicio, Biblioteca y Jam.

- En API 31 o superior, `GlassAmbientDrawable` redondea las dimensiones del
  búfer y calcula una escala real por eje. Cada escala se utiliza para grabar,
  desenfocar y aplicar la inversa al dibujar. El búfer sigue limitado a
  192 × 384 y se conserva el radio visual de 36 dp. El recorte central de la
  portada redondea hacia arriba para cubrir el área tanto en GPU como en el
  camino compatible. Se mantiene una sola captura por ventana.
- El resplandor y el tinte predeterminados pasan a `#ACDDE1` y `#DEDDF6` en
  modo claro, y a `#1C5262` y `#302F55` en oscuro. Los controles flotantes,
  incluido el minirreproductor de RetroYT, usan el velo de la sección 3 para
  que las letras de la lista inferior interfieran menos con los controles.
  Se respetan el color elegido por el usuario y el movimiento reducido.
- Las barras de RetroYT reservan 12 dp adicionales en los extremos. El título,
  el artista y la portada se centran como grupo dentro de cada fila. Al cambiar
  la altura de la cabecera se recoloca la primera fila si ya estaba al inicio.
  Una página nueva se posiciona una vez conocida la altura del encabezado.
- Cada reproductor tiene una entrada de diciembre. El dibujo radial se centra
  en el botón de 48 dp después de medir la tarjeta. El fondo de la historia
  cubre toda la ventana y cada fotograma repinta el fondo opaco antes de los
  motivos translúcidos. Solo los controles y el contenido respetan los márgenes
  del sistema. Las hojas parciales conservan sus esquinas de cristal.
  Con movimiento reducido o exploración táctil, el avance es manual.
  Al pausar o esconder la historia se detiene su reloj.

Los identificadores de v6 se conservan en el manifiesto para distinguir la
referencia anterior de los cambios visuales y de integración de esta revisión.

### Validación de v7

El 12 de diciembre de 2026, con Java 21 y el wrapper del proyecto, finalizaron
`lint`, `:app:testNormalDebugUnitTest` y `:app:assembleNormalRelease`.
Lint registró 0 errores y 1328 advertencias en el conjunto del proyecto. De
782 pruebas, pasaron 774 y se omitieron las 8 de `StreamingLiveTest`, que
requieren activar explícitamente las consultas externas.

La prueba de continuidad dibuja una portada uniforme sobre negro con el
renderizador nativo de Android. Compara las esquinas y los puntos medios de
los cuatro bordes con el centro en 720 × 1584 y 1584 × 720. Las pruebas de
interfaz verifican el centro del dibujo y el botón con anchos de 280, 320 y
640 dp en ambos reproductores, con texto normal y ampliado al doble. También
se comprobaron las transiciones de la cabecera de la lista y la disponibilidad
de la navegación en la historia con la pantalla girada.

En el Android (Android, API 37) se recorrieron Inicio, Biblioteca, Cuenta,
el minirreproductor y Jam. Se comprobaron la búsqueda sin sesiones cercanas,
una invitación inválida y la apertura del selector de Android desde la tarjeta
final sin enviar la imagen. La prueba física no incluyó una segunda persona
en Jam, dispositivos antiguos ni mediciones generales de rendimiento.

En el APK optimizado, se compararon 31 pares de píxeles contiguos a ambos
lados de la antigua costura (x = 1434 y 1435). En Inicio local, Biblioteca
y Jam, la mayor diferencia de un canal de color bajó de 37 a 1 sobre 255.
En las dos tarjetas de diciembre, el círculo de 192 × 192 px quedó centrado
en el eje vertical de su fila. Se compararon 720 pares de muestras opuestas
del dibujo radial por tarjeta y todas coincidieron al clasificar fondo y rayo.
Las capturas, los árboles de accesibilidad y los registros de cuenta quedan
fuera del repositorio.

## 16. Transparencia, color adaptativo y reproducción · revisión v8

Revisión del **12 de diciembre de 2026** tras comprobar que el aumento de
opacidad de v7 seguía visible incluso al llevar el deslizador al máximo.
El desenfoque adicional de 2.4 dp y la segunda capa de color se retiraron de
las lentes activas. Se conserva el respaldo de legibilidad para equipos sin
captura compatible. El margen de captura, las cotas de memoria, la geometría
del fondo de v7 y el ciclo de vida de los recursos se mantienen.

El minirreproductor y la hoja de RetroYT consultan la misma preferencia de
color adaptativo. La paleta procede de la carga de Glide de la portada. Al
desactivar el ajuste se conserva la imagen, se borra el ambiente de portada
y se recuperan los colores del tema. El interruptor está disponible con
cualquier diseño del reproductor local. Una sombra de 2 dp sobre los textos
de canción y tiempo mantiene su contorno frente a elementos claros de otra
ventana sin alterar la transparencia del material.

La portada reserva espacio para las acciones sobre el transporte fijo.
Descargas y Videos conservan búsquedas independientes. En un video local
los controles permanecen visibles y siguen el tema. En horizontal ancho
comparten el espacio con el video. La pantalla completa mueve el panel de
video al contenedor de la ventana para ocupar también el área de las barras
del sistema. Conserva la sesión y el `PlayerView` de Media3 y permite
ocultar los controles con un toque.
La protección de contraste sobre los fotogramas solo se aplica a ese panel
en pantalla completa. Atrás regresa al panel normal.

Los identificadores sustituidos y los archivos añadidos a la referencia
quedan registrados en `reference_v7` del manifiesto.

### Validación de v8

Se ejecutaron `lint`, `:app:testNormalDebugUnitTest` y
`:app:assembleNormalRelease` con Java 21 y el wrapper del proyecto.
La primera pasada verificó la variante pública. Tras los últimos ajustes
visuales se repitieron las tareas con la identidad de la instalación existente
mediante un script de inicio local. Pasaron 779 de 787 pruebas. Las 8 pruebas
de red de `StreamingLiveTest` se omitieron. Lint registró 0 errores y
1352 advertencias en el proyecto. El SHA-256 del APK optimizado
`7.3.2-streaming` coincidió con el del archivo instalado en el dispositivo.

En el Android (Android, API 37), con tinte personalizado, se comprobó
la muestra al 0, 1, 49, 50 y 100 %. Cancelar mantuvo el valor guardado.
Tras aplicar el 50 %, la actividad se recreó y el selector conservó ese
valor y el hexadecimal inicial. Se restauró el 100 %. Al desplazar la lista
de ajustes, la cabecera conservó su límite superior en y = 160 px.

Se comparó la misma canción en pausa con el color adaptativo desactivado
y activado. Se verificaron el ambiente, el progreso y el botón de reproducción
en ambas vistas. En la versión instalada el botón central ocupa de x = 576
a x = 864 px, con centro en x = 720 px. La cola conservó su índice y tamaño.
En Descargas se filtraron los resultados por video, se cambió
a Videos locales y se volvió al filtro anterior. Quitar filtros recuperó todos
los registros.

La prueba física de video usó una instalación temporal aislada con el panel
y la sesión reales y un MP4 AVC sintético y silencioso de 640 × 360. El
deslizador llevó la posición a 00:46. Los saltos de diez segundos dieron
00:56 y 00:46 mientras el video seguía en pausa. Se comprobaron la entrada
por toque y por botón, el ajuste y el recorte, la visibilidad de los
controles y la salida por Atrás y por botón. La zona de video pasó de
`[0,160][1440,3104]` a `[0,0][1440,3168]` en pantalla completa.
La prueba se retiró del teléfono. En horizontal se usó Robolectric, con
fuente normal y al doble de tamaño.

## 17. Contraste de portadas en RetroYT · revisión v8.1

El 12 de diciembre de 2026 se corrigió un cierre al tocar una canción en
Selección rápida. El reproductor y el minirreproductor comparten la paleta
adaptativa. Al mezclar dos colores opacos, `ColorUtils.blendARGB` podía truncar
un alfa de 254.99998 a 254. Android exige un fondo de alfa 255 para calcular
el contraste. La excepción se propagaba al recibir la portada de Glide.

`StreamingPlayerColors.resolve` compone los colores semitransparentes sobre
la base visible y fija el alfa de cada muestra de contraste después de la
mezcla. Una portada ausente o totalmente transparente conserva la paleta
del tema. Se mantienen la transparencia de las superficies, la óptica y el
deslizador de v8.

La prueba `quickPickArtworkKeepsTheSecondContrastCandidateOpaque` usa la
superficie nocturna compuesta `#FF1B2931`, el texto `#FFF4F8FA` y una muestra
de portada `#FF479EA6`. La primera mezcla no alcanza la relación 7 a 1.
Antes del arreglo, la segunda reproducía la excepción del informe con
`#FE2C575F`. La prueba exige `#FF2C575F` y comprueba también el contraste
del botón de reproducción. La referencia previa se conserva en
`reference_v8` del manifiesto.

El 12 de diciembre de 2026, con Java 21, se generó el APK firmado
`normalRelease` 7.3.3 para actualizar la instalación existente. Pasaron
781 pruebas y se omitieron 8 pruebas opcionales de red. Lint terminó con
0 errores y 1352 advertencias.

En un Android con Android 17 se iniciaron dos canciones desde Selección
rápida y dos desde Tu biblioteca → Recientes, incluida la canción del
informe en ambas rutas. En los cuatro casos Media3 avanzó y la aplicación
conservó el mismo proceso. Al cambiar la posición en pausa y volver a abrir
el reproductor desde el minirreproductor, se conservaron la canción, la
posición y la pausa.
