LAME 3.100, upstream release tag `RELEASE__3_100`, commit
`dcc9cf944c0cdd2fb6aa83805f73558690654e1a`.

Upstream: https://lame.sourceforge.io/ and
https://sourceforge.net/projects/lame/files/lame/3.100/ .
The release source was obtained from the maintainer's source mirror
https://github.com/enzo1982/lame/tree/RELEASE__3_100 because SourceForge returned
an HTML download page in this environment. These encoder sources are unchanged.

The Android adaptation is the adjacent CMakeLists.txt, config.h and native_lame.c.
It builds the encoder only, using Android MediaCodec for decoding. No mpglib
decoder or upstream command-line frontend is linked. LAME is LGPL 2 or later;
COPYING, LICENSE and upstream copyright notices are retained. COPYING is also
packaged in `assets/licenses/LAME-LGPL-2.txt`. The complete adapted source and
rebuild instructions are distributed in this repository. The app is GPLv3.

Build with Java 21 and the checked-in Gradle wrapper. The Android plugin installs
NDK 28.2.13676358 and CMake 3.22.1 through the SDK manager if unavailable. Each
supported Android ABI is compiled from this source, with 16 KiB ELF alignment.
Run `:app:assembleNormalRelease` as usual.
