package com.climbwheel.mk32.telemetry;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class SiyiChannelProtocolTest {
    @Test public void sdLampUsesCh8AndRejectsInvalidValues() {
        assertEquals(7, SiyiChannelProtocol.SD_CHANNEL_INDEX);
        assertEquals(-1, SiyiChannelProtocol.lightLevel(0));
        assertEquals(0, SiyiChannelProtocol.lightLevel(1050));
        assertEquals(1, SiyiChannelProtocol.lightLevel(1500));
        assertEquals(2, SiyiChannelProtocol.lightLevel(1950));
        assertEquals(-1, SiyiChannelProtocol.lightLevel(2200));
    }

    @Test public void requestMatchesMk32ManualExample() {
        assertArrayEquals(hex("55 66 01 01 00 00 00 42 02 B5 C0"),
                SiyiChannelProtocol.requestChannels(2));
    }

    @Test public void parsesCapturedChannelFrameAfterNoise() {
        byte[] captured = hex("FD 09 00 55 66 00 20 00 02 00 42 "
                + "DC 05 DC 05 DC 05 DC 05 DC 05 DC 05 9E 07 9E 07 "
                + "1A 04 1A 04 DC 05 DC 05 1A 04 1A 04 DC 05 DC 05 8D 84");
        SiyiChannelProtocol parser = new SiyiChannelProtocol();
        int[] channels = null;
        for (byte value : captured) {
            int[] next = parser.accept(value & 0xff);
            if (next != null) channels = next;
        }
        assertEquals(16, channels.length);
        assertEquals(1950, channels[7]); // SD / CH8 is high in this captured frame.
        assertEquals(1050, channels[SiyiChannelProtocol.SF_CHANNEL_INDEX]);
        assertTrue(MavlinkUartSource.isSfDown(channels[SiyiChannelProtocol.SF_CHANNEL_INDEX]));
    }

    @Test public void onlySfDownStartsRecording() {
        assertTrue(MavlinkUartSource.isSfDown(900));
        assertTrue(MavlinkUartSource.isSfDown(1050));
        assertTrue(MavlinkUartSource.isSfDown(1250));
        assertFalse(MavlinkUartSource.isSfDown(899));
        assertFalse(MavlinkUartSource.isSfDown(1251));
        assertFalse(MavlinkUartSource.isSfDown(1500));
        assertFalse(MavlinkUartSource.isSfDown(1950));
        assertFalse(MavlinkUartSource.isSfDown(0));
    }

    @Test public void rejectsCorruptedFrame() {
        byte[] captured = hex("55 66 00 20 00 02 00 42 "
                + "DC 05 DC 05 DC 05 DC 05 DC 05 DC 05 9E 07 9E 07 "
                + "1A 04 1A 04 DC 05 DC 05 1A 04 1A 04 DC 05 DC 05 8D 84");
        captured[12] ^= 1;
        SiyiChannelProtocol parser = new SiyiChannelProtocol();
        int[] channels = null;
        for (byte value : captured) channels = parser.accept(value & 0xff);
        assertNull(channels);
    }

    private static byte[] hex(String value) {
        String[] parts = value.trim().split("\\s+");
        byte[] out = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = (byte) Integer.parseInt(parts[i], 16);
        return out;
    }
}
