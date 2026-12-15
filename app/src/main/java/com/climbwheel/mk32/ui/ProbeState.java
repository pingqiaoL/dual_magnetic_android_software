package com.climbwheel.mk32.ui;

import com.climbwheel.mk32.model.TelemetrySnapshot;

enum ProbeState {
    OFF("测厚未启用"), WAITING("测厚已启用，等待就绪"), READY("测厚就绪"), UNKNOWN("未收到拨杆信号");

    final String label;

    ProbeState(String label) { this.label = label; }

    static ProbeState resolve(TelemetrySnapshot t, long now, boolean rc, boolean freshReading) {
        if (!rc && t.linkState != TelemetrySnapshot.LinkState.DEMO) return UNKNOWN;
        if (t.measureState != TelemetrySnapshot.MeasureState.RUNNING) return OFF;
        boolean ready = t.readyMs == 0 ? freshReading : TelemetrySnapshot.fresh(now, t.readyMs);
        return ready ? READY : WAITING;
    }
}
