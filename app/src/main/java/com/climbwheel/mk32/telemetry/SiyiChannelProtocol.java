package com.climbwheel.mk32.telemetry;

/** Minimal MK32 data-link SDK support for requesting and decoding RC channels. */
final class SiyiChannelProtocol {
    static final int CHANNEL_COUNT = 16;
    static final int SD_CHANNEL_INDEX = 7;
    static final int SF_CHANNEL_INDEX = 9;
    static final int REQUEST_10_HZ = 4;
    static final int REQUEST_DISABLED = 0;

    // CH8 SDK values, independent of SBUS channel reversal.
    static int lightLevel(int value) {
        if (value < 900 || value > 2100) return -1;
        return value <= 1250 ? 0 : value >= 1750 ? 2 : 1;
    }

    private static final int HEADER_SIZE = 8;
    private static final int CRC_SIZE = 2;
    private static final int CHANNEL_COMMAND = 0x42;
    private static final int CHANNEL_PAYLOAD_SIZE = CHANNEL_COUNT * 2;
    private static final int MAX_PAYLOAD_SIZE = 256;

    private final byte[] frame = new byte[HEADER_SIZE + MAX_PAYLOAD_SIZE + CRC_SIZE];
    private int position;
    private int expectedSize;

    static byte[] requestChannels(int frequency) {
        if (frequency < REQUEST_DISABLED || frequency > 7) {
            throw new IllegalArgumentException("channel frequency must be in [0, 7]");
        }
        byte[] request = new byte[HEADER_SIZE + 1 + CRC_SIZE];
        request[0] = 0x55;
        request[1] = 0x66;
        request[2] = 0x01;
        request[3] = 0x01;
        request[4] = 0x00;
        request[5] = 0x00;
        request[6] = 0x00;
        request[7] = CHANNEL_COMMAND;
        request[8] = (byte) frequency;
        int crc = crc16(request, request.length - CRC_SIZE);
        request[request.length - 2] = (byte) crc;
        request[request.length - 1] = (byte) (crc >>> 8);
        return request;
    }

    int[] accept(int value) {
        value &= 0xff;
        if (position == 0) {
            if (value == 0x55) frame[position++] = (byte) value;
            return null;
        }
        if (position == 1) {
            if (value == 0x66) {
                frame[position++] = (byte) value;
            } else {
                position = 0;
                if (value == 0x55) frame[position++] = (byte) value;
            }
            return null;
        }

        frame[position++] = (byte) value;
        if (position == 5) {
            int payloadSize = (frame[3] & 0xff) | ((frame[4] & 0xff) << 8);
            if (payloadSize > MAX_PAYLOAD_SIZE) {
                reset();
                return null;
            }
            expectedSize = HEADER_SIZE + payloadSize + CRC_SIZE;
        }
        if (expectedSize == 0 || position < expectedSize) return null;

        int[] channels = decodeChannels();
        reset();
        return channels;
    }

    void reset() {
        position = 0;
        expectedSize = 0;
    }

    private int[] decodeChannels() {
        int expectedCrc = (frame[expectedSize - 2] & 0xff)
                | ((frame[expectedSize - 1] & 0xff) << 8);
        if (crc16(frame, expectedSize - CRC_SIZE) != expectedCrc
                || (frame[7] & 0xff) != CHANNEL_COMMAND
                || expectedSize != HEADER_SIZE + CHANNEL_PAYLOAD_SIZE + CRC_SIZE) {
            return null;
        }
        int[] channels = new int[CHANNEL_COUNT];
        for (int i = 0; i < CHANNEL_COUNT; i++) {
            int offset = HEADER_SIZE + i * 2;
            channels[i] = (frame[offset] & 0xff) | ((frame[offset + 1] & 0xff) << 8);
        }
        return channels;
    }

    private static int crc16(byte[] data, int length) {
        int crc = 0;
        for (int i = 0; i < length; i++) {
            crc ^= (data[i] & 0xff) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) : (crc << 1);
                crc &= 0xffff;
            }
        }
        return crc;
    }
}
