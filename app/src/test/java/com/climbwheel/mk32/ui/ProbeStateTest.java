package com.climbwheel.mk32.ui;

import com.climbwheel.mk32.model.TelemetrySnapshot;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class ProbeStateTest {
    private final TelemetrySnapshot running = TelemetrySnapshot.builder()
            .measureState(TelemetrySnapshot.MeasureState.RUNNING).build();

    @Test public void stoppedOverridesOldReading() {
        assertEquals(ProbeState.OFF, ProbeState.resolve(running.buildUpon()
                .measureState(TelemetrySnapshot.MeasureState.STOPPED).build(), 5000, true, true));
    }

    @Test public void legacyProbeUsesFreshReading() {
        assertEquals(ProbeState.WAITING, ProbeState.resolve(running, 5000, true, false));
        assertEquals(ProbeState.READY, ProbeState.resolve(running, 5000, true, true));
    }

    @Test public void explicitFlagWinsAndExpires() {
        TelemetrySnapshot t = running.buildUpon().readyMs(2000).build();
        assertEquals(ProbeState.READY, ProbeState.resolve(t, 5499, true, false));
        assertEquals(ProbeState.WAITING, ProbeState.resolve(t, 5500, true, true));
        assertEquals(ProbeState.WAITING, ProbeState.resolve(t.buildUpon().readyMs(-5000).build(), 5000, true, true));
    }

    @Test public void lostChannelsNeverShowReady() {
        assertEquals(ProbeState.UNKNOWN, ProbeState.resolve(running, 5000, false, true));
    }
}
