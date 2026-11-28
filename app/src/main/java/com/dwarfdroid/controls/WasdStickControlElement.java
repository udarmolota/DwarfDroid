// Derived from Zomdroid (MIT) — see NOTICE.
package com.dwarfdroid.controls;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.view.MotionEvent;

import androidx.annotation.Nullable;

public class WasdStickControlElement extends AbstractControlElement {

    private final WasdStickDrawable drawable;

    private int pointerId = -1;
    // OUTLINE (the original look) or CONSOLE; see ControlElementDescription.STICK_STYLES.
    private ControlElementDescription.Style style;

    private boolean wDown, aDown, sDown, dDown;

    private static final float DEADZONE = 0.20f;
    private static final float THRESH   = 0.35f;

    // Speed. The stick taps W/A/S/D itself instead of holding them: Dwarf Fortress moves the view
    // a tile per press, and a held key repeats at the game's own pace (a tile every 150 ms, then
    // faster and faster up to 8 times after about 1.5 s), whatever the push. Each axis taps at a
    // rate from how far it is pushed: MIN_RATE just past THRESH, MAX_RATE at the rim, both times
    // sensitivity / DEFAULT_SENSITIVITY (the editor shows 2.0 as 100%, on a 25-200% slider).
    private static final float MIN_RATE = 2f;    // taps per second just past the threshold, at 100%
    private static final float MAX_RATE = 15f;   // taps per second at full push, at 100%
    private static final long TAP_MS = 20;       // how long one tap holds its key
    private static final long TICK_MS = 16;
    private float sensitivity;
    private float axisX, axisY;                  // the push, -1..1, 0 inside the dead zone
    private float phaseX, phaseY;                // taps owed on each axis
    private long lastTickMs;
    private boolean ticking;
    private final Runnable tick = this::onTick;

    // Floating joystick: while a finger holds the stick away from where the layout puts it, the
    // drawable sits under that finger and the layout position is remembered here. Everything the
    // editor and the saved layout see (describe, getCenterX/Y) keeps reporting the home position.
    private boolean displaced;
    private float homeX, homeY;

    public WasdStickControlElement(InputControlsView parentView, ControlElementDescription desc) {
        super(parentView, desc);

        // The type is fixed: MNK
        this.inputType = InputType.MNK;

        // This element has no bindings (the keys are always W/A/S/D)
        this.bindings.clear();

        this.drawable = new WasdStickDrawable(parentView, desc);
        this.style = ControlElementDescription.stickStyle(desc.style);
        this.sensitivity = desc.sensitivity > 0f ? desc.sensitivity : ControlElementDescription.DEFAULT_SENSITIVITY;
    }

    public void setSensitivity(float s) {
        this.sensitivity = clamp(s, ControlElementDescription.MIN_SENSITIVITY, ControlElementDescription.MAX_SENSITIVITY);
    }

    public float getSensitivity() {
        return sensitivity;
    }

    @Override
    public void setInputType(InputType inputType) {
        // Always MNK; switching is ignored
        this.inputType = InputType.MNK;
    }

    private void setKey(int glfwKey, boolean down) {
        InputSink.sendKeyboard(glfwKey, down);
    }

    /** Taps per second for a push of v (-1..1) on one axis; 0 below the threshold. */
    private float rate(float v) {
        float a = Math.abs(v);
        if (a < THRESH) return 0f;
        float eff = Math.min(1f, (a - THRESH) / (1f - THRESH));
        return (sensitivity / ControlElementDescription.DEFAULT_SENSITIVITY)
                * (MIN_RATE + (MAX_RATE - MIN_RATE) * eff);
    }

    private void updateWasdFromStick(float x, float y) {
        // y is negative upwards. An axis that starts moving, or turns round, taps at once; after
        // that the tick keeps the pace.
        if (rate(x) > 0f && (rate(axisX) == 0f || Math.signum(x) != Math.signum(axisX))) phaseX = 1f;
        if (rate(y) > 0f && (rate(axisY) == 0f || Math.signum(y) != Math.signum(axisY))) phaseY = 1f;
        axisX = x;
        axisY = y;
        if (rate(x) == 0f) phaseX = 0f;
        if (rate(y) == 0f) phaseY = 0f;
        if (phaseX >= 1f || phaseY >= 1f) {
            lastTickMs = android.os.SystemClock.uptimeMillis();
            fire();
        }
        if (!ticking && (rate(x) > 0f || rate(y) > 0f)) {
            ticking = true;
            lastTickMs = android.os.SystemClock.uptimeMillis();
            parentView.postDelayed(tick, TICK_MS);
        }
    }

    private void onTick() {
        if (!ticking) return;
        long now = android.os.SystemClock.uptimeMillis();
        float dt = Math.min(0.1f, (now - lastTickMs) / 1000f);
        lastTickMs = now;
        float rx = rate(axisX), ry = rate(axisY);
        if (rx == 0f && ry == 0f) { ticking = false; return; }
        phaseX = rx > 0f ? Math.min(1f, phaseX + rx * dt) : 0f;
        phaseY = ry > 0f ? Math.min(1f, phaseY + ry * dt) : 0f;
        fire();
        parentView.postDelayed(tick, TICK_MS);
    }

    /** Taps the key of each axis that owes a tap. */
    private void fire() {
        if (phaseX >= 1f) { phaseX -= 1f; tap(axisX < 0 ? GLFWBinding.KEY_A.code : GLFWBinding.KEY_D.code); }
        if (phaseY >= 1f) { phaseY -= 1f; tap(axisY < 0 ? GLFWBinding.KEY_W.code : GLFWBinding.KEY_S.code); }
    }

    /** One press of a key, released TAP_MS later. A tap of a key still down releases it first. */
    private void tap(int glfwKey) {
        if (isDown(glfwKey)) release(glfwKey);
        setDown(glfwKey, true);
        setKey(glfwKey, true);
        parentView.postDelayed(releaseOf(glfwKey), TAP_MS);
    }

    private final Runnable releaseW = () -> release(GLFWBinding.KEY_W.code);
    private final Runnable releaseA = () -> release(GLFWBinding.KEY_A.code);
    private final Runnable releaseS = () -> release(GLFWBinding.KEY_S.code);
    private final Runnable releaseD = () -> release(GLFWBinding.KEY_D.code);

    private Runnable releaseOf(int glfwKey) {
        if (glfwKey == GLFWBinding.KEY_W.code) return releaseW;
        if (glfwKey == GLFWBinding.KEY_A.code) return releaseA;
        if (glfwKey == GLFWBinding.KEY_S.code) return releaseS;
        return releaseD;
    }

    private void release(int glfwKey) {
        parentView.removeCallbacks(releaseOf(glfwKey));
        if (!isDown(glfwKey)) return;
        setDown(glfwKey, false);
        setKey(glfwKey, false);
    }

    private boolean isDown(int glfwKey) {
        if (glfwKey == GLFWBinding.KEY_W.code) return wDown;
        if (glfwKey == GLFWBinding.KEY_A.code) return aDown;
        if (glfwKey == GLFWBinding.KEY_S.code) return sDown;
        return dDown;
    }

    private void setDown(int glfwKey, boolean down) {
        if (glfwKey == GLFWBinding.KEY_W.code) wDown = down;
        else if (glfwKey == GLFWBinding.KEY_A.code) aDown = down;
        else if (glfwKey == GLFWBinding.KEY_S.code) sDown = down;
        else dDown = down;
    }

    @Override
    public void releasePointer() {
        if (pointerId == -1) return;
        pointerId = -1;
        returnHome();
        drawable.resetInner();
        releaseAll();
        parentView.invalidate();
    }

    @Override
    public boolean supportsFloating() {
        return true;
    }

    @Override
    float getFloatZoneHalfSize() {
        return drawable.outerRadius * floatZone;
    }

    @Override
    boolean startFloating(float x, float y, int pid) {
        if (pointerId != -1) return false;
        pointerId = pid;
        floatTo(x, y);
        parentView.invalidate();
        return true;
    }

    /** Put the stick's centre under the finger: the touch starts with no deflection. */
    private void floatTo(float x, float y) {
        if (!displaced) {
            homeX = drawable.outerCenterX;
            homeY = drawable.outerCenterY;
            displaced = true;
        }
        drawable.setCenterPosition(x, y);
    }

    private void returnHome() {
        if (!displaced) return;
        displaced = false;
        drawable.setCenterPosition(homeX, homeY);
    }

    @Override
    public float getCenterY() {
        return displaced ? homeY : drawable.outerCenterY;
    }

    private void releaseAll() {
        ticking = false;
        parentView.removeCallbacks(tick);
        axisX = axisY = 0f;
        phaseX = phaseY = 0f;
        release(GLFWBinding.KEY_W.code);
        release(GLFWBinding.KEY_A.code);
        release(GLFWBinding.KEY_S.code);
        release(GLFWBinding.KEY_D.code);
    }

    @Override
    public boolean handleMotionEvent(MotionEvent e) {
        int action   = e.getActionMasked();
        int actIndex = e.getActionIndex();
        int pid      = e.getPointerId(actIndex);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (pointerId != -1) return false;
                float x = e.getX(actIndex), y = e.getY(actIndex);
                if (!drawable.isPointOver(x, y)) return false;
                pointerId = pid;
                // A floating stick re-centres under the thumb even when the thumb lands on the
                // circle itself, so every touch starts neutral wherever it lands. In menus (zone
                // inactive) it is a plain fixed stick.
                if (isFloating() && parentView.isFloatZoneActive(this)) floatTo(x, y);
                else drawable.setInnerFromTouch(x, y);
                parentView.invalidate();
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (pointerId == -1) return false;
                int idx = e.findPointerIndex(pointerId);
                if (idx < 0) return false;

                float x = e.getX(idx), y = e.getY(idx);
                drawable.setInnerFromTouch(x, y);

                // normalised to [-1..1]
                float nx = drawable.getNormalizedX();
                float ny = drawable.getNormalizedY();

                // deadzone
                if (Math.abs(nx) < DEADZONE) nx = 0;
                if (Math.abs(ny) < DEADZONE) ny = 0;

                updateWasdFromStick(nx, ny);
                parentView.invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (pid != pointerId && action != MotionEvent.ACTION_CANCEL) return false;
                pointerId = -1;
                returnHome();
                drawable.resetInner();
                releaseAll();
                parentView.invalidate();
                return true;
            }
        }

        return false;
    }

    @Override
    public void draw(Canvas canvas) {
        // A floating stick at rest is its zone (InputControlsView.drawFloatZoneFill); drawn only while held.
        if (pointerId == -1 && parentView.showsZoneInsteadOfStick(this)) return;
        if (style == ControlElementDescription.Style.CONSOLE) {
            drawable.drawConsole(canvas, pointerId != -1 && !parentView.isEditMode());
        } else {
            drawable.draw(canvas);
        }
    }

    @Override
    public ControlElementDescription.Style[] getStyleChoices() {
        return ControlElementDescription.STICK_STYLES;
    }

    @Override
    public ControlElementDescription.Style getStyle() {
        return style;
    }

    @Override
    public void setStyle(ControlElementDescription.Style style) {
        this.style = ControlElementDescription.stickStyle(style);
        this.parentView.invalidate();
    }

    @Override
    public boolean isPointOver(float x, float y) {
        return drawable.isPointOver(x, y);
    }

    @Override
    public void setHighlighted(boolean highlighted) {
        drawable.setColorFilter(highlighted ? HIGHLIGHT_COLOR_FILTER : null);
        parentView.invalidate();
    }

    @Override
    public void setAlpha(int alpha) {
        drawable.setAlpha(alpha);
        parentView.invalidate();
    }

    @Override
    public int getAlpha() {
        return drawable.alpha;
    }

    @Override
    public void setScale(float value) {
        value = clamp(value, MIN_SCALE, MAX_SCALE);
        drawable.setScale(value);
        parentView.invalidate();
    }

    @Override
    public float getScale() {
        return drawable.scale;
    }

    @Override
    public void setCenterPosition(float x, float y) {
        drawable.setCenterPosition(x, y);
        parentView.invalidate();
    }

    @Override
    public void moveCenterPosition(float dx, float dy) {
        drawable.moveCenterPosition(dx, dy);
        parentView.invalidate();
    }

    @Override
    public float getCenterX() {
        return displaced ? homeX : drawable.outerCenterX;
    }

    @Override
    public ControlElementDescription describe() {
        // bindings must stay empty
        // getCenterX/Y, not the drawable: a floating stick may be away from home right now.
        return new ControlElementDescription(
                getCenterX() / parentView.layoutWidth(),
                getCenterY() / parentView.layoutHeight(),
                drawable.scale,
                Type.STICK_WASD,
                new GLFWBinding[0],
                null,
                drawable.color,
                drawable.alpha,
                InputType.MNK,
                ControlElementDescription.Icon.NO_ICON,
                false,
                sensitivity,
                style,
                null, false, false, false,
                floating, floatZone
        );
    }

    // ====================== Drawable: same as StickControlElement's ======================

    static class WasdStickDrawable {
        private static final int   PAINT_STROKE_WIDTH   = 3;
        private static final float OUTER_CIRCLE_RADIUS  = 160.f;
        private static final float INNER_CIRCLE_RADIUS  = 90.f;

        int color;
        int alpha;
        float scale;

        float outerRadius;
        float innerRadius;

        float outerCenterX;
        float outerCenterY;

        float innerCenterX;
        float innerCenterY;

        private final Paint fillPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ConsolePainter console = new ConsolePainter();

        private final InputControlsView parentView;

        WasdStickDrawable(InputControlsView parentView, ControlElementDescription desc) {
            this.parentView = parentView;

            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);

            setColor(desc.color);
            setAlpha(desc.alpha);
            setScale(desc.scale);

            // relative fields
            setCenterPosition(
                    desc.centerXRelative * parentView.getWidth(),
                    desc.centerYRelative * parentView.getHeight()
            );

            resetInner();
        }

        void setColor(int c) {
            color = c;
            fillPaint.setColor(c);
            strokePaint.setColor(c);
        }

        void setAlpha(int a) {
            alpha = a;
            fillPaint.setAlpha(a / 3);
            strokePaint.setAlpha(a);
        }

        void setColorFilter(@Nullable ColorFilter cf) {
            fillPaint.setColorFilter(cf);
            strokePaint.setColorFilter(cf);
            console.setColorFilter(cf);
        }

        void setScale(float s) {
            scale = s;
            float px = parentView.pixelScale * scale;
            outerRadius = OUTER_CIRCLE_RADIUS * px;
            innerRadius = INNER_CIRCLE_RADIUS * px;
        }

        void setCenterPosition(float x, float y) {
            outerCenterX = x;
            outerCenterY = y;
            resetInner();
        }

        void moveCenterPosition(float dx, float dy) {
            setCenterPosition(outerCenterX + dx, outerCenterY + dy);
        }

        void resetInner() {
            innerCenterX = outerCenterX;
            innerCenterY = outerCenterY;
        }

        boolean isPointOver(float x, float y) {
            float dx = x - outerCenterX;
            float dy = y - outerCenterY;
            return dx * dx + dy * dy <= outerRadius * outerRadius;
        }

        void setInnerFromTouch(float x, float y) {
            float dx = x - outerCenterX;
            float dy = y - outerCenterY;

            float max = outerRadius - innerRadius;
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len > max && len > 0.0001f) {
                float k = max / len;
                dx *= k;
                dy *= k;
            }

            innerCenterX = outerCenterX + dx;
            innerCenterY = outerCenterY + dy;
        }

        float getNormalizedX() {
            float max = (outerRadius - innerRadius);
            if (max <= 0.0001f) return 0f;
            return (innerCenterX - outerCenterX) / max;
        }

        float getNormalizedY() {
            float max = (outerRadius - innerRadius);
            if (max <= 0.0001f) return 0f;
            return (innerCenterY - outerCenterY) / max;
        }

        void draw(Canvas canvas) {
            strokePaint.setStrokeWidth(PAINT_STROKE_WIDTH * parentView.pixelScale);

            // outer
            canvas.drawCircle(outerCenterX, outerCenterY, outerRadius, strokePaint);
            canvas.drawCircle(outerCenterX, outerCenterY, outerRadius, fillPaint);

            // inner
            canvas.drawCircle(innerCenterX, innerCenterY, innerRadius, strokePaint);
            canvas.drawCircle(innerCenterX, innerCenterY, innerRadius, fillPaint);
        }

        /** CONSOLE style, same look as StickControlElement's (no letter: it always sends WASD). */
        void drawConsole(Canvas canvas, boolean pressed) {
            float ring = ConsolePainter.ringWidth(parentView.pixelScale, scale);
            console.circle(outerCenterX, outerCenterY, outerRadius);
            console.drawStickBase(canvas, color, alpha, pressed, ring);
            console.circle(innerCenterX, innerCenterY, innerRadius);
            console.drawStickKnob(canvas, color, alpha, ring);
        }
    }
}