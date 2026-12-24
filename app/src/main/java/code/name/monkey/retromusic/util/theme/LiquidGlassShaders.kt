package code.name.monkey.retromusic.util.theme

/** AGSL shared by every glass silhouette; no screen-space axis gets a special edge effect. */
internal object LiquidGlassShaders {
    private const val GEOMETRY = """
        float box(float2 p) {
            float2 q = abs(p - (pane.xy + pane.zw) * 0.5) - (pane.zw - pane.xy) * 0.5 + radius;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
        }
        float2 outwardNormal(float2 p) {
            float2 local = p - (pane.xy + pane.zw) * 0.5;
            float2 q = abs(local) - (pane.zw - pane.xy) * 0.5 + radius;
            float2 curved = max(q, 0.0);
            float curvedLength = length(curved);
            // The arc meets the straight side tangentially. A subpixel transition inside
            // the flat core also avoids a diagonal cusp on very small rounded controls.
            float alongX = smoothstep(-max(dp, 0.5), max(dp, 0.5), q.x - q.y);
            float2 edgeNormal = float2(alongX, 1.0 - alongX);
            float2 normal = curvedLength > 0.001 ? curved / curvedLength : edgeNormal / max(length(edgeNormal), 0.001);
            return normal * sign(local);
        }
    """

    const val REFRACTION = """
        uniform shader backdrop;
        uniform float4 pane;
        uniform float radius;
        uniform float dp;
        uniform float refraction;
        uniform float dispersion;
        uniform float band;
        uniform float edgeFade;
        uniform float2 size;
    """ + GEOMETRY + """
        half4 sampleAt(float2 p) {
            return backdrop.eval(clamp(p, float2(0.5), size - 0.5));
        }
        half4 main(float2 p) {
            float d = box(p);
            // Let the unmodified scene show through at the silhouette. Otherwise
            // the displaced copy of a row ends abruptly against the real row.
            float coverage = edgeFade > 0.0 ? smoothstep(0.0, edgeFade, -d) : 1.0;
            if (coverage <= 0.0) return half4(0.0);
            // No distortion, RGB split or additional texture samples in the quiet centre.
            if (d <= -band) return sampleAt(p);
            float2 normal = outwardNormal(p);
            float depth = clamp(-d / max(band, 0.5), 0.0, 1.0);
            float edge = 1.0 - smoothstep(0.0, 1.0, depth);
            float slope = edge * sqrt(max(0.0, 1.0 - depth * depth));
            float curvature = 2.0 * abs(normal.x * normal.y);
            float2 refracted = p - normal * slope * refraction * (0.84 + 0.16 * curvature);
            half4 green = sampleAt(refracted);
            float luminance = dot(float3(green.rgb), float3(0.2126, 0.7152, 0.0722)) / max(float(green.a), 0.001);
            // Geometry and transmitted light shape the fringe; its colours come from
            // neighbouring background pixels, rather than a painted rainbow outline.
            float transmission = 0.85 + 0.15 * (1.0 - abs(2.0 * clamp(luminance, 0.0, 1.0) - 1.0));
            float2 split = normal * dispersion * edge * (0.6 + 0.4 * edge) * transmission;
            half4 red = sampleAt(refracted + split);
            half4 blue = sampleAt(refracted - split);
            half alpha = max(red.a, max(green.a, blue.a));
            float contrast = length(float3(red.rgb - blue.rgb)) * 0.57735;
            float spectral = smoothstep(0.015, 0.28, contrast);
            half3 dispersed = half3(red.r, green.g, blue.b);
            // Quiet gradients stay quiet. Real artwork edges create stronger spectral
            // fringes and a small concentration of their own light, without extra samples.
            half3 transmitted = mix(green.rgb, dispersed, half(0.4 + 0.6 * spectral));
            transmitted += max(dispersed - green.rgb, half3(0.0)) * half(0.16 * spectral * edge);
            return half4(min(transmitted, half3(alpha)), alpha) * half(coverage);
        }
    """

    const val FACE = """
        uniform float4 pane;
        uniform float4 area;
        uniform float radius;
        uniform float dp;
        layout(color) uniform half4 wash;
        uniform float rimAlpha;
        uniform float glow;
        uniform float clarity;
    """ + GEOMETRY + """
        float phi(float x) { return 1.0 / (1.0 + exp(-1.702 * x)); }
        half4 main(float2 p) {
            float d = box(p);
            float coverage = clamp(0.5 - d, 0.0, 1.0);
            float4 face = float4(0.0);
            if (glow > 0.5 && coverage < 1.0) {
                float white = 0.10 * step(0.001, rimAlpha) * phi(-d / (12.0 * dp));
                float ambient = 0.08 * phi(-d / (6.0 * dp));
                float key = 0.15 * phi(-box(p - float2(0.0, 4.0 * dp)) / (2.0 * dp));
                face = float4(white);
                face = face * (1.0 - ambient) + float4(0.0, 0.0, 0.0, ambient);
                face = face * (1.0 - key) + float4(0.0, 0.0, 0.0, key);
                float roomX = min(pane.x - area.x, area.z - pane.z);
                float roomY = min(pane.y - area.y, area.w - pane.w);
                float fadeX = roomX < 1.0 ? step(pane.x, p.x) * step(p.x, pane.z)
                    : smoothstep(0.0, roomX, min(p.x - area.x, area.z - p.x));
                float fadeY = roomY < 1.0 ? step(pane.y, p.y) * step(p.y, pane.w)
                    : smoothstep(0.0, roomY, min(p.y - area.y, area.w - p.y));
                face *= fadeX * fadeY * (1.0 - coverage);
            }
            if (coverage <= 0.0) return half4(face);
            float4 color = float4(wash);
            color.rgb *= color.a;
            if (d > -5.0 * dp) {
                float2 normal = outwardNormal(p);
                float lighting = 0.32 + 0.68 * abs(dot(normal, float2(0.6, -0.8)));
                // A tight highlight above a softer inner roll makes the curved edge
                // read in both light and dark content without an opaque double border.
                float highlight = rimAlpha * lighting * exp(-abs(d + 0.65 * dp) / (0.48 * dp));
                float roll = (0.018 + 0.035 * clarity) * exp(-abs(d + 2.2 * dp) / (1.15 * dp)) * step(0.001, rimAlpha);
                color *= 1.0 - roll;
                color.a += roll;
                color = float4(highlight) + color * (1.0 - highlight);
            }
            return half4(face + color * coverage);
        }
    """
}
