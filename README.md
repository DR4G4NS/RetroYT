# RetroYT

[Demostración en DR4 Utilities](https://dr4g4ns.github.io/DR4-Utilities/#retroyt) · [Descargas y sumas SHA-256](https://github.com/DR4G4NS/RetroYT/releases) · [Compilaciones](https://github.com/DR4G4NS/RetroYT/actions)

Tu biblioteca de música y el catálogo de YouTube en una interfaz Android nativa.
RetroYT reúne reproducción en segundo plano, playlists, letras, video, descargas y
sesiones Jam por Wi-Fi, con temas clásicos y Liquid Glass.

Desarrollado por [DR4G4NS](https://github.com/DR4G4NS), a partir de
[Retro Music Player](https://github.com/RetroMusicPlayer/RetroMusicPlayer) y
Phonograph. Código abierto bajo **GPL-3.0-or-later**.

[Versiones](https://github.com/DR4G4NS/RetroYT/releases) · [Guía para contribuir](AGENTS.md) ·
[Reportar un problema](https://github.com/DR4G4NS/RetroYT/issues)

## Qué puedes hacer

- **Escuchar tu biblioteca:** canciones, álbumes, artistas, géneros, carpetas y
  playlists; controles multimedia, widgets y Android Auto.
- **Explorar RetroYT:** buscar canciones, álbumes y videos, retomar el historial,
  guardar favoritos y crear playlists en el dispositivo.
- **Controlar la reproducción:** minirreproductor, cola editable, repetición,
  aleatorio, temporizador y selección de calidad. La cola distingue cada entrada,
  incluso cuando una canción aparece varias veces.
- **Ver y leer:** portada, letras y video desde el mismo reproductor, con controles
  principales accesibles en vertical y horizontal.
- **Gestionar descargas:** formatos disponibles de audio y video, conversión MP3
  con motores Fidelidad o Rápido, progreso, cancelación y recuperación de trabajos.
- **Compartir una Jam:** una cola común en la misma red Wi-Fi. El anfitrión reproduce
  el audio y decide quién puede añadir canciones, editar la cola y controlar la
  reproducción. No es reproducción sincronizada en varios teléfonos.
- **Personalizar la interfaz:** temas claro, oscuro, negro y Liquid Glass, con
  acento, tinte y transparencia configurables.

## Instalación

Android **7.0 o posterior** (API 24). Descarga el APK de la [edición de prueba 7.3.0](https://github.com/DR4G4NS/RetroYT/releases/tag/retroyt-7.3.0). En esa misma página se incluyen el código correspondiente y las sumas SHA-256. Para actualizar conservando los datos, usa el mismo identificador de aplicación y la misma firma.

| Variante | Uso |
| --- | --- |
| `normal` | Incluye integraciones de Google, como Cast y Play Billing. |
| `debug` | Para desarrollo; añade `.debug` al identificador y puede coexistir con la versión release. |

El identificador público es `io.github.dr4g4ns.retroyt`. Puede coexistir con Retro
Music Player; sus ajustes y bases de datos no se migran automáticamente desde otra
aplicación. No hay una publicación de RetroYT en Google Play.

## Cuenta opcional y fuentes

La música local no requiere cuenta. El catálogo público de RetroYT también puede
usarse como invitado. La integración opcional con **ReVanced GmsCore** permite
consultar la biblioteca de la cuenta, importar playlists y sincronizar cambios
explícitos de favoritos. Las playlists importadas son copias locales; editarlas
no modifica las originales. Los favoritos pendientes se conservan por cuenta.
Consulta [conexión, privacidad y límites](docs/CUENTAS_STREAMING.md).

Las etiquetas y portadas locales tienen prioridad. MusicBrainz y Cover Art
Archive complementan metadatos y portadas cuando corresponde; Last.fm solo se
activa si configuras tu propia clave en **Ajustes → Imágenes**. No hace falta una
clave para reproducir música. Más información en [metadatos](docs/METADATA.md) y
[privacidad](docs/PRIVACY.md).

La disponibilidad de audio, video, letras y cuenta depende de los proveedores y
puede cambiar. Iniciar sesión no concede Premium ni garantiza acceso a contenido
restringido. La calidad refleja la fuente disponible; convertir a MP3 no mejora
su calidad original. Usa las descargas conforme a los permisos del servicio y de
los titulares del contenido. RetroYT no es una publicación oficial de Retro
Music Player, Google, YouTube, ReVanced ni Last.fm.

Jam usa el protocolo v3 desde 7.2.8: actualiza ambos participantes para conectarlos.
La [preparación para Android 17](docs/JAM_ANDROID_17.md) documenta el permiso de red
local requerido antes de aumentar el target SDK.

## Compilar y colaborar

Requiere **Java 21**, Android SDK 36 y las versiones de NDK/CMake declaradas en
`gradle/libs.versions.toml`. Desde la raíz, utiliza el wrapper incluido:

```sh
./gradlew :app:assembleNormalRelease
./gradlew lint :app:testNormalDebugUnitTest
```

En PowerShell, sustituye `./gradlew` por `.\gradlew.bat`. Los APK se generan en
`app/build/outputs/apk/`. Configura una clave de firma persistente para las
versiones distribuidas; no subas claves ni archivos de propiedades privados.

[Preparación del entorno y publicación](docs/BUILDING.md) ·
[Guía de contribución](CONTRIBUTING.md) ·
[Integración del repositorio original](docs/UPSTREAM_SYNC.md) ·
[Contrato visual de Liquid Glass](docs/LIQUID_GLASS_SPEC.md)

## Licencias y créditos

Se conservan los avisos y créditos de Retro Music Player, Phonograph y sus
colaboradores. Consulta [LICENSE.md](LICENSE.md), el
[inventario de dependencias](docs/THIRD_PARTY_LICENSES.md), las
[atribuciones de recursos](docs/ASSET_ATTRIBUTION.md) y la
[distribución del código fuente correspondiente](docs/SOURCE_DISTRIBUTION.md).
Las licencias también están disponibles en **Acerca de → Licencias de código abierto**.

Las licencias del software no cubren música, portadas, letras ni marcas de
terceros. Los iconos de la aplicación conservan el arte heredado de Retro Music
Player; los fondos geométricos y las vistas esquemáticas propios están bajo GPL.

## Entregas y firma

La [comprobación de Android](.github/workflows/android.yml) ejecuta las pruebas y lint, compila un candidato y empaqueta el código correspondiente. El APK que genera esta comprobación necesita la firma de distribución antes de publicarse. La edición pública 7.3.0 se firmó fuera de GitHub.

El [flujo de distribución](.github/workflows/release.yml) se activa con etiquetas que empiezan por `v`. Requiere configurar previamente `SIGNING_KEYSTORE_GITHUB` y `SIGNING_PROPERTIES_GITHUB` para la misma identidad de firma. Si se utiliza firma local, publica el paquete verificado con una etiqueta `retroyt-<versión>` e incluye los fuentes correspondientes y sus sumas. Mantén el almacén y las credenciales fuera del repositorio.
