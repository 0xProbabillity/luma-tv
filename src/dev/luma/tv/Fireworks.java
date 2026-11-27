package dev.luma.tv;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import java.util.Random;

/** Quiet New Year fireworks, painted into the wallpaper's surface like the snow. Bursts follow the wall clock:
 *  each 1.2-second slot may hold one, chosen by a seed, so the show needs no state and costs a few dozen short
 *  strokes a frame. Around midnight the sky gets busier. */
final class Fireworks {
    private static final double SLOT = 1.2, LIFE = 2.6, RISE = .7;
    /** Champagne, warm gold, soft rose, pale ice blue and white: festive, never neon. */
    private static final int[] COLORS = {0xFFF6E3B4, 0xFFFFC870, 0xFFFFB3C1, 0xFFBFE3FF, 0xFFFFF4E0};
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Bitmap halo;
    private final android.graphics.ColorFilter[] tints = new android.graphics.ColorFilter[COLORS.length];
    private final RectF box = new RectF();
    private final float unit;

    Fireworks(float unit) {
        this.unit = unit;
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        glow.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        // One soft white halo, tinted per colour: the flash of a burst and the glow around its sparks.
        halo = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888);
        Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        brush.setShader(new android.graphics.RadialGradient(32, 32, 31, new int[]{0xFFFFFFFF, 0x55FFFFFF, 0x00FFFFFF}, new float[]{0, .35f, 1}, android.graphics.Shader.TileMode.CLAMP));
        new Canvas(halo).drawCircle(32, 32, 32, brush);
        for (int i = 0; i < COLORS.length; i++) tints[i] = new android.graphics.PorterDuffColorFilter(COLORS[i], PorterDuff.Mode.MULTIPLY);
    }

    /** clock: wall-clock seconds; busy: 0 (an occasional burst) to 1 (the stroke of midnight). area: where bursts
     *  may open; rockets rise from below it. */
    void draw(Canvas canvas, RectF area, double clock, float busy) {
        long slot = (long) Math.floor(clock / SLOT);
        float chance = .2f + .62f * busy;
        canvas.save();
        canvas.clipRect(area.left, area.top - area.height() * .1f, area.right, area.bottom + area.height() * .6f);
        for (long s = slot - (long) Math.ceil((LIFE + RISE) / SLOT); s <= slot; s++) {
            Random r = new Random(s * 7919L + 104729L);
            if (r.nextFloat() > chance) continue;
            double start = s * SLOT + r.nextDouble() * SLOT;
            double age = clock - start;
            if (age < 0 || age > RISE + LIFE) continue;
            float x = area.left + area.width() * (.08f + .84f * r.nextFloat());
            float y = area.top + area.height() * (.15f + .7f * r.nextFloat());
            int tint = r.nextInt(COLORS.length), color = COLORS[tint];
            int sparks = 44 + r.nextInt(20);
            float reach = unit * (44 + 34 * r.nextFloat()) * (area.width() < unit * 300 ? .55f : 1);
            if (age < RISE) { rocket(canvas, x, y, area.height() * .7f, (float) (age / RISE), color); continue; }
            burst(canvas, x, y, (float) ((age - RISE) / LIFE), sparks, reach, color, tints[tint], r);
        }
        canvas.restore();
    }

    /** A faint spark climbing to where the burst will open. */
    private void rocket(Canvas canvas, float x, float y, float climb, float t, int color) {
        float eased = 1 - (1 - t) * (1 - t);
        float head = y + climb * (1 - eased), tail = head + unit * 9;
        stroke.setColor(color);
        stroke.setStrokeWidth(unit * 1.1f);
        stroke.setAlpha(Math.round(150 * (1 - t * .4f)));
        canvas.drawLine(x, tail, x, head, stroke);
    }

    /** Sparks fly out of a sphere (so seen flat, some travel less far), slow down in the air, droop and fade, each
     *  a bright head with a fading tail; a soft flash marks the opening. */
    private void burst(Canvas canvas, float x, float y, float t, int sparks, float reach, int color, android.graphics.ColorFilter tint, Random r) {
        float light = t < .1f ? 1 - t / .1f * .55f : .45f * Math.max(0, 1 - (t - .1f) / .45f);
        if (light > 0) {
            float size = reach * (t < .1f ? .55f + t * 4 : .95f);
            glow.setColorFilter(tint);
            glow.setAlpha(Math.round(150 * light));
            box.set(x - size, y - size, x + size, y + size);
            canvas.drawBitmap(halo, null, box, glow);
        }
        double seconds = t * LIFE, before = Math.max(0, seconds - .2);
        float fade = t < .5f ? 1 : 1 - (t - .5f) / .5f;
        fade *= fade;
        stroke.setColor(color);
        for (int i = 0; i < sparks; i++) {
            double angle = r.nextDouble() * 6.2832;
            float u = r.nextFloat(), out = (float) Math.sqrt(1 - u * u) * (.9f + .1f * r.nextFloat());
            float cos = (float) Math.cos(angle) * out * reach, sin = (float) Math.sin(angle) * out * reach;
            float now = travel(seconds), then = travel(before);
            float hx = x + cos * now, hy = y + sin * now + drop(seconds), tx = x + cos * then, ty = y + sin * then + drop(before);
            boolean twinkle = t > .55f && r.nextFloat() < .35f && ((int) (t * 30) + i) % 2 == 0;
            int alpha = Math.round((twinkle ? 90 : 235) * fade);
            stroke.setStrokeWidth(unit * 1.05f);
            stroke.setAlpha(alpha / 3);
            canvas.drawLine(tx, ty, hx, hy, stroke);
            stroke.setStrokeWidth(unit * 1.9f);
            stroke.setAlpha(alpha);
            canvas.drawPoint(hx, hy, stroke);
        }
    }

    /** Share of its reach a spark has covered after the given seconds: fast at first, slowed by the air. */
    private static float travel(double seconds) { return (float) (1 - Math.exp(-2.6 * seconds)); }
    private float drop(double seconds) { return (float) (unit * 6.5 * seconds * seconds); }
}
