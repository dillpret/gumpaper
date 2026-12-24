package app.gumpaper.ink

import android.animation.ValueAnimator
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.annotation.TargetApi
import app.gumpaper.core.MmRect
import kotlin.math.PI
import kotlin.math.ln

/**
 * Where the light stands over one view (FINISH-03). Only what moves on the screen turns it, and by
 * how far it moved there, so the gleam is the same at every zoom and a page at rest never changes.
 * With reduced motion it stays where it is (ACC-01).
 */
class Light {
    /** Radians, within one turn: everything lit by it repeats after that. */
    var angle = 0f

    /** Something moved [dx], [dy] pixels, and grew [zoom] times, on the screen. */
    fun moved(dx: Double, dy: Double, zoom: Double = 1.0) {
        if (dx == 0.0 && dy == 0.0 && zoom == 1.0) return
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val a = (dy * 0.55 + dx * 0.35) / (TURN_MM * pxPerMm) + ln(zoom) * 2.3
        angle = ((angle + a) % (2 * PI)).toFloat()
    }

    private companion object {
        /** Millimetres of screen for one radian of light, before the shares above. */
        const val TURN_MM = 20.0
        val pxPerMm = (Resources.getSystem().displayMetrics.xdpi / 25.4f).toDouble().coerceAtLeast(1.0)
    }
}

/**
 * Lays moving light over what is already drawn, by its shine map (FINISH-03, FINISH-04). It is
 * light only, white or faintly coloured, and nothing at all where nothing shines, so the paper and
 * print beside a shiny line are never touched. It depends on the [Light] and on where a spot is on
 * its page, and on nothing that changes by itself.
 *
 * - Ink lights up where it runs the way that faces the light: only short parts of its curves.
 * - Flat surfaces have one broad, soft highlight, uneven like a real one. It falls mostly on what
 *   is pale, so writing under or on them keeps its contrast.
 * - Each fleck glints by itself as it comes to face the light; glitter's with a little colour.
 *
 * One per view, on the main thread, for hardware canvases.
 */
@TargetApi(33)
class Gleam {
    private val shader = RuntimeShader(CODE)
    private val paint = Paint()

    /**
     * Lights [shine], whose surface is on [canvas] with screen = (mm - [ox], [oy]) * [k].
     * [picture] is what was drawn there, covering [at] of the surface.
     */
    fun draw(canvas: Canvas, shine: Shine, picture: Bitmap, at: MmRect, k: Float, ox: Double, oy: Double, light: Light, alpha: Int = 255) {
        if (!canvas.isHardwareAccelerated) return
        val a = shine.area; val w = shine.map.width; val h = shine.map.height
        val mm = (a.width / w).toFloat()
        // As plain numbers: a colour profile must not touch them.
        shader.setInputBuffer("shine", BitmapShader(shine.map, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_NEAREST })
        shader.setInputBuffer("soft", BitmapShader(shine.map, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR })
        shader.setInputShader("picture", BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        val s = (picture.width / at.width).toFloat()
        shader.setFloatUniform("toPicture", mm * s, ((a.minX - at.minX) * s).toFloat(), ((a.minY - at.minY) * s).toFloat())
        // Within a wide square, where the numbers stay small enough to be exact far down a long page.
        shader.setFloatUniform("place", (a.minX % WRAP_MM).toFloat(), (a.minY % WRAP_MM).toFloat(), mm)
        shader.setFloatUniform("light", light.angle)
        paint.shader = shader; paint.alpha = alpha
        canvas.save()
        canvas.translate(((a.minX - ox) * k).toFloat(), ((a.minY - oy) * k).toFloat()); canvas.scale(mm * k, mm * k)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        canvas.restore()
    }

    companion object {
        /** Older Android has no such shaders: there finishes keep their still look (FINISH-05). */
        val supported = Build.VERSION.SDK_INT >= 33
        fun orNull(): Gleam? = if (Build.VERSION.SDK_INT >= 33) Gleam() else null

        private const val WRAP_MM = 8192.0

        /** FINISH-04: ink is never lightened by more than this share of the way to white. */
        const val INK_CAP = 0.5f
        /** The same for what is white on a flat surface, and for what is black on one. */
        const val PALE_CAP = 0.45f
        const val DARK_CAP = 0.05f

        internal const val CODE = """
uniform shader shine;
uniform shader soft;
uniform shader picture;
uniform float3 toPicture;
uniform float3 place;
uniform float light;

float hash(float2 p) {
    float3 q = fract(float3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}
// How brightly a spot of ink with the map's values [m] catches light from one way.
float sheen(half4 m, float towards) {
    if (m.g <= 0.0) { return 0.0; }
    float way = (float(m.g) * 255.0 - 1.0) / 254.0 * 3.14159;
    return pow(max(cos(2.0 * (way - towards)), 0.0), 24.0) * float(m.r);
}

half4 main(float2 p) {
    half4 m = shine.eval(p);
    if (m.r <= 0.0) { return half4(0.0); }
    // The four nearest spots of the map.
    float2 q = p - 0.5;
    float2 f = fract(q);
    float2 at = floor(q) + 0.5;
    half4 m00 = shine.eval(at);
    half4 m10 = shine.eval(at + float2(1.0, 0.0));
    half4 m01 = shine.eval(at + float2(0.0, 1.0));
    half4 m11 = shine.eval(at + float2(1.0, 1.0));
    // The light, flecks too, fades out before the edge: a single spot is square, and its corners
    // would reach past the ink onto the paper beside it.
    float inside = mix(mix(step(0.001, float(m00.r)), step(0.001, float(m10.r)), f.x), mix(step(0.001, float(m01.r)), step(0.001, float(m11.r)), f.x), f.y);
    float fade = clamp((inside - 0.6) / 0.4, 0.0, 1.0);
    float2 mm = place.xy + p * place.z;
    // Slow unevenness, so places light up at different times and never as one shape.
    float n = 0.6 * noise(mm / 21.6) + 0.4 * noise(mm / 8.1);
    float a;
    if (m.g > 0.0) {
        // Each of the four lit by its own direction, then blended, so the highlight ends softly:
        // directions themselves would blend into wrong ones.
        float towards = light + n * 0.8;
        a = mix(mix(sheen(m00, towards), sheen(m10, towards), f.x), mix(sheen(m01, towards), sheen(m11, towards), f.x), f.y);
        a = min(a * 0.78, $INK_CAP);
    } else {
        // Its strength is smoothed, for soft edges.
        float shines = float(soft.eval(p).r);
        float u = (mm.x * 0.8 + mm.y * 0.45) / 95.0 + n * 0.35 - light / 6.28318;
        float s = pow(max(cos(fract(u) * 6.28318), 0.0), 10.0) * min(shines * 1.4, 1.0);
        float l = dot(float3(picture.eval(p * toPicture.x + toPicture.yz).rgb), float3(0.299, 0.587, 0.114));
        a = s * mix($DARK_CAP, $PALE_CAP, smoothstep(0.2, 0.95, l));
    }
    float3 c = float3(a);
    float b = float(m.b) * 255.0;
    if (b > 0.5) {
        bool glitter = b > 127.5;
        float faces = (b - (glitter ? 129.0 : 1.0)) / 126.0 * 6.28318;
        float d = faces - light * 3.0 - n * 6.0;
        d = d - 6.28318 * floor((d + 3.14159) / 6.28318);
        float g; float3 t;
        if (glitter) {
            // A slight rainbow, sliding a little through each flash.
            g = pow(max(cos(d), 0.0), 40.0) * 0.92;
            t = mix(float3(1.0), 0.5 + 0.5 * cos(faces + d * 0.5 + float3(0.0, 2.094, 4.189)), 0.3);
        } else {
            g = pow(max(cos(d), 0.0), 30.0) * $INK_CAP;
            t = float3(1.0);
        }
        c = c * (1.0 - g) + t * g;
        a = a * (1.0 - g) + g;
    }
    return half4(half3(c * fade), half(a * fade));
}
"""
    }
}
