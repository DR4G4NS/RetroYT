Owned test fixtures generated with FFmpeg from a solid gray frame and synthesized 440 Hz sine audio. They contain no downloaded media.

The MP4 is 0.5 seconds, 32x32 AVC at 10 fps plus stereo AAC at 44.1 kHz/64 kbps. The JPEG is one 32x32 solid gray frame. Both together are less than 7 KiB.

Generation commands:

```
ffmpeg -f lavfi -i color=c=gray:s=32x32:r=10:d=0.5 -f lavfi -i sine=frequency=440:sample_rate=44100:duration=0.5 -c:v libx264 -pix_fmt yuv420p -c:a aac -b:a 64k -ac 2 -movflags +faststart -shortest avc-aac.mp4
ffmpeg -f lavfi -i color=c=gray:s=32x32 -frames:v 1 cover.jpg
```
