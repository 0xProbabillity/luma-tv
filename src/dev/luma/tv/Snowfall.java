package dev.luma.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.Random;

/** Soft, layered snowfall, painted into the wallpaper's own surface on its render thread. The interface above it
 *  is a separate window layer, so falling snow never makes the app redraw its views. */
final class Snowfall {
    private static final int FLAKES = 72;
    private final float[] x = new float[FLAKES], y = new float[FLAKES];
    private final float[] depth = new float[FLAKES], phase = new float[FLAKES], flutter = new float[FLAKES];
    private final Bitmap[] sprites = new Bitmap[3];
    private final RectF bounds = new RectF();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final float unit;

    Snowfall(float unit) {
        this.unit = unit;
        Random random = new Random(21412);
        for (int i = 0; i < FLAKES; i++) {
            x[i] = random.nextFloat();
            y[i] = random.nextFloat();
            float distance = random.nextFloat();
            depth[i] = distance * distance;
            phase[i] = random.nextFloat() * 6.283f;
            flutter[i] = .35f + random.nextFloat() * .75f;
        }
        prepareSprites();
    }

    /** Three tiny cached textures mimic flakes at different distances from the glass. */
    private void prepareSprites() {
        Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < sprites.length; i++) {
            Bitmap texture = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(texture);
            int center = i == 2 ? 0xA1EAF3FF : 0xF0F3F8FF;
            float falloff = i == 1 ? .35f : .15f;
            brush.setShader(new RadialGradient(15, 16, 14,
                new int[]{center, 0x70E1EDFF, 0x00D1E6FF},
                new float[]{0, falloff, 1}, Shader.TileMode.CLAMP));
            canvas.drawOval(2, 2, 30, 30, brush);
            if (i == 1) {
                brush.setShader(null);
                brush.setColor(0xDDF8FBFF);
                canvas.drawOval(11, 10, 20, 19, brush);
                canvas.drawOval(16, 14, 23, 22, brush);
            }
            sprites[i] = texture;
        }
    }

    private static float wrap(double value) { return (float) (value - Math.floor(value)); }

    /** Draws the flakes inside area at the given time. window: fewer, livelier flakes seen through glass. */
    void draw(Canvas canvas, RectF area, double seconds, boolean window) {
        float w = area.width(), h = area.height();
        int count = window ? 30 : FLAKES;
        float gust = .010f * (float) Math.sin(seconds * .36) + .006f * (float) Math.sin(seconds * .82);
        canvas.save();
        canvas.clipRect(area);
        for (int i = 0; i < count; i++) {
            float z = depth[i];
            float sway = (float) Math.sin(seconds * flutter[i] + phase[i]);
            float across = wrap(x[i] + gust * (.4f + z) + sway * (.004f + z * .012f)
                + seconds * (window ? .018 : .006) * (.3f + z));
            float down = wrap(y[i] + seconds * (.012 + z * .047) + .002f * sway);
            float edge = Math.min(1f, Math.min(Math.min(across, 1 - across) * 18f, Math.min(down, 1 - down) * 22f));
            float cx = area.left + w * across, cy = area.top + h * down;
            float radius = unit * (.82f + 2.7f * z);
            float opacity = (window ? 170 : 134) * (.40f + .60f * z);
            paint.setAlpha(Math.round(opacity * edge));
            bounds.set(cx - radius, cy - radius, cx + radius, cy + radius);
            canvas.drawBitmap(sprites[z < .24f ? 0 : z < .78f ? 1 : 2], null, bounds, paint);
        }
        canvas.restore();
    }
}
