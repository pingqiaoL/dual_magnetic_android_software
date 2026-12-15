package com.climbwheel.mk32.ui;

import com.climbwheel.mk32.model.TelemetrySnapshot;
import com.climbwheel.mk32.model.TelemetrySnapshot.VehicleState;

import static com.climbwheel.mk32.model.TelemetrySnapshot.VehicleState.*;

/** Display only. No command is issued when the user taps the indicator. */
enum VehicleLock {
    NORMAL_LOCKED(true, LOCKED, "车辆正常"),
    NORMAL_OPEN(true, UNLOCKED, "车辆正常"),
    FAULT_LOCKED(false, LOCKED, "车辆异常"),
    FAULT_OPEN(false, UNLOCKED, "车辆异常"),
    NO_LINK(false, EXCEPTION, "通信中断或尚未连接"),
    NO_BOARD(false, EXCEPTION, "车辆通信中断"),
    NO_STATE(false, EXCEPTION, "未收到有效车辆状态"),
    FAULT_UNKNOWN(false, EXCEPTION, "车辆异常"),
    NO_RC(false, EXCEPTION, "遥控信号中断");

    final boolean healthy;
    final VehicleState position;
    final String label;

    VehicleLock(boolean healthy, VehicleState position, String status) {
        this.healthy = healthy;
        this.position = position;
        this.label = status + " · " + (position == UNLOCKED ? "已解锁"
                : position == LOCKED ? "未解锁" : "锁定状态未知");
    }

    static VehicleLock resolve(TelemetrySnapshot t, long now, boolean channelsFresh, boolean uartError) {
        if (uartError || t.linkState != TelemetrySnapshot.LinkState.CONNECTED
                || !TelemetrySnapshot.fresh(now, t.nxHeartbeatMs)) return NO_LINK;
        if (t.stmLinkMs != 0 && (!t.stm32Connected || !TelemetrySnapshot.fresh(now, t.stmLinkMs)))
            return NO_BOARD;
        if (!TelemetrySnapshot.fresh(now, t.vehicleStateMs)) return NO_STATE;
        if (t.vehicleState == EXCEPTION) return FAULT_UNKNOWN;
        if (!channelsFresh) return NO_RC;
        boolean open = t.vehicleState == UNLOCKED;
        if (t.faultCode != 0) return open ? FAULT_OPEN : FAULT_LOCKED;
        return open ? NORMAL_OPEN : NORMAL_LOCKED;
    }
}
