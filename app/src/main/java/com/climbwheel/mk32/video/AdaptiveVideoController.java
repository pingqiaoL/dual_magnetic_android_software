package com.climbwheel.mk32.video;

import android.content.Context;
import android.view.SurfaceView;

/** Uses the direct low-latency path first and retains Media3 as a compatibility fallback. */
public final class AdaptiveVideoController implements VideoController {
    private final Context context;
    private final SurfaceView surfaceView;
    private final String streamUrl;
    private final RtspVideoController.Listener listener;
    private VideoController current;
    private boolean active;
    private boolean released;

    public AdaptiveVideoController(Context context, SurfaceView surfaceView,
                                   String streamUrl, RtspVideoController.Listener listener) {
        this.context = context;
        this.surfaceView = surfaceView;
        this.streamUrl = streamUrl;
        this.listener = listener;
        current = new DirectRtspVideoController(context, surfaceView, streamUrl,
                listener::onAvailabilityChanged, this::useCompatibilityPlayer);
    }

    @Override public void start() {
        if (released) return;
        active = true;
        current.start();
    }

    @Override public void stop() {
        active = false;
        current.stop();
    }

    @Override public void release() {
        if (released) return;
        active = false;
        released = true;
        current.release();
    }

    private void useCompatibilityPlayer() {
        if (released || current instanceof RtspVideoController) return;
        current.release();
        current = new RtspVideoController(context, surfaceView, streamUrl, listener);
        if (active) current.start();
    }
}
