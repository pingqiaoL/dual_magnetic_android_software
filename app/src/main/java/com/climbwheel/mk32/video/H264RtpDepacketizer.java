package com.climbwheel.mk32.video;

import java.io.ByteArrayOutputStream;

/** Reassembles RFC 6184 single-NAL, STAP-A and FU-A packets into Annex-B access units. */
final class H264RtpDepacketizer {
    static final class AccessUnit {
        final byte[] data;
        final long rtpTimestamp;
        final long receivedAtNs;
        final boolean keyFrame;

        AccessUnit(byte[] data, long rtpTimestamp, long receivedAtNs, boolean keyFrame) {
            this.data = data;
            this.rtpTimestamp = rtpTimestamp;
            this.receivedAtNs = receivedAtNs;
            this.keyFrame = keyFrame;
        }
    }

    private static final byte[] START_CODE = {0, 0, 0, 1};
    private final ByteArrayOutputStream accessUnit = new ByteArrayOutputStream(256 * 1024);
    private boolean sequenceKnown;
    private int expectedSequence;
    private long timestamp = -1;
    private boolean damaged;
    private boolean keyFrame;
    private boolean waitingForKeyFrame = true;
    private long packetGaps;
    private long droppedAccessUnits;

    AccessUnit consume(byte[] packet, int length, long receivedAtNs) {
        if (length < 12 || (packet[0] & 0xc0) != 0x80) return null;
        int csrcCount = packet[0] & 0x0f;
        int offset = 12 + csrcCount * 4;
        if ((packet[0] & 0x10) != 0) {
            if (offset + 4 > length) return null;
            int words = ((packet[offset + 2] & 0xff) << 8) | (packet[offset + 3] & 0xff);
            offset += 4 + words * 4;
        }
        if (offset >= length) return null;

        int sequence = ((packet[2] & 0xff) << 8) | (packet[3] & 0xff);
        long packetTimestamp = ((packet[4] & 0xffL) << 24)
                | ((packet[5] & 0xffL) << 16)
                | ((packet[6] & 0xffL) << 8)
                | (packet[7] & 0xffL);
        boolean marker = (packet[1] & 0x80) != 0;

        if (sequenceKnown && sequence != expectedSequence) {
            packetGaps += (sequence - expectedSequence) & 0xffff;
            damaged = true;
        }
        sequenceKnown = true;
        expectedSequence = (sequence + 1) & 0xffff;

        if (timestamp != -1 && timestamp != packetTimestamp && accessUnit.size() > 0) {
            droppedAccessUnits++;
            resetAccessUnit();
        }
        timestamp = packetTimestamp;

        int nalType = packet[offset] & 0x1f;
        if (nalType >= 1 && nalType <= 23) {
            appendNal(packet, offset, length - offset);
        } else if (nalType == 24) {
            parseStapA(packet, offset + 1, length);
        } else if (nalType == 28) {
            parseFuA(packet, offset, length);
        } else {
            damaged = true;
        }

        if (!marker) return null;
        AccessUnit completed = null;
        if (!damaged && accessUnit.size() > 0 && (!waitingForKeyFrame || keyFrame)) {
            waitingForKeyFrame = false;
            completed = new AccessUnit(accessUnit.toByteArray(), timestamp, receivedAtNs, keyFrame);
        } else if (accessUnit.size() > 0) {
            droppedAccessUnits++;
        }
        resetAccessUnit();
        return completed;
    }

    long packetGaps() { return packetGaps; }
    long droppedAccessUnits() { return droppedAccessUnits; }
    void waitForKeyFrame() { waitingForKeyFrame = true; }

    private void parseStapA(byte[] packet, int offset, int length) {
        while (offset + 2 <= length) {
            int nalLength = ((packet[offset] & 0xff) << 8) | (packet[offset + 1] & 0xff);
            offset += 2;
            if (nalLength <= 0 || offset + nalLength > length) {
                damaged = true;
                return;
            }
            appendNal(packet, offset, nalLength);
            offset += nalLength;
        }
        if (offset != length) damaged = true;
    }

    private void parseFuA(byte[] packet, int offset, int length) {
        if (offset + 2 > length) {
            damaged = true;
            return;
        }
        int indicator = packet[offset] & 0xff;
        int header = packet[offset + 1] & 0xff;
        boolean start = (header & 0x80) != 0;
        int reconstructedType = header & 0x1f;
        if (start) {
            accessUnit.write(START_CODE, 0, START_CODE.length);
            accessUnit.write((indicator & 0xe0) | reconstructedType);
            if (reconstructedType == 5) keyFrame = true;
        } else if (accessUnit.size() == 0) {
            damaged = true;
            return;
        }
        accessUnit.write(packet, offset + 2, length - offset - 2);
    }

    private void appendNal(byte[] packet, int offset, int length) {
        if (length <= 0) {
            damaged = true;
            return;
        }
        accessUnit.write(START_CODE, 0, START_CODE.length);
        accessUnit.write(packet, offset, length);
        if ((packet[offset] & 0x1f) == 5) keyFrame = true;
    }

    private void resetAccessUnit() {
        accessUnit.reset();
        timestamp = -1;
        damaged = false;
        keyFrame = false;
    }
}
