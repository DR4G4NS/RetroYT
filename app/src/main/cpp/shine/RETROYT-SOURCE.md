# Shine source provenance

Upstream: https://github.com/toots/shine
Commit: `ab5e3526b64af1a2eaa43aa6f441a7312e013519`

The library C/header files and license are included from that revision. No
Snaptube binary or proprietary implementation is distributed. Android
MediaCodec supplies decoded audio. RetroYT's JNI adapter is `../native_shine.c`.
The encoder is optional; LAME quality 2 remains the default.

The JNI adapter pads a partial last input block and sends two silence blocks
to drain the polyphase/MDCT history before the bitstream flush. Without this,
even a full last PCM block can lose its audible tail. This introduces bounded
MP3 frame padding, as encoding does, rather than dropping source samples.

License: GNU Library General Public License version 2 or later (see `COPYING`).

Local fixes, intentionally kept small:

* `layer3.c`: flush the pending bytes of the bitstream cache at EOF. Upstream
  `shine_flush` returns only completed 32-bit words and otherwise truncates
  the final MP3 frame (for example 44.1 kHz / 128 kbps).
* Allocation failures in the bitstream are handled before dereferencing the
  allocation, and are propagated through the public API.
* `bitstream.c`: zero-bit writes return early, avoiding a C shift by 32.

The JNI adapter rejects configurations whose maximum per-granule/channel bit
budget exceeds the MP3 12-bit `part2_3_length`. Upstream fails to emit ancillary
`resvDrain` bytes for those high-bitrate mono configurations (for example mono
8 kHz / 64 kbps and mono 32 kHz / 320 kbps). The caller uses LAME for them.

The build uses signed integer wrapping (`-fwrapv`) for upstream fixed-point
arithmetic, without `-ffast-math`, on all four Android ABIs. Shared objects use
16 KiB page alignment.
