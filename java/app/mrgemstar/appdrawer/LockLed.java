package app.mrgemstar.appdrawer;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** A small round LED: red while locked, green while unlocked. The whole 48dp square is tappable. */
final class LockLed extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private boolean locked;

    LockLed(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
    }

    void show(boolean locked) {
        this.locked = locked;
        setContentDescription(locked ? "Locked" : "Unlocked");
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        int size = (int) (48 * dp);
        setMeasuredDimension(resolveSize(size, w), resolveSize(size, h));
    }

    @Override protected void onDraw(Canvas canvas) {
        float x = getWidth() / 2f, y = getHeight() / 2f, r = 9 * dp;
        int color = locked ? 0xffff2020 : 0xff20e040;

        /* glow around the lens */
        paint.setShader(new RadialGradient(x, y, r * 2,
                new int[] {color & 0x99ffffff, color & 0x00ffffff},
                new float[] {0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, r * 2, paint);

        /* dark bezel */
        paint.setShader(null);
        paint.setColor(0xff303030);
        canvas.drawCircle(x, y, r + 1.5f * dp, paint);

        /* lit dome: bright spot up and to the left, darker rim */
        paint.setColor(0xffffffff);
        paint.setShader(new RadialGradient(x - r * 0.3f, y - r * 0.35f, r * 1.4f,
                new int[] {locked ? 0xffffc8c8 : 0xffd0ffd8, color, locked ? 0xff800000 : 0xff006818},
                new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, r, paint);
        paint.setShader(null);
    }
}
