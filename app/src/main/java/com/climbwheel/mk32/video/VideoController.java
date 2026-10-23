package com.climbwheel.mk32.video;

/** Small lifecycle boundary used by the activity, independent of the video transport. */
public interface VideoController {
    void start();
    void stop();
    void release();
    default void setInitialTestPauseMs(long pauseMs) { }
}
