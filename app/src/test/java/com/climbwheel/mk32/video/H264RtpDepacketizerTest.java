package com.climbwheel.mk32.video;

import static org.junit.Assert.*;

import org.junit.Test;

public final class H264RtpDepacketizerTest {
    @Test public void singleIdrProducesAccessUnit() {
        H264RtpDepacketizer parser = new H264RtpDepacketizer();
        H264RtpDepacketizer.AccessUnit unit = parser.consume(packet(10, 90, true,
                new byte[] {0x65, 1, 2}), 15, 123L);
        assertNotNull(unit);
        assertTrue(unit.keyFrame);
        assertArrayEquals(new byte[] {0, 0, 0, 1, 0x65, 1, 2}, unit.data);
    }

    @Test public void fuAReassemblesIdr() {
        H264RtpDepacketizer parser = new H264RtpDepacketizer();
        assertNull(parser.consume(packet(20, 100, false,
                new byte[] {0x7c, (byte) 0x85, 1, 2}), 16, 1L));
        H264RtpDepacketizer.AccessUnit unit = parser.consume(packet(21, 100, true,
                new byte[] {0x7c, 0x45, 3, 4}), 16, 2L);
        assertNotNull(unit);
        assertArrayEquals(new byte[] {0, 0, 0, 1, 0x65, 1, 2, 3, 4}, unit.data);
    }

    @Test public void sequenceGapDropsOnlyDamagedAccessUnit() {
        H264RtpDepacketizer parser = new H264RtpDepacketizer();
        assertNotNull(parser.consume(packet(1, 1, true, new byte[] {0x65, 1}), 14, 1L));
        assertNull(parser.consume(packet(3, 2, true, new byte[] {0x41, 2}), 14, 2L));
        assertNotNull(parser.consume(packet(4, 3, true, new byte[] {0x41, 3}), 14, 3L));
        assertNotNull(parser.consume(packet(5, 4, true, new byte[] {0x65, 4}), 14, 4L));
        assertEquals(1, parser.packetGaps());
    }

    private static byte[] packet(int sequence, long timestamp, boolean marker, byte[] payload) {
        byte[] result = new byte[12 + payload.length];
        result[0] = (byte) 0x80;
        result[1] = (byte) (96 | (marker ? 0x80 : 0));
        result[2] = (byte) (sequence >> 8);
        result[3] = (byte) sequence;
        result[4] = (byte) (timestamp >> 24);
        result[5] = (byte) (timestamp >> 16);
        result[6] = (byte) (timestamp >> 8);
        result[7] = (byte) timestamp;
        System.arraycopy(payload, 0, result, 12, payload.length);
        return result;
    }
}
