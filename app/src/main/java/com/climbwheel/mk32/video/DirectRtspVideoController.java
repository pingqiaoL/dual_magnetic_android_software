package com.climbwheel.mk32.video;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal low-latency RTSP/RTP/H.264 path. It deliberately has no playback buffer: each complete
 * RTP access unit is submitted directly to MediaCodec and every available decoded output is
 * drained immediately, rendering only the newest output when several are ready.
 */
public final class DirectRtspVideoController implements VideoController, SurfaceHolder.Callback {
    public interface Listener { void onAvailabilityChanged(boolean available); }
    public interface FailureListener { void onDirectPlaybackUnavailable(); }

    private static final String TAG = "Mk32DirectVideo";
    private static final int CONNECT_TIMEOUT_MS = 4_000;
    private static final int RTP_RECEIVE_TIMEOUT_MS = 250;
    private static final long RTP_STALL_TIMEOUT_MS = 1_500;
    private static final long RETRY_DELAY_MS = 700;
    private static final long STATS_INTERVAL_MS = 1_000;
    private static final int MAX_RTP_PACKET = 65_536;

    private final Context context;
    private final SurfaceView surfaceView;
    private final URI streamUri;
    private final Listener listener;
    private final FailureListener failureListener;
    private final boolean interleavedTcp;
    private final boolean lowLatencyDecoder;
    private final VideoDiagnostics diagnostics;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean();
    private final Object resourceLock = new Object();

    private volatile boolean active;
    private volatile boolean released;
    private volatile boolean surfaceReady;
    private volatile Thread worker;
    private volatile Socket rtspSocket;
    private volatile DatagramSocket rtpSocket;
    private volatile DatagramSocket rtcpSocket;
    private volatile MediaCodec codec;
    private int attempt;
    private int consecutiveFailures;

    public DirectRtspVideoController(Context context, SurfaceView surfaceView,
                                     String streamUrl, Listener listener) {
        this(context, surfaceView, streamUrl, listener, null, false, false);
    }

    public DirectRtspVideoController(Context context, SurfaceView surfaceView,
                                     String streamUrl, Listener listener,
                                     boolean interleavedTcp) {
        this(context, surfaceView, streamUrl, listener, null, interleavedTcp, false);
    }

    public DirectRtspVideoController(Context context, SurfaceView surfaceView,
                                     String streamUrl, Listener listener,
                                     boolean interleavedTcp, boolean lowLatencyDecoder) {
        this(context, surfaceView, streamUrl, listener, null, interleavedTcp,
                lowLatencyDecoder);
    }

    public DirectRtspVideoController(Context context, SurfaceView surfaceView,
                                     String streamUrl, Listener listener,
                                     FailureListener failureListener) {
        this(context, surfaceView, streamUrl, listener, failureListener, false, true);
    }

    private DirectRtspVideoController(Context context, SurfaceView surfaceView,
                                      String streamUrl, Listener listener,
                                      FailureListener failureListener, boolean interleavedTcp,
                                      boolean lowLatencyDecoder) {
        this.context = context.getApplicationContext();
        this.surfaceView = surfaceView;
        this.streamUri = URI.create(streamUrl);
        this.listener = listener;
        this.failureListener = failureListener;
        this.interleavedTcp = interleavedTcp;
        this.lowLatencyDecoder = lowLatencyDecoder;
        this.diagnostics = new VideoDiagnostics(this.context);
        surfaceReady = surfaceView.getHolder().getSurface().isValid();
        surfaceView.getHolder().addCallback(this);
        surfaceView.setVisibility(View.VISIBLE);
    }

    @Override public void start() {
        if (released) return;
        active = true;
        startWorkerIfReady();
    }

    @Override public void stop() {
        active = false;
        stopWorker();
        setAvailable(false);
        diagnostics.record("DIRECT_STOP", "controller stopped");
    }

    @Override public void release() {
        if (released) return;
        stop();
        released = true;
        surfaceView.getHolder().removeCallback(this);
        diagnostics.close();
    }

    private void startWorkerIfReady() {
        if (!active || !surfaceReady || running.getAndSet(true)) return;
        Thread next = new Thread(this::runLoop, "mk32-direct-rtsp");
        worker = next;
        next.start();
    }

    private void stopWorker() {
        running.set(false);
        closeResources();
        Thread old = worker;
        worker = null;
        if (old != null && old != Thread.currentThread()) {
            old.interrupt();
            try { old.join(1_000); } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runLoop() {
        while (running.get() && active && surfaceReady) {
            attempt++;
            try {
                playOnce();
            } catch (Exception error) {
                if (running.get()) {
                    consecutiveFailures++;
                    Log.w(TAG, "Direct RTSP attempt failed", error);
                    diagnostics.record("DIRECT_ERROR", "attempt=" + attempt + " " + error);
                    if (consecutiveFailures >= 3 && failureListener != null) {
                        diagnostics.record("DIRECT_FALLBACK", "failures=" + consecutiveFailures);
                        running.set(false);
                        mainHandler.post(failureListener::onDirectPlaybackUnavailable);
                    }
                }
            } finally {
                closeResources();
                setAvailable(false);
            }
            if (!running.get() || !active || !surfaceReady) break;
            SystemClock.sleep(RETRY_DELAY_MS);
        }
        running.set(false);
    }

    private void playOnce() throws Exception {
        InetAddress localAddress = ethernetAddress();
        if (localAddress == null) throw new IOException("eth0 has no IPv4 address");
        if (!interleavedTcp) {
            DatagramSocket[] ports = openRtpPair(localAddress);
            rtpSocket = ports[0];
            rtcpSocket = ports[1];
            rtpSocket.setSoTimeout(RTP_RECEIVE_TIMEOUT_MS);
        }

        Socket control = new Socket();
        rtspSocket = control;
        control.bind(new InetSocketAddress(localAddress, 0));
        control.connect(new InetSocketAddress(streamUri.getHost(), rtspPort()), CONNECT_TIMEOUT_MS);
        control.setSoTimeout(CONNECT_TIMEOUT_MS);
        BufferedInputStream input = new BufferedInputStream(control.getInputStream());
        OutputStream output = control.getOutputStream();
        RtspClient rtsp = new RtspClient(input, output, streamUri.toString());
        long openedAt = SystemClock.elapsedRealtime();
        diagnostics.record("DIRECT_OPEN", "attempt=" + attempt + " local="
                + localAddress.getHostAddress() + " transport="
                + (interleavedTcp ? "tcp" : "udp") + " rtp_port="
                + (rtpSocket == null ? -1 : rtpSocket.getLocalPort()));

        rtsp.request("OPTIONS", streamUri.toString(), Collections.emptyMap(), null);
        Map<String, String> describeHeaders = new HashMap<>();
        describeHeaders.put("Accept", "application/sdp");
        RtspResponse describe = rtsp.request("DESCRIBE", streamUri.toString(), describeHeaders, null);
        SdpVideo video = SdpVideo.parse(describe.body, streamUri.toString(),
                describe.headers.get("content-base"));

        Map<String, String> setupHeaders = new HashMap<>();
        setupHeaders.put("Transport", interleavedTcp
                ? "RTP/AVP/TCP;unicast;interleaved=0-1"
                : "RTP/AVP;unicast;client_port=" + rtpSocket.getLocalPort()
                        + "-" + rtcpSocket.getLocalPort());
        RtspResponse setup = rtsp.request("SETUP", video.controlUri, setupHeaders, null);
        String negotiatedTransport = setup.headers.get("transport");
        int serverRtcpPort = interleavedTcp ? -1 : serverRtcpPort(negotiatedTransport);
        String session = headerToken(setup.headers.get("session"));
        if (session == null) throw new IOException("RTSP SETUP omitted Session header");
        Map<String, String> playHeaders = new HashMap<>();
        playHeaders.put("Session", session);
        rtsp.request("PLAY", streamUri.toString(), playHeaders, null);
        control.setSoTimeout(RTP_RECEIVE_TIMEOUT_MS);

        MediaCodec decoder = createDecoder(video, surfaceView.getHolder().getSurface());
        codec = decoder;
        diagnostics.record("DIRECT_READY", "after_ms="
                + (SystemClock.elapsedRealtime() - openedAt) + " control=" + video.controlUri
                + " sps=" + (video.sps != null) + " pps=" + (video.pps != null)
                + " decoder=" + decoder.getName()
                + " decoder_low_latency=" + lowLatencyDecoder
                + " transport=" + negotiatedTransport + " server_rtcp_port=" + serverRtcpPort);
        RtpPacketSource packetSource = interleavedTcp
                ? new InterleavedPacketSource(input)
                : new UdpPacketSource(rtpSocket);
        receiveAndDecode(rtsp, session, decoder, openedAt, packetSource, !interleavedTcp,
                InetAddress.getByName(streamUri.getHost()), serverRtcpPort);
    }

    private void receiveAndDecode(RtspClient rtsp, String session, MediaCodec decoder,
                                  long openedAt, RtpPacketSource packetSource,
                                  boolean keepAliveEnabled, InetAddress serverAddress,
                                  int serverRtcpPort) throws Exception {
        H264RtpDepacketizer depacketizer = new H264RtpDepacketizer();
        byte[] bytes = new byte[MAX_RTP_PACKET];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        Map<Long, Long> inputTimesNs = new HashMap<>();
        long baseRtpTimestamp = -1;
        long basePresentationUs = 0;
        long lastPacketAtMs = SystemClock.elapsedRealtime();
        long lastKeepAliveAtMs = lastPacketAtMs;
        long lastStatsAtMs = lastPacketAtMs;
        long firstPacketAtMs = 0;
        long framesSubmitted = 0;
        long framesRendered = 0;
        long inputDrops = 0;
        long pliSent = 0;
        long lastPliAtMs = 0;
        long latencyTotalUs = 0;
        long latencyMaximumUs = 0;
        boolean available = false;

        while (running.get() && active && surfaceReady) {
            try {
                int packetLength = packetSource.receive(bytes);
                long receivedNs = System.nanoTime();
                long nowMs = SystemClock.elapsedRealtime();
                lastPacketAtMs = nowMs;
                if (firstPacketAtMs == 0) {
                    firstPacketAtMs = nowMs;
                    diagnostics.record("DIRECT_FIRST_RTP", "after_ms=" + (nowMs - openedAt));
                }
                long gapsBefore = depacketizer.packetGaps();
                H264RtpDepacketizer.AccessUnit unit = depacketizer.consume(
                        bytes, packetLength, receivedNs);
                if (depacketizer.packetGaps() > gapsBefore && !interleavedTcp) {
                    depacketizer.waitForKeyFrame();
                    if (serverRtcpPort > 0 && nowMs - lastPliAtMs >= 100) {
                        sendPictureLossIndication(serverAddress, serverRtcpPort,
                                rtpSsrc(bytes, packetLength));
                        lastPliAtMs = nowMs;
                        pliSent++;
                        diagnostics.record("DIRECT_PLI", "packet_gaps="
                                + depacketizer.packetGaps() + " server_port=" + serverRtcpPort);
                    }
                }
                if (unit != null) {
                    if (baseRtpTimestamp < 0) {
                        baseRtpTimestamp = unit.rtpTimestamp;
                        basePresentationUs = System.nanoTime() / 1_000L;
                    }
                    long delta = (unit.rtpTimestamp - baseRtpTimestamp) & 0xffff_ffffL;
                    long presentationUs = basePresentationUs + delta * 1_000_000L / 90_000L;
                    int inputIndex = decoder.dequeueInputBuffer(3_000);
                    if (inputIndex >= 0) {
                        ByteBuffer input = decoder.getInputBuffer(inputIndex);
                        if (input == null || input.capacity() < unit.data.length) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, presentationUs, 0);
                            inputDrops++;
                        } else {
                            input.clear();
                            input.put(unit.data);
                            decoder.queueInputBuffer(inputIndex, 0, unit.data.length,
                                    presentationUs, unit.keyFrame
                                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                            inputTimesNs.put(presentationUs, unit.receivedAtNs);
                            framesSubmitted++;
                        }
                    } else {
                        inputDrops++;
                    }
                }

                List<Integer> readyOutputs = new ArrayList<>(4);
                List<Long> readyPresentationTimes = new ArrayList<>(4);
                while (true) {
                    int outputIndex = decoder.dequeueOutputBuffer(info, 0);
                    if (outputIndex >= 0) {
                        readyOutputs.add(outputIndex);
                        readyPresentationTimes.add(info.presentationTimeUs);
                    } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        diagnostics.record("DIRECT_FORMAT", decoder.getOutputFormat().toString());
                    } else {
                        break;
                    }
                }
                for (int index = 0; index < readyOutputs.size(); index++) {
                    boolean render = index == readyOutputs.size() - 1;
                    long pts = readyPresentationTimes.get(index);
                    Long inputAtNs = inputTimesNs.remove(pts);
                    decoder.releaseOutputBuffer(readyOutputs.get(index), render);
                    if (render) {
                        framesRendered++;
                        if (!available) {
                            available = true;
                            consecutiveFailures = 0;
                            setAvailable(true);
                            diagnostics.record("DIRECT_FIRST_FRAME", "after_ms="
                                    + (SystemClock.elapsedRealtime() - openedAt));
                        }
                        if (inputAtNs != null) {
                            long latencyUs = (System.nanoTime() - inputAtNs) / 1_000L;
                            latencyTotalUs += latencyUs;
                            latencyMaximumUs = Math.max(latencyMaximumUs, latencyUs);
                        }
                    }
                }

                if (keepAliveEnabled && nowMs - lastKeepAliveAtMs >= 10_000) {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Session", session);
                    rtsp.request("GET_PARAMETER", streamUri.toString(), headers, null);
                    lastKeepAliveAtMs = nowMs;
                }
                if (nowMs - lastStatsAtMs >= STATS_INTERVAL_MS) {
                    long elapsed = Math.max(1, nowMs - firstPacketAtMs);
                    long averageUs = framesRendered == 0 ? -1 : latencyTotalUs / framesRendered;
                    diagnostics.record("DIRECT_STATS", "submitted=" + framesSubmitted
                            + " rendered=" + framesRendered
                            + " fps=" + String.format(Locale.US, "%.2f", framesRendered * 1000.0 / elapsed)
                            + " packet_gaps=" + depacketizer.packetGaps()
                            + " au_drops=" + depacketizer.droppedAccessUnits()
                            + " input_drops=" + inputDrops
                            + " pli_sent=" + pliSent
                            + " ingress_decode_avg_us=" + averageUs
                            + " ingress_decode_max_us=" + latencyMaximumUs
                            + " pending=" + inputTimesNs.size());
                    lastStatsAtMs = nowMs;
                }
            } catch (SocketTimeoutException timeout) {
                long nowMs = SystemClock.elapsedRealtime();
                if (nowMs - lastPacketAtMs > RTP_STALL_TIMEOUT_MS) {
                    throw new IOException("RTP stalled for " + (nowMs - lastPacketAtMs) + " ms");
                }
            }
        }
    }

    private MediaCodec createDecoder(SdpVideo video, Surface surface) throws IOException {
        if (video.sps == null || video.pps == null) {
            throw new IOException("SDP has no H.264 sprop-parameter-sets");
        }
        if (lowLatencyDecoder) {
            try {
                return createDecoder(video, surface, true);
            } catch (RuntimeException | IOException error) {
                diagnostics.record("DIRECT_DECODER_FALLBACK", error.toString());
            }
        }
        return createDecoder(video, surface, false);
    }

    private static MediaCodec createDecoder(SdpVideo video, Surface surface,
                                             boolean lowLatency) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                video.width, video.height);
        format.setByteBuffer("csd-0", ByteBuffer.wrap(video.sps));
        format.setByteBuffer("csd-1", ByteBuffer.wrap(video.pps));
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        if (lowLatency) {
            format.setInteger("low-latency", 1);
            format.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
            format.setFloat(MediaFormat.KEY_OPERATING_RATE, 60.0f);
        }
        MediaCodec result = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        try {
            result.configure(format, surface, null, 0);
            result.start();
            return result;
        } catch (RuntimeException error) {
            result.release();
            throw error;
        }
    }

    private DatagramSocket[] openRtpPair(InetAddress local) throws SocketException {
        for (int port = 30_000; port < 50_000; port += 2) {
            DatagramSocket first = null;
            try {
                first = new DatagramSocket(new InetSocketAddress(local, port));
                DatagramSocket second = new DatagramSocket(new InetSocketAddress(local, port + 1));
                return new DatagramSocket[] {first, second};
            } catch (SocketException error) {
                close(first);
            }
        }
        throw new SocketException("no free RTP/RTCP UDP port pair");
    }

    private interface RtpPacketSource {
        int receive(byte[] target) throws IOException;
    }

    private static final class UdpPacketSource implements RtpPacketSource {
        private final DatagramSocket socket;
        UdpPacketSource(DatagramSocket socket) { this.socket = socket; }

        @Override public int receive(byte[] target) throws IOException {
            DatagramPacket packet = new DatagramPacket(target, target.length);
            socket.receive(packet);
            return packet.getLength();
        }
    }

    private static final class InterleavedPacketSource implements RtpPacketSource {
        private final BufferedInputStream input;
        InterleavedPacketSource(BufferedInputStream input) { this.input = input; }

        @Override public int receive(byte[] target) throws IOException {
            while (true) {
                int magic = input.read();
                if (magic < 0) throw new IOException("RTSP interleaved stream ended");
                if (magic != '$') throw new IOException("unexpected RTSP interleaved byte " + magic);
                int channel = readByte();
                int length = (readByte() << 8) | readByte();
                if (length > target.length) {
                    skipFully(length);
                    continue;
                }
                readFully(target, length);
                if (channel == 0) return length;
            }
        }

        private int readByte() throws IOException {
            int value = input.read();
            if (value < 0) throw new IOException("RTSP interleaved stream ended");
            return value;
        }

        private void readFully(byte[] target, int length) throws IOException {
            int offset = 0;
            while (offset < length) {
                int count = input.read(target, offset, length - offset);
                if (count < 0) throw new IOException("RTSP interleaved packet ended early");
                offset += count;
            }
        }

        private void skipFully(int length) throws IOException {
            int remaining = length;
            while (remaining > 0) {
                long skipped = input.skip(remaining);
                if (skipped <= 0) {
                    if (input.read() < 0) throw new IOException("RTSP interleaved packet ended early");
                    skipped = 1;
                }
                remaining -= (int) skipped;
            }
        }
    }

    private int rtspPort() { return streamUri.getPort() > 0 ? streamUri.getPort() : 554; }

    private static int serverRtcpPort(String transport) {
        if (transport == null) return -1;
        String marker = "server_port=";
        int start = transport.toLowerCase(Locale.US).indexOf(marker);
        if (start < 0) return -1;
        start += marker.length();
        int end = start;
        while (end < transport.length() && Character.isDigit(transport.charAt(end))) end++;
        if (end == start) return -1;
        int rtpPort = Integer.parseInt(transport.substring(start, end));
        int dash = end < transport.length() && transport.charAt(end) == '-' ? end + 1 : -1;
        if (dash > 0) {
            int rtcpEnd = dash;
            while (rtcpEnd < transport.length()
                    && Character.isDigit(transport.charAt(rtcpEnd))) rtcpEnd++;
            if (rtcpEnd > dash) return Integer.parseInt(transport.substring(dash, rtcpEnd));
        }
        return rtpPort + 1;
    }

    private static long rtpSsrc(byte[] packet, int length) {
        if (length < 12) return 0;
        return ((packet[8] & 0xffL) << 24) | ((packet[9] & 0xffL) << 16)
                | ((packet[10] & 0xffL) << 8) | (packet[11] & 0xffL);
    }

    private void sendPictureLossIndication(InetAddress address, int port, long mediaSsrc)
            throws IOException {
        byte[] pli = new byte[12];
        pli[0] = (byte) 0x81; // RTP v2, FMT=1 (PLI)
        pli[1] = (byte) 206;  // Payload-specific feedback
        pli[2] = 0;
        pli[3] = 2;           // 12 bytes / 4 - 1
        writeUint32(pli, 4, 0x4d4b3332L); // Stable receiver SSRC: "MK32"
        writeUint32(pli, 8, mediaSsrc);
        rtcpSocket.send(new DatagramPacket(pli, pli.length, address, port));
    }

    private static void writeUint32(byte[] target, int offset, long value) {
        target[offset] = (byte) (value >> 24);
        target[offset + 1] = (byte) (value >> 16);
        target[offset + 2] = (byte) (value >> 8);
        target[offset + 3] = (byte) value;
    }

    private InetAddress ethernetAddress() {
        try {
            NetworkInterface ethernet = NetworkInterface.getByName("eth0");
            if (ethernet == null || !ethernet.isUp()) return null;
            Enumeration<InetAddress> addresses = ethernet.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress address = addresses.nextElement();
                if (address instanceof Inet4Address && !address.isLoopbackAddress()) return address;
            }
        } catch (SocketException error) {
            Log.w(TAG, "Unable to inspect eth0", error);
        }
        return null;
    }

    private void closeResources() {
        synchronized (resourceLock) {
            close(rtpSocket);
            rtpSocket = null;
            close(rtcpSocket);
            rtcpSocket = null;
            close(rtspSocket);
            rtspSocket = null;
            MediaCodec oldCodec = codec;
            codec = null;
            if (oldCodec != null) {
                try { oldCodec.stop(); } catch (RuntimeException ignored) { }
                try { oldCodec.release(); } catch (RuntimeException ignored) { }
            }
        }
    }

    private static void close(Closeable value) {
        if (value == null) return;
        try { value.close(); } catch (IOException ignored) { }
    }

    private void setAvailable(boolean available) {
        mainHandler.post(() -> listener.onAvailabilityChanged(available));
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        startWorkerIfReady();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        stopWorker();
        setAvailable(false);
    }

    private static String headerToken(String value) {
        if (value == null) return null;
        int separator = value.indexOf(';');
        return (separator < 0 ? value : value.substring(0, separator)).trim();
    }

    private static final class SdpVideo {
        final String controlUri;
        final byte[] sps;
        final byte[] pps;
        final int width;
        final int height;

        SdpVideo(String controlUri, byte[] sps, byte[] pps, int width, int height) {
            this.controlUri = controlUri;
            this.sps = sps;
            this.pps = pps;
            this.width = width;
            this.height = height;
        }

        static SdpVideo parse(String sdp, String requestUri, String contentBase) throws IOException {
            String control = null;
            byte[] sps = null;
            byte[] pps = null;
            boolean videoSection = false;
            for (String raw : sdp.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("m=")) videoSection = line.startsWith("m=video");
                if (!videoSection) continue;
                if (line.startsWith("a=control:")) control = line.substring(10).trim();
                int marker = line.indexOf("sprop-parameter-sets=");
                if (marker >= 0) {
                    String encoded = line.substring(marker + 21);
                    int semicolon = encoded.indexOf(';');
                    if (semicolon >= 0) encoded = encoded.substring(0, semicolon);
                    String[] values = encoded.split(",");
                    if (values.length >= 2) {
                        sps = Base64.decode(values[0].trim(), Base64.DEFAULT);
                        pps = Base64.decode(values[1].trim(), Base64.DEFAULT);
                    }
                }
            }
            if (control == null) throw new IOException("SDP has no video control URI: " + sdp);
            String base = contentBase != null ? contentBase : requestUri;
            String absoluteControl;
            if (control.startsWith("rtsp://")) absoluteControl = control;
            else if (control.startsWith("/")) {
                URI root = URI.create(requestUri);
                absoluteControl = "rtsp://" + root.getHost()
                        + (root.getPort() > 0 ? ":" + root.getPort() : "") + control;
            } else absoluteControl = base.endsWith("/") ? base + control : base + "/" + control;
            return new SdpVideo(absoluteControl, sps, pps, 1920, 1080);
        }
    }

    private static final class RtspResponse {
        final Map<String, String> headers;
        final String body;
        RtspResponse(Map<String, String> headers, String body) {
            this.headers = headers;
            this.body = body;
        }
    }

    private static final class RtspClient {
        private final BufferedInputStream input;
        private final OutputStream output;
        private final String aggregateUri;
        private int sequence = 1;

        RtspClient(BufferedInputStream input, OutputStream output, String aggregateUri) {
            this.input = input;
            this.output = output;
            this.aggregateUri = aggregateUri;
        }

        RtspResponse request(String method, String uri, Map<String, String> headers, String body)
                throws IOException {
            StringBuilder request = new StringBuilder(method).append(' ').append(uri)
                    .append(" RTSP/1.0\r\nCSeq: ").append(sequence++)
                    .append("\r\nUser-Agent: MK32-Direct/1.0\r\n");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
            byte[] bodyBytes = body == null ? null : body.getBytes(StandardCharsets.UTF_8);
            if (bodyBytes != null) request.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
            request.append("\r\n");
            output.write(request.toString().getBytes(StandardCharsets.US_ASCII));
            if (bodyBytes != null) output.write(bodyBytes);
            output.flush();
            return readResponse();
        }

        private RtspResponse readResponse() throws IOException {
            String status = readLine(input);
            if (status == null || !status.startsWith("RTSP/")) {
                throw new IOException("invalid RTSP response: " + status);
            }
            String[] statusParts = status.split(" ", 3);
            int statusCode = statusParts.length > 1 ? Integer.parseInt(statusParts[1]) : -1;
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int separator = line.indexOf(':');
                if (separator > 0) headers.put(line.substring(0, separator).trim().toLowerCase(Locale.US),
                        line.substring(separator + 1).trim());
            }
            int contentLength = Integer.parseInt(headers.getOrDefault("content-length", "0"));
            byte[] body = new byte[contentLength];
            int offset = 0;
            while (offset < body.length) {
                int count = input.read(body, offset, body.length - offset);
                if (count < 0) throw new IOException("RTSP body ended early");
                offset += count;
            }
            String text = new String(body, StandardCharsets.UTF_8);
            if (statusCode < 200 || statusCode >= 300) {
                throw new IOException("RTSP " + statusCode + " " + text + " for " + aggregateUri);
            }
            return new RtspResponse(headers, text);
        }

        private static String readLine(BufferedInputStream input) throws IOException {
            ByteArrayOutputStream result = new ByteArrayOutputStream(128);
            int previous = -1;
            while (true) {
                int value = input.read();
                if (value < 0) return result.size() == 0 ? null
                        : result.toString(StandardCharsets.US_ASCII.name());
                if (previous == '\r' && value == '\n') {
                    byte[] bytes = result.toByteArray();
                    return new String(bytes, 0, Math.max(0, bytes.length - 1),
                            StandardCharsets.US_ASCII);
                }
                result.write(value);
                previous = value;
                if (result.size() > 16 * 1024) throw new IOException("RTSP header line too long");
            }
        }
    }
}
