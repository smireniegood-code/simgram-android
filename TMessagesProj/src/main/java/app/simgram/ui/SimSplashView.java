package app.simgram.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;

/**
 * Simgram launch animation (~1 s) drawn over the already-created UI, so it never delays startup:
 * the logo pops in with a slight overshoot, a light sweep runs across the facets, 4 sparkles flash,
 * a soft violet glow pulses, then everything fades into the chat list. A tap skips it.
 * Skipped completely when the system "remove animations" setting is on.
 */
public class SimSplashView extends View {

    private static final int BG = 0xFF01040B;
    private static final long DURATION = 1050;

    private final Bitmap logo;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparklePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix shineMatrix = new Matrix();
    private final RectF rect = new RectF();
    private final Path star = new Path();
    private ValueAnimator animator;
    private float t; // 0..1
    private boolean finishing;

    // sparkles: x, y (relative to logo size, from centre), start (0..1), size (dp)
    private static final float[][] SPARKLES = {
            {-0.36f, -0.22f, 0.30f, 9},
            {0.38f, -0.30f, 0.40f, 12},
            {0.30f, 0.30f, 0.50f, 8},
            {-0.30f, 0.26f, 0.58f, 10},
            {0.02f, -0.44f, 0.46f, 7},
    };

    public static boolean animationsEnabled(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
                return false;
            }
            float scale = Settings.Global.getFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale > 0f;
        } catch (Throwable e) {
            return true;
        }
    }

    /** Adds the animation on top of the activity window (cold start only). */
    public static void show(Activity activity) {
        try {
            if (activity == null || !animationsEnabled(activity)) {
                return;
            }
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            Bitmap bmp = BitmapFactory.decodeResource(activity.getResources(), R.mipmap.ic_launcher_foreground);
            if (bmp == null) {
                return;
            }
            SimSplashView view = new SimSplashView(activity, bmp);
            ((ViewGroup) decor).addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            view.start();
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private SimSplashView(Context context, Bitmap logo) {
        super(context);
        this.logo = logo;
        sparklePaint.setColor(0xFFFFFFFF);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private void start() {
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(DURATION);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            t = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                remove();
            }
        });
        animator.start();
    }

    private void remove() {
        if (getParent() instanceof ViewGroup) {
            ((ViewGroup) getParent()).removeView(this);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // tap = skip: jump to the fade-out part
        if (!finishing && event.getAction() == MotionEvent.ACTION_DOWN && animator != null && t < 0.75f) {
            finishing = true;
            animator.setCurrentPlayTime((long) (DURATION * 0.75f));
        }
        return true;
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    private static float range(float t, float from, float to) {
        return clamp((t - from) / (to - from));
    }

    private static float overshoot(float x) {
        final float s = 2.2f;
        x -= 1f;
        return x * x * ((s + 1) * x + s) + 1f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final float w = getWidth(), h = getHeight();
        final float fade = 1f - range(t, 0.72f, 1f);           // whole view dissolves at the end
        final int bgAlpha = (int) (255 * fade);
        canvas.drawColor((bgAlpha << 24) | (BG & 0xFFFFFF));
        if (fade <= 0f) {
            return;
        }
        final float cx = w / 2f, cy = h / 2f;
        final float size = Math.min(AndroidUtilities.dp(200), Math.min(w, h) * 0.6f);

        // logo pop-in with overshoot, slight zoom while dissolving
        final float appear = range(t, 0f, 0.38f);
        final float scale = (0.72f + 0.28f * overshoot(appear)) * (1f + 0.08f * range(t, 0.72f, 1f));
        final float alpha = (0.5f + 0.5f * clamp(appear * 1.6f)) * fade; // starts half-visible: continues the system splash icon

        // glow: soft violet radial pulse behind the diamond
        final float pulse = (float) (0.5f - 0.5f * Math.cos(Math.PI * 2 * range(t, 0.15f, 0.95f)));
        final float glowR = size * (0.42f + 0.10f * pulse) * scale;
        if (glowR > 1) {
            glowPaint.setShader(new RadialGradient(cx, cy, glowR,
                    new int[]{0x998A2BE2, 0x407B2FF7, 0x00000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            glowPaint.setAlpha((int) (255 * alpha * (0.55f + 0.45f * pulse)));
            canvas.drawCircle(cx, cy, glowR, glowPaint);
        }

        // logo + shine, the shine only on the logo's own pixels (SRC_ATOP inside a layer)
        final float half = size * scale / 2f;
        rect.set(cx - half, cy - half, cx + half, cy + half);
        final int layer = canvas.saveLayer(rect, null);
        bitmapPaint.setAlpha((int) (255 * alpha));
        canvas.drawBitmap(logo, null, rect, bitmapPaint);
        final float sweep = range(t, 0.30f, 0.70f);
        if (sweep > 0f && sweep < 1f) {
            final float band = size * 0.35f;
            final float x = rect.left - band + (rect.width() + band * 2) * sweep;
            shinePaint.setShader(new LinearGradient(x - band / 2f, 0, x + band / 2f, 0,
                    new int[]{0x00FFFFFF, 0x99FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            shineMatrix.setRotate(-25, x, cy);
            shinePaint.getShader().setLocalMatrix(shineMatrix);
            shinePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
            shinePaint.setAlpha((int) (255 * fade));
            canvas.drawRect(rect, shinePaint);
        }
        canvas.restoreToCount(layer);

        // sparkles: 4-point stars that flash and fade
        for (float[] s : SPARKLES) {
            final float p = range(t, s[2], s[2] + 0.28f);
            if (p <= 0f || p >= 1f) {
                continue;
            }
            final float k = (float) Math.sin(Math.PI * p);
            final float r = AndroidUtilities.dp(s[3]) * k;
            final float sx = cx + s[0] * size * scale, sy = cy + s[1] * size * scale;
            star.reset();
            final float n = r * 0.22f;
            star.moveTo(sx, sy - r);
            star.quadTo(sx + n, sy - n, sx + r, sy);
            star.quadTo(sx + n, sy + n, sx, sy + r);
            star.quadTo(sx - n, sy + n, sx - r, sy);
            star.quadTo(sx - n, sy - n, sx, sy - r);
            star.close();
            sparklePaint.setAlpha((int) (255 * k * fade));
            canvas.drawPath(star, sparklePaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.removeAllListeners();
            animator.cancel();
        }
    }
}
