package com.climbwheel.mk32.ui;

import com.climbwheel.mk32.model.TelemetrySnapshot;
import org.junit.Test;
import static com.climbwheel.mk32.model.TelemetrySnapshot.VehicleState.*;
import static org.junit.Assert.*;

public class VehicleLockTest {
    private final TelemetrySnapshot base = TelemetrySnapshot.builder()
            .linkState(TelemetrySnapshot.LinkState.CONNECTED)
            .nxHeartbeatMs(5000).vehicleStateMs(5000).vehicleState(UNLOCKED).build();

    private VehicleLock check(TelemetrySnapshot.Builder b) {
        return VehicleLock.resolve(b.build(), 5000, true, false);
    }

    @Test public void normalShowsBothPositions() {
        assertEquals(VehicleLock.NORMAL_OPEN, check(base.buildUpon()));
        assertEquals(VehicleLock.NORMAL_LOCKED, check(base.buildUpon().vehicleState(LOCKED)));
    }

    @Test public void faultPreservesExplicitPosition() {
        assertEquals(VehicleLock.FAULT_OPEN, check(base.buildUpon().faultCode(1)));
        assertEquals(VehicleLock.FAULT_LOCKED, check(base.buildUpon().vehicleState(LOCKED).faultCode(1)));
    }

    @Test public void disconnectedNeverShowsOldPosition() {
        assertEquals(VehicleLock.NO_LINK, check(base.buildUpon().linkState(TelemetrySnapshot.LinkState.DISCONNECTED)));
        assertEquals(VehicleLock.NO_LINK, VehicleLock.resolve(base, 5000, true, true));
        assertEquals(VehicleLock.NO_RC, VehicleLock.resolve(base, 5000, false, false));
    }

    @Test public void expiryAndRecovery() {
        assertEquals(VehicleLock.NORMAL_OPEN, check(base.buildUpon().nxHeartbeatMs(1501)));
        assertEquals(VehicleLock.NO_LINK, check(base.buildUpon().nxHeartbeatMs(1500)));
        assertEquals(VehicleLock.NO_STATE, check(base.buildUpon().vehicleStateMs(1500)));
        assertEquals(VehicleLock.NORMAL_OPEN, check(base.buildUpon()));
    }

    @Test public void boardStatusIsCheckedIndependently() {
        assertEquals(VehicleLock.NO_BOARD, check(base.buildUpon().stmLinkMs(5000).stm32Connected(false)));
        assertEquals(VehicleLock.NO_BOARD, check(base.buildUpon().stmLinkMs(1500).stm32Connected(true)));
        assertEquals(VehicleLock.NORMAL_OPEN, check(base.buildUpon().stmLinkMs(5000).stm32Connected(true)));
    }

    @Test public void unknownIsRedAndNeverClaimsLocked() {
        assertEquals(VehicleLock.FAULT_UNKNOWN, check(base.buildUpon().vehicleState(EXCEPTION)));
        for (VehicleLock state : VehicleLock.values()) {
            if (state.position == EXCEPTION) {
                assertFalse(state.healthy);
                assertTrue(state.label.contains("锁定状态未知"));
            }
        }
    }
}
