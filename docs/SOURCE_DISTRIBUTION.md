# Corresponding source for binary releases

Keep each APK attached to the exact Git tag/commit used to build it. GitHub's generated source archives include app code, native LAME/Shine sources and build scripts, but not downloaded Maven dependencies.

The release workflow now builds the optimized `normalRelease` APK and attaches `RetroYT-corresponding-source.tar.gz`. The bundle contains the committed project source, exact Maven/JitPack source artifacts for copyleft runtime dependencies, the NewPipeExtractor and backported OpenJDK source trees with their build scripts, a SHA-256 manifest and build/replacement instructions. It fails before publication if required source cannot be fetched. Release signing secrets must be configured; CI no longer silently publishes a debug-signed release.

To prepare the same bundle locally, commit your changes first and run:

```sh
python3 scripts/create-source-bundle.py
```

The script archives tracked committed files, not ignored workspace/signing files. Review the archive for the intended release, and distribute it alongside the APK. It does not bundle Android SDK binaries or promise a fully offline/reproducible build; non-copyleft dependencies resolve with the checked-in Gradle configuration.

Before distributing a binary, include the corresponding source of copyleft dependencies, any local modifications and the required build information. The license inventory gives exact resolved coordinates. In particular:

- NewPipeExtractor v0.26.5: [tagged source](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.26.5), GPL-3.0-or-later.
- Jaudiotagger 2.3.15: [source repository](https://github.com/Adonai/jaudiotagger), LGPL-2.1-or-later; use the sources artifact/revision corresponding to the resolved binary.
- Jump3r 1.0.5: [source repository](https://git.iem.at/sciss/jump3r), LGPL-2.1-or-later; Maven sources artifact `de.sciss:jump3r:1.0.5:sources`.
- Rhino: MPL-2.0, preserve the corresponding covered source and notices for the version in the inventory.
- desugar_jdk_libs 2.1.5: GPL-2.0-only with the Classpath exception. It injects backported OpenJDK code into both variants, outside the ordinary runtime graph. Upstream has no 2.1.5 tag/sources artifact; the bundle pins [release-preparation revision 73170c3](https://github.com/google/desugar_jdk_libs/commit/73170c345e6a762fc6a1f0301bb15218850023ef), including Bazel build scripts and source notices. Changes to this version require reviewing the source mapping. Its R8 configuration artifact is also listed, under BSD-3-Clause.
- LAME/Shine: their compiled source is included directly in this repository. Preserve LGPL texts, changes, and the ability/build information needed to rebuild the combined app with modified libraries.

Build dependencies resolve through the checked-in Gradle wrapper and version catalogue. Use your own signing key; a signing private key is not part of the source bundle. Document Java/SDK/NDK/CMake requirements, flavor, build task and any source patches. Verify license obligations for the intended binary, including normal-only proprietary Google SDKs, rather than assuming that a list of license names alone proves compliance.

To refresh the notices after dependency changes:

```sh
./gradlew :app:exportPublicationDependencies --no-configuration-cache
python3 scripts/generate-third-party-notices.py --gradle-cache "$GRADLE_USER_HOME/caches/modules-2/files-2.1"
```

The generator fails for unknown licenses. Review the new dependency's actual upstream source/license before adding an override; do not copy an unrelated license to silence that failure.

The unused Eclipse EGit GitHub Core library (EPL-1.0) was removed; reporting issues already opens GitHub in the browser. EPL-1.0 is [incompatible with the GNU GPL](https://www.gnu.org/licenses/license-list.html#EPL), so retaining that unnecessary dependency would add a binary-distribution concern instead of solving it by listing its license.
