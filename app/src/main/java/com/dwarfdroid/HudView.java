package com.dwarfdroid;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

import androidx.annotation.NonNull;

/**
 * The FPS counter and the performance bar, painted over the game. It covers the screen from the
 * start and takes no touches, so switching either on only repaints it: no view is added and no
 * layout pass runs after launch (a late layout pass was implicated in a pointer offset report in
 * PriDroid, which is why the counter was painted into the controls canvas there).
 */
final class HudView extends View {
    private final Paint fpsFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fpsOutline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private boolean fpsEnabled;
    private int fpsValue = -1;
    private PerfBar perfBar;   // full performance bar, or null

    HudView(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        float textSize = 11f * getResources().getDisplayMetrics().scaledDensity;
        fpsFill.setStyle(Paint.Style.FILL);
        fpsFill.setColor(0xFFF2874E);   // the accent orange of the dark theme (values-night/colors.xml)
        fpsFill.setTextSize(textSize);
        fpsFill.setTypeface(Typeface.MONOSPACE);
        fpsOutline.setStyle(Paint.Style.STROKE);
        fpsOutline.setStrokeWidth(3f * density);
        fpsOutline.setColor(0xE0000000);
        fpsOutline.setTextSize(textSize);
        fpsOutline.setTypeface(Typeface.MONOSPACE);
        setClickable(false);
        setFocusable(false);
    }

    void setFpsEnabled(boolean enabled) {
        fpsEnabled = enabled;
        invalidate();
    }

    void setFpsValue(int fps) {
        fpsValue = fps;
        postInvalidateOnAnimation();
    }

    /** The full performance bar; null hides it. */
    void setPerfBar(PerfBar bar) {
        perfBar = bar;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(@NonNull Canvas c) {
        if (fpsEnabled) {
            String text = fpsValue >= 0 ? "FPS: " + fpsValue : "FPS: --";
            float x = 8f * density;
            float y = 8f * density - fpsFill.getFontMetrics().top;
            c.drawText(text, x, y, fpsOutline);
            c.drawText(text, x, y, fpsFill);
        }
        if (perfBar != null) perfBar.draw(c, getWidth());
    }
}
