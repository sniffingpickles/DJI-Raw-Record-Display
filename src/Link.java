package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import android.net.Network;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Paired camera only. Control/metadata on UDP 9004, with no monitor-video registration. */
final class Link implements AutoCloseable {
  static final String HOST = "192.168.2.1";
  final DatagramSocket sock;
  final Session s;
  volatile int state = -1, mode = -1, elapsed, free, format = -1;
  volatile long statusAt, profileAt;
  volatile boolean closed;
  private int seed, session, seq, msg = 1, tel, extra, video;
  private boolean gotTel;
  private long lastAck, beat;
  private volatile int page;
  volatile int loopRead = -1;
  volatile int recordingFormat = -1;
  volatile long recordingHandle = -1;
  private final Map<Integer, byte[]> chunks = new ConcurrentHashMap<>();
  final Set<String> names = new LinkedHashSet<>();
  static final byte[] HEART = hex("1700462373415050000000000002");

  Link(Session s, Network n) throws Exception {
    this.s = s;
    sock = new DatagramSocket();
    try {
      n.bindSocket(sock);
      sock.connect(InetAddress.getByName(HOST), 9004);
    } catch (Exception ex) {
      sock.close();
      throw ex;
    }
  }

  private void send(int type, int index, byte[] body) throws Exception {
    byte[] out = new byte[8 + body.length];
    put(out, 0, out.length | 32768);
    put(out, 2, session);
    put(out, 4, index);
    out[6] = (byte) type;
    for (int k = 0; k < 7; k++) out[7] ^= out[k];
    System.arraycopy(body, 0, out, 8, body.length);
    sock.send(new DatagramPacket(out, out.length));
  }

  synchronized void command(int dest, int cmd, byte[] data) throws Exception {
    int id = seq;
    seq = (seq + 8) & 65535;
    byte[] pre = new byte[12];
    put(pre, 0, id - 32);
    put(pre, 2, id);
    pre[8] = (byte) msg++;
    pre[9] = 1;
    pre[10] = 96;
    send(5, id, join(pre, packet(dest, id, 0x40, cmd, data)));
  }

  private void receive(Frame f) {
    byte[] b = f.data;
    if (f.from == 1
        && f.to == 2
        && f.cmd == 0x28e
        && f.flag == 0xc0
        && b.length == 10
        && Arrays.equals(Arrays.copyOf(b, 6), hex("000001180004"))) {
      loopRead = le(b, 6);
    } else if (f.cmd == 0x280 && b.length >= 58) {
      state = u(b[0]) & 192;
      mode = u(b[57]);
      elapsed = le(b, 29);
      free = (int) word(b, 9);
      statusAt = now();
    } else if (f.cmd == 0x292
        && f.from == 1
        && f.to == 2
        && f.flag == 0xc0
        && b.length >= 13
        && b[0] == 0) {
      // Recording info contains a packed media handle. It is not a filename or a timestamp.
      recordingHandle = ((long) le(b, 1) << 16) | le(b, 3);
      recordingFormat = (u(b[9]) << 8) | u(b[10]);
    } else if (f.cmd == 0x99) {
      byte[] v = f.topic("cam_video_param_v2");
      if (v != null && v.length >= 2) {
        format = (u(v[0]) << 8) | u(v[1]);
        profileAt = now();
      }
    } else if (f.cmd == 0x27 && b.length >= 10 && le(b, 0) == 0x014a && le(b, 4) == page) {
      int n = (int) word(b, 6);
      if (n >= 0 && n < 32) chunks.putIfAbsent(n, Arrays.copyOfRange(b, 10, b.length));
    }
  }

  private boolean valid(byte[] b, int n) {
    if (n < 8 || (le(b, 0) & 0x7fff) != n) return false;
    int xor = 0;
    for (int i = 0; i < 8; i++) xor ^= b[i];
    return xor == 0;
  }

  void open() throws Exception {
    Random rand = new Random();
    session = rand.nextInt(65536);
    seed = rand.nextInt(65536) & 65528;
    seq = video = extra = tel = seed;
    byte[] hello =
        hex("000064006400c005140000640000019001c005140000640014006400c00514000064000101040102");
    put(hello, 0, seed);
    sock.setSoTimeout(1200);
    byte[] data = new byte[8192];
    for (int i = 0; ; i++) {
      require(i < 5, "Camera control timed out. Reconnect with Mimo closed.");
      send(0, 0, hello);
      DatagramPacket p = new DatagramPacket(data, data.length);
      try {
        sock.receive(p);
      } catch (SocketTimeoutException e) {
        continue;
      }
      if (valid(data, p.getLength()) && data[6] == 0) {
        session = le(data, 2);
        break;
      }
      s.pause(160);
    }
    sock.setSoTimeout(18);
    new Thread(this::pump, "Camera-control").start();
    command(0x28, 0x99, topic("cam_video_param_v2", 0x6a63));
    long until = now() + 4200;
    while ((statusAt == 0 || profileAt == 0) && now() < until) s.pause(100);
    s.log("control mode=" + mode + " state=" + state + " format=" + format + " freeMB=" + free);
    checkIdle();
    // Read the duration on the active transport, even if Bluetooth went quiet.
    for (int i = 0; i < 3 && loopRead < 0; i++) {
      command(1, 0x28e, hex("00011800"));
      s.pause(310);
    }
    s.log("loop wifi_s=" + loopRead);
    if (loopRead >= 0) s.loop = loopRead;
    require(s.loop == 300, "Check Video → Loop Duration → 5 min and reconnect.");
    for (int attempt = 0; attempt < 3 && names.isEmpty(); attempt++) names.addAll(recent(false));
    require(
        !names.isEmpty(),
        "Keep a numbered DJI video on the card. Default file names are required.");
  }

  void checkIdle() throws Exception {
    require(
        now() - statusAt < 2500 && mode == 1 && state == 0,
        "Waiting for idle Video mode. Stop any recording and reconnect.");
    require(format == 0x0a06 && now() - profileAt < 4000, "Set camera to 1080p60 and reconnect.");
    require(free > 1750, "Free at least 2 GB on the microSD card, then reconnect.");
  }

  Set<String> recent(boolean afterStop) throws Exception {
    Set<String> snapshot = new LinkedHashSet<>();
    page++;
    chunks.clear();
    byte[] query =
        hex("4a002a10010000000000010000002d000d0100ffffffffffffffff000100000000000000000000000000");
    query[4] = (byte) page;
    query[14] = 2;
    command(1, 0x26, query);
    // Session.closed is true during cleanup. Only read metadata once stop is confirmed.
    if (afterStop) Thread.sleep(700);
    else s.pause(700);
    if (chunks.isEmpty()) return snapshot;
    byte[] ack = hex("4a040e1000000000000000000000");
    put(ack, 4, page);
    put(ack, 10, chunks.size());
    command(1, 0x26, ack);
    StringBuilder manifest = new StringBuilder();
    for (int i = 0; chunks.containsKey(i); i++)
      manifest.append(new String(chunks.get(i), StandardCharsets.ISO_8859_1));
    snapshot.addAll(LoopFiles.paths(manifest));
    s.log("directory names=" + snapshot.size() + " bytes=" + manifest.length());
    return snapshot;
  }

  void pump() {
    byte[] b = new byte[8192];
    DatagramPacket p = new DatagramPacket(b, b.length);
    try {
      while (!closed) {
        if (now() - lastAck >= 19) {
          byte[] ack = new byte[26];
          int off = 0;
          for (int cur : new int[] {video, tel, extra}) {
            put(ack, off, cur);
            put(ack, off + 2, cur);
            off += 8;
          }
          send(4, 0, ack);
          lastAck = now();
        }
        if (now() - beat >= 1000) {
          command(0x28, 0x88, HEART);
          beat = now();
        }
        p.setLength(b.length);
        try {
          sock.receive(p);
        } catch (SocketTimeoutException e) {
          continue;
        }
        int n = p.getLength();
        if (!valid(b, n) || le(b, 2) != session) continue;
        int id = le(b, 4);
        switch (b[6]) {
          case 1:
            if (n >= 28) {
              if (!gotTel) tel = le(b, 18);
              extra = le(b, 26);
            }
            break;
          case 2:
            video = id & 65528;
            continue;
          case 3:
            gotTel = true;
            if ((short) (id - tel) > 0) tel = id;
            break;
          case 5:
            break;
          default:
            continue;
        }
        parse(b, 8, n, this::receive, false);
      }
    } catch (Exception ex) {
      if (!closed) s.log("control " + ex.getClass().getSimpleName());
    }
  }

  boolean stopRecording(Radio radio) {
    long began = now();
    for (int i = 0; i < 9; i++) {
      if (i >= 4 && now() - statusAt > 3000 && radio.idleSince(began + 500)) return true;
      if (state == 0 && statusAt > began + 100) return true;
      try {
        if (i == 0 || state != 192 || now() - statusAt > 1000) command(1, 0x202, new byte[] {0});
        if ((i == 2 || i == 5) && (now() - statusAt > 1000 || state == 128))
          radio.send(1, 0x202, new byte[] {0});
      } catch (Exception ignored) {
      }
      for (int j = 0; j < 8; j++) {
        if (state == 0 && statusAt > began + 100) return true;
        try {
          Thread.sleep(110);
        } catch (InterruptedException ignored) {
        }
      }
    }
    return state == 0 && statusAt > began;
  }

  public void close() {
    closed = true;
    sock.close();
  }
}
