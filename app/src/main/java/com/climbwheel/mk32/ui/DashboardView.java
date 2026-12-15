package com.climbwheel.mk32.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.climbwheel.mk32.model.TelemetrySnapshot;
import com.climbwheel.mk32.model.SavedMeasurement;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;

/**
 * Minimal 16:10 picture-in-picture dashboard for the MK32 1280x800 display.
 * The default view is full-screen video with a thickness card. Tapping the card
 * swaps the video and thickness panes without stopping telemetry processing.
 */
public final class DashboardView extends View {
    public interface ActionListener { void onAction(String action); }
    private enum StatusTone { GOOD, WARNING, BAD, NEUTRAL }

    private static final float DESIGN_W = 1600f;
    private static final float DESIGN_H = 1000f;
    private static final float HEADER_H = 82f;
    private static final long THICKNESS_HOLD_MS = ThicknessPlot.HOLD_MS;
    private long chartWindowMs = ChartZoom.DEFAULT_MS;
    private static final long COMPACT_CHART_WINDOW_MS = 10_000;

    private static final int HEADER = Color.rgb(7, 23, 38);
    private static final int PANEL = Color.rgb(9, 29, 47);
    private static final int GRID = Color.rgb(48, 73, 94);
    private static final int TEXT = Color.rgb(232, 240, 247);
    private static final int MUTED = Color.rgb(173, 190, 204);
    private static final int CYAN = Color.rgb(50, 224, 237);
    private static final int GREEN = Color.rgb(78, 231, 124);
    private static final int AMBER = Color.rgb(255, 179, 71);
    private static final int RED = Color.rgb(245, 73, 83);
    private static final int GRAY = Color.rgb(137, 156, 172);
    private static final int LIGHT_BACKGROUND = Color.rgb(243, 247, 249);
    private static final int LIGHT_CARD = Color.rgb(253, 254, 255);
    private static final int LIGHT_TEXT = Color.rgb(25, 42, 55);
    private static final int LIGHT_MUTED = Color.rgb(91, 111, 127);
    private static final int LIGHT_BORDER = Color.rgb(209, 220, 228);
    private static final int LIGHT_GRID = Color.rgb(211, 222, 229);
    private static final int TEAL = Color.rgb(0, 168, 184);
    private static final int LIGHT_GREEN = Color.rgb(32, 181, 88);
    private static final int LIGHT_AMBER = Color.rgb(239, 139, 16);
    private static final int LIGHT_RED = Color.rgb(218, 57, 70);
    private static final int LIGHT_GRAY = Color.rgb(143, 157, 168);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Map<String, RectF> actions = new HashMap<>();
    private ThicknessHistory thicknessHistory = new ThicknessHistory();
    private boolean savedDataView;
    private final SimpleDateFormat historyTimeFormat = new SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.CHINA);
    private final RectF chartTouchArea = new RectF();

    private TelemetrySnapshot telemetry = TelemetrySnapshot.builder().build();
    private ActionListener actionListener;
    private String communicationError;
    private long channelsAt;
    private int lightLevel = -1;
    private DashboardView liveSource;
    private int roundPoints;
    private long lastSampleMs;
    private float lastValue;
    private static final int BLUE = Color.rgb(0, 102, 202);

    public void followStatus(DashboardView source) { liveSource = source; }
    public void setChannels(int level, long at) {
        lightLevel = level;
        channelsAt = at;
        invalidate();
    }

    private boolean channelsFresh() {
        return channelsAt > 0 && SystemClock.elapsedRealtime() - channelsAt < 1000;
    }

    public String recordingLabel() {
        if (!roundRunning) return "未在记录";
        if (!channelsFresh() && telemetry.linkState != TelemetrySnapshot.LinkState.DEMO) return "拨杆信号中断";
        if (roundPoints == 0) return "等待有效读数";
        return isThicknessFresh(System.currentTimeMillis()) ? "正在记录" : "等待读数";
    }
    private boolean videoPrimary = true;
    private volatile boolean videoStreamAvailable;
    private int remoteBattery = -1;
    private String transientMessage;
    private long transientMessageUntil;
    private long lastThicknessDataMs;
    private TelemetrySnapshot.MeasureState previousMeasureState = TelemetrySnapshot.MeasureState.STOPPED;
    private boolean roundRunning;
    private long roundStartMs;
    private long roundStopMs;
    private boolean chartLive = true;
    private long historicalChartEndMs;
    private long selectedSampleMs;
    private boolean chartGesture;
    private boolean chartMoved;
    private float chartDownX;
    private long chartDragStartEndMs;
    private float scale = 1f;
    private float offsetX;
    private float offsetY;
    private long touchDownAt;
    private String pressedAction;
    private final ScaleGestureDetector scaleDetector;
    private boolean scalingGesture;

    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            invalidate();
            postDelayed(this, 250);
        }
    };

    public DashboardView(Context context) {
        super(context);
        setBackgroundColor(Color.TRANSPARENT);
        // CLEAR must operate on this view's content, including the white data-page background.
        // A separate empty saveLayer inside clear() cannot erase that background.
        setLayerType(View.LAYER_TYPE_HARDWARE, null);
        gridPaint.setColor(GRID);
        gridPaint.setStrokeWidth(1f);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                        float x = (detector.getFocusX() - offsetX) / scale;
                        float y = (detector.getFocusY() - offsetY) / scale;
                        if (videoPrimary || !chartTouchArea.contains(x, y)) return false;
                        scalingGesture = true;
                        chartMoved = true;
                        pressedAction = null;
                        return true;
                    }

                    @Override public boolean onScale(ScaleGestureDetector detector) {
                        float x = (detector.getFocusX() - offsetX) / scale;
                        zoomChart(detector.getScaleFactor(),
                                (x - chartTouchArea.left) / chartTouchArea.width());
                        return true;
                    }
                });
    }

    public void setActionListener(ActionListener listener) { actionListener = listener; }

    /** A separate read-only view: live reception and recording remain in the underlying activity. */
    public void setSavedMeasurement(SavedMeasurement saved, TelemetrySnapshot current) {
        savedDataView = true;
        videoPrimary = false;
        telemetry = current == null ? TelemetrySnapshot.builder().build() : current;
        thicknessHistory = new ThicknessHistory(false);
        for (int i = 0; i < saved.timestamps.length; i++) {
            thicknessHistory.add(saved.timestamps[i], saved.values[i]);
        }
        roundPoints = saved.values.length;
        roundStartMs = saved.startMs;
        roundStopMs = saved.endMs;
        roundRunning = false;
        chartLive = false;
        historicalChartEndMs = roundStartMs + chartWindowMs;
        invalidate();
    }

    public void updateDeviceStatus(TelemetrySnapshot value) {
        telemetry = value;
        invalidate();
    }

    public void setTelemetry(TelemetrySnapshot value) {
        telemetry = value;
        communicationError = null;
        if (value.measureState != previousMeasureState) {
            if (value.measureState == TelemetrySnapshot.MeasureState.RUNNING) {
                beginMeasurementRound(value.timestampMs);
            } else {
                finishMeasurementRound(value.timestampMs);
            }
            previousMeasureState = value.measureState;
        }
        if (roundRunning && value.thicknessDataMs >= roundStartMs
                && value.thicknessDataMs > lastThicknessDataMs
                && thicknessHistory.add(value.thicknessDataMs, value.thickness)) {
            lastThicknessDataMs = value.thicknessDataMs;
            if (roundPoints++ == 0) roundStartMs = value.thicknessDataMs;
            lastSampleMs = value.thicknessDataMs;
            lastValue = value.thickness;
            if (chartLive) selectedSampleMs = 0;
        } else if (value.thicknessDataMs > lastThicknessDataMs) {
            // Consume out-of-round messages so a later heartbeat cannot add them to a new round.
            lastThicknessDataMs = value.thicknessDataMs;
        }
        postInvalidateOnAnimation();
    }

    private void beginMeasurementRound(long timestampMs) {
        thicknessHistory.clear();
        roundRunning = true;
        roundPoints = 0;
        lastSampleMs = 0;
        roundStartMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        roundStopMs = 0;
        chartLive = true;
        historicalChartEndMs = 0;
        selectedSampleMs = 0;
    }

    private void finishMeasurementRound(long timestampMs) {
        if (roundStartMs == 0) return;
        roundRunning = false;
        roundStopMs = Math.max(roundStartMs, timestampMs);
        chartLive = true;
        historicalChartEndMs = 0;
        selectedSampleMs = 0;
    }

    public void setCommunicationError(String value) {
        communicationError = value;
        postInvalidateOnAnimation();
    }

    public void setRemoteBattery(int value) {
        remoteBattery = value >= 0 ? Math.min(100, value) : -1;
        postInvalidateOnAnimation();
    }

    public void setVideoStreamAvailable(boolean value) {
        videoStreamAvailable = value;
        postInvalidateOnAnimation();
    }

    public void showMessage(String value) {
        transientMessage = value;
        transientMessageUntil = SystemClock.uptimeMillis() + 3200;
        postInvalidateOnAnimation();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(statusTicker);
        post(statusTicker);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(statusTicker);
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        scale = Math.min(getWidth() / DESIGN_W, getHeight() / DESIGN_H);
        offsetX = (getWidth() - DESIGN_W * scale) / 2f;
        offsetY = (getHeight() - DESIGN_H * scale) / 2f;

        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        canvas.save();
        canvas.translate(offsetX, offsetY);
        canvas.scale(scale, scale);
        actions.clear();

        if (videoPrimary) drawVideoPrimary(canvas); else drawDataPrimary(canvas);
        drawHeader(canvas);
        drawTransientMessage(canvas);
        canvas.restore();
    }

    private void drawHeader(Canvas c) {
        boolean light = !videoPrimary;
        int headerBackground = light ? LIGHT_CARD : HEADER;
        int headerText = light ? LIGHT_TEXT : Color.WHITE;
        int headerMuted = light ? LIGHT_MUTED : MUTED;
        fill(c, headerBackground, 0, 0, DESIGN_W, HEADER_H, 0);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(light ? LIGHT_BORDER : Color.rgb(55, 77, 96));
        paint.setStrokeWidth(1.2f);
        c.drawLine(0, HEADER_H, DESIGN_W, HEADER_H, paint);
        text(c, "磁轮检测机器人", 24, 53, 29, headerText, Paint.Align.LEFT, true);

        long now = System.currentTimeMillis();
        DashboardView live = liveSource == null ? this : liveSource;
        TelemetrySnapshot t = live.telemetry;
        boolean demo = t.linkState == TelemetrySnapshot.LinkState.DEMO;
        boolean rc = live.channelsFresh();
        boolean healthy = live.lightLevel >= 0 && t.hasVehicleFeedback(now) && live.videoStreamAvailable
                && live.communicationError == null && rc;
        if (demo) text(c, "演示数据", 790, 50, 23, light ? LIGHT_AMBER : AMBER, Paint.Align.CENTER, true);
        drawLink(c, 1106, statusColor(healthy ? StatusTone.GOOD : StatusTone.BAD, light));
        register("device_status", new RectF(1065, 0, 1147, HEADER_H));
        drawBatteryStatus(c, 1166, live.remoteBattery, light);
        c.save();
        c.scale(.88f, .88f, 1326, 41);
        drawBulb(c, 1326, rc ? live.lightLevel : -1, light);
        c.restore();
        boolean speedKnown = (demo || TelemetrySnapshot.fresh(now, t.speedMs))
                && !Float.isNaN(t.speed) && !Float.isInfinite(t.speed);
        text(c, speedKnown ? String.format(Locale.CHINA, "%.2f m/s", t.speed) : "0.00 m/s",
                1434, 50, 23, speedKnown ? headerText : headerMuted, Paint.Align.CENTER, true);
        ProbeState probe = live.probeState(now);
        int ink = probe == ProbeState.READY ? (light ? 0xff0baf59 : 0xff37d577)
                : probe == ProbeState.WAITING ? (light ? 0xffd59300 : 0xffffc335)
                : (light ? 0xff65788a : 0xff8697a6);
        drawProbe(c, 1541, ink);
        register("probe_status", new RectF(1500, 0, 1582, HEADER_H));
    }

    private ProbeState probeState(long now) {
        return ProbeState.resolve(telemetry, now, channelsFresh(), isThicknessFresh(now));
    }

    private void drawLink(Canvas c, float x, int ink) {
        c.save();
        c.translate(x, HEADER_H / 2);
        c.rotate(-43);
        c.scale(1.25f, 1.25f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.6f);
        paint.setColor(ink);
        Paint.Cap cap = paint.getStrokeCap();
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 2; i++) {
            c.drawArc(-17.3f, -7.3f, -2.7f, 7.3f, 90, 180, false, paint);
            c.drawLine(-10, -7.3f, -4, -7.3f, paint);
            c.drawLine(-10, 7.3f, -4, 7.3f, paint);
            c.rotate(180);
        }
        c.drawLine(-8, 0, 8, 0, paint);
        paint.setStrokeCap(cap);
        paint.setStyle(Paint.Style.FILL);
        c.restore();
    }

    // One side profile in a 40-unit square. Only the tint changes with state.
    private void drawProbe(Canvas c, float x, int ink) {
        c.save();
        c.translate(x - 25, HEADER_H / 2 - 25);
        c.scale(1.25f, 1.25f);
        paint.setColor(ink);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.1f);
        Path cable = new Path();
        cable.moveTo(1.5f, 22);
        cable.quadTo(3, 20, 10, 20);
        c.drawPath(cable, paint);
        circle(c, ink, 1.5f, 22, 1.55f);
        fill(c, ink, 8, 15.5f, 15, 24.5f, 1.4f);
        fill(c, ink, 12, 12, 26, 28, 3);
        fill(c, ink, 20, 12, 26, 28, 0);
        fill(c, ink, 27.5f, 12, 29.3f, 28, 0);
        fill(c, ink, 30.8f, 12, 33, 28, .5f);
        fill(c, ink, 34.5f, 10.5f, 40, 29.5f, 1.5f);
        c.restore();
    }

    private void drawBulb(Canvas c, float x, int level, boolean light) {
        int ink = level > 0 ? (light ? 0xff00a75a : 0xff33e487)
                : (light ? 0xff667583 : 0xff85939f);
        Path bulb = new Path();
        bulb.moveTo(x - 7, 51);
        bulb.cubicTo(x - 7, 45, x - 17, 43, x - 17, 33);
        bulb.cubicTo(x - 17, 10, x + 17, 10, x + 17, 33);
        bulb.cubicTo(x + 17, 43, x + 7, 45, x + 7, 51);
        bulb.close();
        paint.setColor(ink);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.8f);
        c.drawPath(bulb, paint);
        paint.setStyle(Paint.Style.FILL);
        if (level > 0) {
            c.save();
            if (level == 1) c.clipRect(x - 20, 33, x + 20, 54);
            c.drawPath(bulb, paint);
            c.restore();
        }
        fill(c, ink, x - 8, 55, x + 8, 59, 2);
        fill(c, ink, x - 5, 61, x + 5, 64, 2);
        if (level < 0) text(c, "?", x, 41, 20, ink, Paint.Align.CENTER, true);
    }

    private void explainDevice() {
        DashboardView live = liveSource == null ? this : liveSource;
        long now = System.currentTimeMillis();
        String reason = !live.channelsFresh() ? "未收到拨杆信号" :
                live.lightLevel < 0 ? "灯光拨杆信号异常" :
                !TelemetrySnapshot.fresh(now, live.telemetry.nxHeartbeatMs) ? "未收到机器人信号" :
                !live.telemetry.hasVehicleFeedback(now) ? "车辆状态异常或尚未收到反馈" :
                live.communicationError != null ? "通信异常" :
                !live.videoStreamAvailable ? "暂无视频画面" :
                live.telemetry.vehicleState == TelemetrySnapshot.VehicleState.UNLOCKED
                        ? "互联就绪 · 已解锁" : "互联就绪 · 待解锁";
        showMessage(reason);
    }

    private void drawVideoPrimary(Canvas c) {
        RectF video = new RectF(0, HEADER_H, DESIGN_W, DESIGN_H);
        drawVideoSurface(c, video, false);

        RectF mini = new RectF(1190, 650, 1572, 968);
        drawThicknessCard(c, mini);
        register("swap_view", mini);
    }

    private void drawDataPrimary(Canvas c) {
        fill(c, LIGHT_BACKGROUND, 0, HEADER_H, DESIGN_W, DESIGN_H, 0);
        fill(c, LIGHT_CARD, 18, 103, 1582, 976, 18);
        stroke(c, LIGHT_BORDER, 18, 103, 1582, 976, 18, 1.2f);

        long now = System.currentTimeMillis();
        text(c, savedDataView ? "历史厚度" : "实时厚度", 46, 174, 34, LIGHT_TEXT, Paint.Align.LEFT, true);
        String value = reading(now);
        float size = fittedSize(value, 70, 202, true);
        text(c, value, 212, 184, size, 0xff009aac, Paint.Align.LEFT, true);
        text(c, "μm", 223 + measureText(value, size, true), 184, 30, LIGHT_TEXT, Paint.Align.LEFT, false);
        long end = chartEndMs(now);
        ThicknessHistory.Stats stats = thicknessHistory.stats(end - chartWindowMs, end);
        drawStatistic(c, 490, "最小值", stats.minimum);
        drawStatistic(c, 694, "最大值", stats.maximum);
        drawStatistic(c, 898, "平均值", stats.average);
        RectF history = new RectF(1120, 123, 1560, 205);
        fill(c, 0xffe5f6fb, history.left, history.top, history.right, history.bottom, 14);
        stroke(c, TEAL, history.left, history.top, history.right, history.bottom, 14, 1.4f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        paint.setColor(BLUE);
        c.drawCircle(1256, 164, 17, paint);
        c.drawLine(1256, 152, 1256, 164, paint);
        c.drawLine(1256, 164, 1265, 168, paint);
        text(c, savedDataView ? "返回测量" : "历史数据", 1292, 175, 31,
                LIGHT_TEXT, Paint.Align.LEFT, true);
        register(savedDataView ? "history_close" : "history_open", history);
        chartButton(c, "chart_zoom_in", "放大 ＋", 120, 268);
        chartButton(c, "chart_zoom_out", "缩小 −", 286, 434);
        chartButton(c, "chart_zoom_reset", "复位", 452, 582);
        text(c, String.format(Locale.CHINA, "%.1f 秒/屏", chartWindowMs / 1000f),
                606, 256, 22, LIGHT_MUTED, Paint.Align.LEFT, false);
        if (!chartLive && !savedDataView) chartButton(c, "chart_live", "回到实时", 891, 1075);

        drawSessionPanel(c, now);
        RectF chart = new RectF(126, 313, 1095, 894);
        chartTouchArea.set(chart);
        drawTimeSeriesChart(c, chart, false, now);
        if (!savedDataView) {
            RectF mini = new RectF(1120, 698, 1560, 946);
            drawVideoSurface(c, mini, true);
            register("swap_view", mini);
        } else {
            text(c, "记录开始时间", 1168, 607, 23, LIGHT_MUTED, Paint.Align.LEFT, false);
            text(c, historyTimeFormat.format(new Date(roundStartMs)), 1168, 654, 24, LIGHT_TEXT, Paint.Align.LEFT, true);
            text(c, "当前测量 · " + liveSource.recordingLabel(), 1168, 860, 22, BLUE, Paint.Align.LEFT, true);
        }
    }

    private float fittedSize(String value, float size, float width, boolean bold) {
        return size * Math.min(1f, width / Math.max(1f, measureText(value, size, bold)));
    }

    private void drawStatistic(Canvas c, float left, String title, float value) {
        fill(c, 0xffc8d4df, left, 126, left + 1.6f, 194, 0);
        text(c, title, left + 102, 137, 22, 0xff46596b, Paint.Align.CENTER, false);
        String number = String.format(Locale.CHINA, "%.1f", value);
        text(c, number, left + 102, 192, fittedSize(number, 49, 180, true),
                0xff102135, Paint.Align.CENTER, true);
    }

    private void drawSessionPanel(Canvas c, long now) {
        final int background = 0xffedf3f8;
        final int label = 0xff394b5d;
        final int number = 0xff102135;
        fill(c, background, 1120, 230, 1560, 562, 20);
        fill(c, LIGHT_GRID, 1146, 330, 1534, 332, 0);
        fill(c, LIGHT_GRID, 1146, 445, 1534, 447, 0);

        text(c, savedDataView ? "历史测量" : "本次测量", 1146, 292, 31,
                number, Paint.Align.LEFT, true);
        String status = savedDataView ? "历史回放" : recordingLabel();
        boolean recording = roundRunning && roundPoints > 0 && isThicknessFresh(now);
        int color = savedDataView ? BLUE : !roundRunning ? LIGHT_MUTED
                : recording ? 0xff008342 : 0xff995900;
        float statusSize = fittedSize(status, 27, 214, false);
        float dotX = 1534 - measureText(status, statusSize, false) - 23;
        circle(c, color, dotX, 281, 9);
        text(c, status, 1534, 290, statusSize, color, Paint.Align.RIGHT, false);

        // Stopwatch and sample markers share the same aligned icon column.
        paint.setColor(label);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        c.drawCircle(1168, 391, 16, paint);
        c.drawLine(1168, 369, 1168, 375, paint);
        c.drawLine(1163, 369, 1173, 369, paint);
        c.drawLine(1179, 379, 1183, 375, paint);
        c.drawLine(1168, 381, 1168, 391, paint);
        c.drawLine(1168, 391, 1174, 391, paint);
        c.drawLine(1149, 503, 1187, 503, paint);
        for (int x = 1149; x <= 1187; x += 19) {
            circle(c, label, x, 503, 6);
            circle(c, background, x, 503, 3);
        }
        text(c, "测量时长", 1210, 397, 25, label, Paint.Align.LEFT, false);
        text(c, "有效点数", 1210, 512, 25, label, Paint.Align.LEFT, false);
        String elapsed = duration(roundElapsedMs(now));
        text(c, elapsed, 1534, 404, fittedSize(elapsed, 44, 204, true),
                number, Paint.Align.RIGHT, true);
        String points = String.valueOf(roundPoints);
        text(c, points, 1494, 519, fittedSize(points, 44, 164, true),
                number, Paint.Align.RIGHT, true);
        text(c, "点", 1534, 517, 28, label, Paint.Align.RIGHT, true);
    }

    public static String duration(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        return String.format(Locale.CHINA, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private void drawThicknessCard(Canvas c, RectF r) {
        boolean pressed = "swap_view".equals(pressedAction);
        fill(c, pressed ? Color.rgb(238, 249, 250) : LIGHT_CARD,
                r.left, r.top, r.right, r.bottom, 20);
        stroke(c, pressed ? TEAL : LIGHT_BORDER,
                r.left, r.top, r.right, r.bottom, 20, pressed ? 2.5f : 1.5f);

        String value = reading(System.currentTimeMillis());
        float size = Math.min(126f, r.height() * .43f);
        float unitSize = size * .40f;
        float gap = 12f;
        float width = measureText(value, size, true) + gap + measureText("μm", unitSize, false);
        if (width > r.width() - 32f) {
            float ratio = (r.width() - 32f) / width;
            size *= ratio;
            unitSize *= ratio;
            width = measureText(value, size, true) + gap + measureText("μm", unitSize, false);
        }
        float left = r.centerX() - width / 2f;
        float baseline = r.centerY() + size * .34f;
        text(c, value, left, baseline, size, LIGHT_TEXT, Paint.Align.LEFT, true);
        text(c, "μm", left + measureText(value, size, true) + gap,
                baseline, unitSize, LIGHT_TEXT, Paint.Align.LEFT, false);
    }

    private void drawVideoSurface(Canvas c, RectF r, boolean compact) {
        float radius = compact ? 20 : 0;
        if (videoStreamAvailable) {
            clear(c, r, radius);
            if (compact) {
                fill(c, 0x99091a29, r.left + 12, r.top + 12, r.left + 142, r.top + 53, 10);
                text(c, "实时画面", r.left + 77, r.top + 41, 22, Color.WHITE, Paint.Align.CENTER, true);
            }
        } else {
            fill(c, 0xff090e14, r.left, r.top, r.right, r.bottom, radius);
            c.save();
            c.translate(r.centerX(), r.centerY());
            if (compact) c.scale(.59f, .59f);
            stroke(c, 0xffbdc5cf, -54, -76, 17, -13, 8, 5);
            paint.setStrokeWidth(5);
            paint.setColor(0xffbdc5cf);
            c.drawLine(17, -53, 49, -74, paint);
            c.drawLine(49, -74, 49, -16, paint);
            c.drawLine(49, -16, 17, -37, paint);
            c.drawLine(-53, 4, 32, -92, paint);
            text(c, "暂无视频画面", 0, 78, 48, Color.WHITE, Paint.Align.CENTER, true);
            text(c, "正在自动重连…", 0, 147, 33, 0xffbdc5cf, Paint.Align.CENTER, false);
            c.restore();
        }
        if (compact) stroke(c, "swap_view".equals(pressedAction) ? CYAN : LIGHT_BORDER,
                r.left, r.top, r.right, r.bottom, radius, 2);
    }

    private void drawTimeSeriesChart(Canvas c, RectF r, boolean compact, long nowMs) {
        gridPaint.setColor(LIGHT_GRID);
        long windowMs = compact ? COMPACT_CHART_WINDOW_MS : chartWindowMs;
        long endMs = compact ? liveChartEnd(nowMs, COMPACT_CHART_WINDOW_MS) : chartEndMs(nowMs);
        long startMs = endMs - windowMs;
        ThicknessHistory.Stats stats = thicknessHistory.stats(startMs, endMs);
        long anchor = roundRunning ? nowMs : Math.max(roundStartMs, roundStopMs);
        List<ThicknessPlot.Point> visible = ThicknessPlot.build(thicknessHistory.samples(),
                roundStartMs > 0 ? Math.max(roundStartMs, startMs) : startMs,
                thicknessHistory.isEmpty() ? endMs : Math.min(anchor, endMs));

        float margin = Math.max(1f, (stats.maximum - stats.minimum) * .3f);
        float minY = stats.count == 0 ? 0 : (float) Math.floor(stats.minimum - margin);
        float maxY = stats.count == 0 ? 10 : (float) Math.ceil(stats.maximum + margin);

        int lastMeasured = -1;
        for (int i = 0; i < visible.size(); i++) {
            ThicknessPlot.Point point = visible.get(i);
            if (point.measured) lastMeasured = i;
            if (point.timeMs < startMs - ThicknessPlot.HOLD_MS) continue;
            minY = Math.min(minY, point.value);
            maxY = Math.max(maxY, point.value);
        }

        // A return to zero can make the spread of real samples tiny relative to the axis.
        if (stats.count > 0) {
            maxY = Math.max(maxY, (float) Math.ceil(stats.maximum + (stats.maximum - minY) * .1f));
        }

        int divisionsX = compact ? 3 : 5;
        int divisionsY = compact ? 2 : 4;
        for (int i = 0; i <= divisionsX; i++) {
            float fraction = i / (float) divisionsX;
            float x = r.left + fraction * r.width();
            c.drawLine(x, r.top, x, r.bottom, gridPaint);
            if (!compact) {
                long tickMs = startMs + Math.round(fraction * windowMs);
                Paint.Align align = i == 0 ? Paint.Align.LEFT
                        : i == divisionsX ? Paint.Align.RIGHT : Paint.Align.CENTER;
                long originMs = roundStartMs > 0 ? roundStartMs : startMs;
                text(c, windowMs < 5000 ? formatElapsed(Math.max(0, tickMs - originMs)) : duration(Math.max(0, tickMs - originMs)), x, r.bottom + 31,
                        15, LIGHT_MUTED, align, false);
            }
        }
        for (int i = 0; i <= divisionsY; i++) {
            float fraction = i / (float) divisionsY;
            float y = r.top + fraction * r.height();
            c.drawLine(r.left, y, r.right, y, gridPaint);
            if (!compact) {
                float tick = maxY - fraction * (maxY - minY);
                text(c, String.format(Locale.CHINA, "%.1f", tick), r.left - 18, y + 6,
                        15, LIGHT_MUTED, Paint.Align.RIGHT, false);
            }
        }
        paint.setColor(Color.rgb(132, 151, 164));
        paint.setStrokeWidth(1.3f);
        c.drawLine(r.left, r.top, r.left, r.bottom, paint);
        c.drawLine(r.left, r.bottom, r.right, r.bottom, paint);

        if (!compact) {
            c.save();
            c.rotate(-90, r.left - 92, r.centerY());
            text(c, "厚度 / μm", r.left - 92, r.centerY() + 7,
                    18, LIGHT_TEXT, Paint.Align.CENTER, false);
            c.restore();
        }

        if (visible.isEmpty()) return;
        float[] xs = new float[visible.size()];
        float[] ys = new float[visible.size()];
        float[] slopes = new float[visible.size()];
        for (int i = 0; i < visible.size(); i++) {
            ThicknessPlot.Point sample = visible.get(i);
            xs[i] = r.left + (sample.timeMs - startMs) * r.width() / windowMs;
            ys[i] = valueY(sample.value, minY, maxY, r);
        }
        for (int i = 0; i < visible.size(); i++) {
            boolean before = i > 0;
            boolean after = i + 1 < visible.size();
            if (before && after) slopes[i] = SmoothCurve.tangent(
                    xs[i - 1], ys[i - 1], xs[i], ys[i], xs[i + 1], ys[i + 1]);
            else if (before && xs[i] > xs[i - 1])
                slopes[i] = (ys[i] - ys[i - 1]) / (xs[i] - xs[i - 1]);
            else if (after && xs[i + 1] > xs[i])
                slopes[i] = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]);
        }
        Path path = new Path();
        for (int i = 0; i < visible.size(); i++) {
            if (i == 0) path.moveTo(xs[i], ys[i]);
            else {
                float third = (xs[i] - xs[i - 1]) / 3f;
                path.cubicTo(xs[i - 1] + third, ys[i - 1] + slopes[i - 1] * third,
                        xs[i] - third, ys[i] - slopes[i] * third, xs[i], ys[i]);
            }
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(compact ? 2.2f : 3.0f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(TEAL);
        int chartClip = c.save();
        c.clipRect(r.left, r.top, r.right, r.bottom + paint.getStrokeWidth() / 2f);
        c.drawPath(path, paint);
        c.restoreToCount(chartClip);
        paint.setStyle(Paint.Style.FILL);

        float lastLabelRight = -Float.MAX_VALUE;
        for (int i = 0; i < visible.size(); i++) {
            if (!visible.get(i).measured || xs[i] < r.left || xs[i] > r.right) continue;
            circle(c, Color.WHITE, xs[i], ys[i], 6f);
            boolean key = i == lastMeasured || visible.get(i).value == stats.minimum
                    || visible.get(i).value == stats.maximum;
            circle(c, key ? BLUE : TEAL, xs[i], ys[i], 5f);
            if (!key || (i != lastMeasured && xs[i] > xs[lastMeasured] - 90)) continue;
            String label = String.format(Locale.CHINA, "%.1f", visible.get(i).value);
            float half = measureText(label, 18f, true) / 2f;
            float labelX = Math.max(r.left + half, Math.min(r.right - half, xs[i]));
            // Keep each label immediately above its own sample, never stack it over another dot.
            if (labelX - half < lastLabelRight + 6f) continue;
            float baseline = Math.max(r.top + 24f, ys[i] - 18f);
            fill(c, Color.argb(235, 253, 254, 255), labelX - half - 4f,
                    baseline - 22f, labelX + half + 4f, baseline + 3f, 4f);
            paint.setColor(BLUE);
            paint.setStrokeWidth(1f);
            c.drawLine(xs[i], ys[i] - 7f, labelX, baseline + 5f, paint);
            text(c, label, labelX, baseline, 18f, BLUE, Paint.Align.CENTER, true);
            lastLabelRight = labelX + half;
        }

        if (!compact && selectedSampleMs > 0) {
            ThicknessHistory.Sample selected = thicknessHistory.nearest(
                    selectedSampleMs, startMs, endMs);
            if (selected != null) drawSelectedSample(c, r, selected, startMs, windowMs, minY, maxY);
        }
    }

    private void drawSelectedSample(Canvas c, RectF r, ThicknessHistory.Sample sample,
                                    long startMs, long windowMs, float minY, float maxY) {
        float x = r.left + (sample.timestampMs - startMs) * r.width() / windowMs;
        float y = valueY(sample.value, minY, maxY, r);
        paint.setColor(Color.argb(150, 130, 208, 226));
        paint.setStrokeWidth(1.2f);
        c.drawLine(x, r.top, x, r.bottom, paint);
        circle(c, Color.WHITE, x, y, 8f);
        circle(c, LIGHT_RED, x, y, 5f);

        String label = formatElapsed(Math.max(0, sample.timestampMs - roundStartMs)) + "   "
                + String.format(Locale.CHINA, "%.1f μm", sample.value);
        float boxWidth = Math.max(205f, measureText(label, 17, true) + 30f);
        float left = Math.max(r.left + 6, Math.min(x - boxWidth / 2f, r.right - boxWidth - 6));
        float top = Math.max(r.top + 8, y - 62);
        fill(c, Color.argb(245, 10, 37, 57), left, top, left + boxWidth, top + 43, 9);
        stroke(c, TEAL, left, top, left + boxWidth, top + 43, 9, 1.2f);
        text(c, label, left + boxWidth / 2f, top + 28, 17, TEXT, Paint.Align.CENTER, true);
    }

    private static float valueY(float value, float minimum, float maximum, RectF area) {
        float normalized = (value - minimum) / (maximum - minimum);
        normalized = Math.max(0f, Math.min(1f, normalized));
        return area.bottom - normalized * area.height();
    }

    private boolean isThicknessFresh(long nowMs) {
        return roundRunning && lastSampleMs > 0 && nowMs >= lastSampleMs
                && nowMs - lastSampleMs < THICKNESS_HOLD_MS
                && (telemetry.linkState == TelemetrySnapshot.LinkState.DEMO || channelsFresh())
                && (telemetry.readyMs == 0 || TelemetrySnapshot.fresh(nowMs, telemetry.readyMs));
    }

    private float displayedThickness(long nowMs) {
        if (savedDataView) {
            long end = chartEndMs(nowMs);
            ThicknessHistory.Sample selected = thicknessHistory.nearest(
                    selectedSampleMs > 0 ? selectedSampleMs : end,
                    end - chartWindowMs, end);
            return selected == null ? Float.NaN : selected.value;
        }
        return isThicknessFresh(nowMs) ? lastValue : Float.NaN;
    }

    private String reading(long now) {
        float value = displayedThickness(now);
        return Float.isNaN(value) ? "0.0" : String.format(Locale.CHINA, "%.1f", value);
    }

    private long chartEndMs(long nowMs) {
        if (chartLive || historicalChartEndMs <= 0) return liveChartEnd(nowMs, chartWindowMs);
        return clampHistoricalEnd(historicalChartEndMs, nowMs);
    }

    private long clampHistoricalEnd(long requested, long nowMs) {
        long maximumEnd = liveChartEnd(nowMs, chartWindowMs);
        long earliest = roundStartMs > 0 ? roundStartMs : thicknessHistory.firstTimestampMs();
        long minimumEnd = earliest > 0 ? earliest + chartWindowMs : maximumEnd;
        if (minimumEnd > maximumEnd) minimumEnd = maximumEnd;
        return Math.max(minimumEnd, Math.min(maximumEnd, requested));
    }

    private long liveChartEnd(long nowMs, long windowMs) {
        if (roundStartMs <= 0) return nowMs;
        long anchor = roundRunning ? nowMs : Math.max(roundStartMs, roundStopMs);
        return Math.max(roundStartMs + windowMs, anchor);
    }

    private long roundElapsedMs(long nowMs) {
        if (roundStartMs <= 0 || roundPoints == 0) return 0;
        long end = roundRunning ? nowMs : Math.max(roundStartMs, roundStopMs);
        return Math.max(0, end - roundStartMs);
    }

    private static String formatElapsed(long elapsedMs) {
        long totalTenths = Math.max(0, elapsedMs) / 100;
        long hours = totalTenths / 36_000;
        long minutes = (totalTenths / 600) % 60;
        long seconds = (totalTenths / 10) % 60;
        long tenths = totalTenths % 10;
        if (hours > 0) {
            return String.format(Locale.CHINA, "%02d:%02d:%02d.%d", hours, minutes, seconds, tenths);
        }
        return String.format(Locale.CHINA, "%02d:%02d.%d", minutes, seconds, tenths);
    }

    private static int statusColor(StatusTone tone, boolean light) {
        if (!light) {
            if (tone == StatusTone.GOOD) return GREEN;
            if (tone == StatusTone.WARNING) return AMBER;
            if (tone == StatusTone.BAD) return RED;
            return GRAY;
        }
        if (tone == StatusTone.GOOD) return LIGHT_GREEN;
        if (tone == StatusTone.WARNING) return LIGHT_AMBER;
        if (tone == StatusTone.BAD) return LIGHT_RED;
        return LIGHT_GRAY;
    }

    private void drawBatteryStatus(Canvas c, float x, int percent, boolean light) {
        int muted = light ? LIGHT_MUTED : MUTED;
        stroke(c, muted, x, 28.5f, x + 37.5f, 53.5f, 4, 2.4f);
        fill(c, muted, x + 41, 36, x + 44, 46, 1);
        float width = 30f * Math.max(0, Math.min(100, percent)) / 100f;
        fill(c, statusColor(percent < 20 ? StatusTone.BAD : StatusTone.GOOD, light),
                x + 4, 32.5f, x + 4 + width, 49.5f, 2);
        text(c, percent < 0 ? "—" : percent + "%", x + 54, 50, 23,
                light ? LIGHT_TEXT : TEXT, Paint.Align.LEFT, false);
    }

    private void drawTransientMessage(Canvas c) {
        String message = communicationError != null ? "通信错误：" + communicationError : transientMessage;
        if (message == null) return;
        if (communicationError == null && SystemClock.uptimeMillis() >= transientMessageUntil) {
            transientMessage = null;
            return;
        }
        float width = Math.min(900f, Math.max(390f, message.length() * 25f));
        float left = (DESIGN_W - width) / 2f;
        fill(c, Color.argb(235, 4, 17, 29), left, 894, left + width, 958, 12);
        stroke(c, communicationError == null ? Color.rgb(85, 111, 132) : RED,
                left, 894, left + width, 958, 12, 1.5f);
        text(c, message, DESIGN_W / 2f, 935, 20, Color.WHITE, Paint.Align.CENTER, true);
    }

    private void register(String action, RectF area) { actions.put(action, new RectF(area)); }

    private void chartButton(Canvas c, String action, String label, float left, float right) {
        RectF area = new RectF(left, 217, right, 273);
        fill(c, 0xffe5f6fb, left, area.top, right, area.bottom, 10);
        stroke(c, LIGHT_BORDER, left, area.top, right, area.bottom, 10, 1.2f);
        text(c, label, area.centerX(), 254, 22, LIGHT_TEXT, Paint.Align.CENTER, true);
        register(action, area);
    }

    private void zoomChart(float factor, float focus) {
        long now = System.currentTimeMillis();
        long oldEnd = chartEndMs(now);
        long oldWindow = chartWindowMs;
        chartWindowMs = ChartZoom.scale(oldWindow, factor);
        if (!chartLive) historicalChartEndMs = clampHistoricalEnd(
                ChartZoom.anchoredEnd(oldEnd, oldWindow, chartWindowMs, focus), now);
        selectedSampleMs = 0;
        postInvalidateOnAnimation();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        if (scalingGesture) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                scalingGesture = false;
                chartGesture = false;
                chartMoved = false;
                pressedAction = null;
            }
            return true;
        }
        float x = (event.getX() - offsetX) / scale;
        float y = (event.getY() - offsetY) / scale;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchDownAt = SystemClock.uptimeMillis();
            if (!videoPrimary && chartTouchArea.contains(x, y)) {
                chartGesture = true;
                chartMoved = false;
                chartDownX = x;
                chartDragStartEndMs = chartEndMs(System.currentTimeMillis());
                pressedAction = null;
                return true;
            }
            pressedAction = actionAt(x, y);
            invalidate();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && chartGesture) {
            float deltaX = x - chartDownX;
            if (Math.abs(deltaX) > 8f) chartMoved = true;
            if (chartMoved) {
                long now = System.currentTimeMillis();
                long requested = chartDragStartEndMs
                        - Math.round(deltaX * chartWindowMs / chartTouchArea.width());
                historicalChartEndMs = clampHistoricalEnd(requested, now);
                chartLive = historicalChartEndMs >= liveChartEnd(now, chartWindowMs)
                        - Math.min(500, chartWindowMs / 20);
                if (chartLive) historicalChartEndMs = 0;
                selectedSampleMs = 0;
                invalidate();
            }
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            chartGesture = false;
            chartMoved = false;
            pressedAction = null;
            invalidate();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (chartGesture) {
                if (!chartMoved) {
                    long endMs = chartEndMs(System.currentTimeMillis());
                    long startMs = endMs - chartWindowMs;
                    float fraction = Math.max(0f, Math.min(1f,
                            (x - chartTouchArea.left) / chartTouchArea.width()));
                    long target = startMs + Math.round(fraction * chartWindowMs);
                    ThicknessHistory.Sample nearest = thicknessHistory.nearest(target, startMs, endMs);
                    selectedSampleMs = nearest == null ? 0 : nearest.timestampMs;
                    performClick();
                }
                chartGesture = false;
                chartMoved = false;
                invalidate();
                return true;
            }
            String released = actionAt(x, y);
            String selected = pressedAction;
            pressedAction = null;
            if (selected != null && selected.equals(released)
                    && SystemClock.uptimeMillis() - touchDownAt < 1200) {
                performClick();
                if ("device_status".equals(selected)) {
                    explainDevice();
                } else if ("probe_status".equals(selected)) {
                    DashboardView live = liveSource == null ? this : liveSource;
                    showMessage(live.probeState(System.currentTimeMillis()).label);
                } else if ("swap_view".equals(selected)) {
                    videoPrimary = !videoPrimary;
                    if (actionListener != null) {
                        actionListener.onAction(videoPrimary ? "video_primary" : "data_primary");
                    }
                } else if ("chart_live".equals(selected)) {
                    chartLive = true;
                    historicalChartEndMs = 0;
                    selectedSampleMs = 0;
                } else if ("chart_zoom_in".equals(selected)) {
                    zoomChart(2f, .5f);
                } else if ("chart_zoom_out".equals(selected)) {
                    zoomChart(.5f, .5f);
                } else if ("chart_zoom_reset".equals(selected)) {
                    zoomChart(chartWindowMs / (float) ChartZoom.DEFAULT_MS, .5f);
                } else if (actionListener != null) {
                    actionListener.onAction(selected);
                }
            }
            invalidate();
            return true;
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private String actionAt(float x, float y) {
        for (Map.Entry<String, RectF> entry : actions.entrySet()) {
            if (entry.getValue().contains(x, y)) return entry.getKey();
        }
        return null;
    }

    private float measureText(String value, float size, boolean bold) {
        paint.setTextSize(size);
        paint.setTypeface(bold ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT);
        return paint.measureText(value);
    }

    private void fill(Canvas c, int color, float l, float t, float r, float b, float radius) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(new RectF(l, t, r, b), radius, radius, paint);
    }

    private void stroke(Canvas c, int color, float l, float t, float r, float b,
                        float radius, float width) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(color);
        c.drawRoundRect(new RectF(l, t, r, b), radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void circle(Canvas c, int color, float x, float y, float radius) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawCircle(x, y, radius, paint);
    }

    private void clear(Canvas c, RectF area, float radius) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        c.drawRoundRect(area, radius, radius, paint);
        paint.setXfermode(null);
    }

    private void text(Canvas c, String value, float x, float baseline, float size,
                      int color, Paint.Align align, boolean bold) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        paint.setTextSize(size);
        paint.setTextAlign(align);
        paint.setTypeface(bold ? android.graphics.Typeface.DEFAULT_BOLD
                : android.graphics.Typeface.DEFAULT);
        c.drawText(value, x, baseline, paint);
    }
}
