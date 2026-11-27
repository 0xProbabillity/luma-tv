package dev.luma.tv;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import java.util.Random;

/** A static dusting on the rim, clear of the artwork in the center of the icon. */
final class SnowCap extends Drawable {
    private final boolean round;
    private final int seed;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cap = new Path();
    private final Path circle = new Path();
    private final float[] crystals = new float[54];
    private Shader snow;
    private int alpha = 255;

    SnowCap(boolean round, int seed) {
        this.round = round;
        this.seed = seed;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float w = bounds.width(), h = bounds.height();
        if (w == 0 || h == 0) return;
        Random random = new Random(seed);
        float depth = (round ? .178f : .085f) * h;
        float left = .81f + .34f * random.nextFloat();
        float middle = .63f + .46f * random.nextFloat();
        float right = .52f + .38f * random.nextFloat();

        cap.reset();
        cap.moveTo(0, 0);
        cap.lineTo(w, 0);
        cap.lineTo(w, depth * .48f);
        cap.cubicTo(w * .91f, depth * right, w * .87f, depth * .35f, w * .78f, depth * right);
        cap.cubicTo(w * .71f, depth * 1.03f, w * .66f, depth * .51f, w * .57f, depth * middle);
        cap.cubicTo(w * .50f, depth * middle, w * .47f, depth * .57f, w * .42f, depth * .63f);
        cap.cubicTo(w * .37f, depth * .70f, w * .33f, depth * left, w * .25f, depth * left);
        cap.cubicTo(w * .16f, depth * left, w * .13f, depth * .45f, 0, depth * .84f);
        cap.close();

        circle.reset();
        if (round) circle.addCircle(w / 2, h / 2, Math.min(w, h) / 2, Path.Direction.CW);
        snow = new LinearGradient(0, 0, 0, depth * 1.1f, 0xFFFCFFFF, 0xCDD3E9FA, Shader.TileMode.CLAMP);
        for (int i = 0; i < crystals.length; i += 3) {
            crystals[i] = w * (.12f + .76f * random.nextFloat());
            crystals[i + 1] = depth * (.22f + 1.65f * random.nextFloat());
            crystals[i + 2] = h * (.003f + .006f * random.nextFloat());
        }
    }

    @Override public void draw(Canvas canvas) {
        if (snow == null) return;
        canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        if (round) canvas.clipPath(circle);

        // A cool contact shadow keeps the snow visible on white app cards.
        canvas.save();
        canvas.translate(0, getBounds().height() * .015f);
        paint.setColor(0x5063859E);
        paint.setAlpha(alpha * 63 / 255);
        canvas.drawPath(cap, paint);
        canvas.restore();

        paint.setShader(snow);
        paint.setAlpha(alpha);
        canvas.drawPath(cap, paint);
        paint.setShader(null);

        paint.setColor(0xFFC3D9EB);
        for (int i = 0; i < crystals.length; i += 3) {
            paint.setAlpha(alpha * (65 + i % 37) / 255);
            canvas.drawCircle(crystals[i], crystals[i + 1], crystals[i + 2], paint);
        }
        canvas.restore();
    }

    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
