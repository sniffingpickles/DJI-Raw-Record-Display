package dev.oa4.loop;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;

final class Wire {
  static long now() {
    return System.nanoTime() / 1000000;
  }

  static int u(byte b) {
    return b & 255;
  }

  static int le(byte[] b, int i) {
    return u(b[i]) + (u(b[i + 1]) << 8);
  }

  static long word(byte[] b, int i) {
    return le(b, i) + 65536L * le(b, i + 2);
  }

  static void put(byte[] b, int i, int x) {
    b[i] = (byte) x;
    b[i + 1] = (byte) (x >> 8);
  }

  static byte[] hex(String s) {
    byte[] a = new byte[s.length() / 2];
    for (int i = 0; i < a.length; i++)
      a[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
    return a;
  }

  static byte[] join(byte[]... parts) {
    int n = 0;
    for (byte[] p : parts) n += p.length;
    byte[] a = new byte[n];
    int i = 0;
    for (byte[] p : parts) {
      System.arraycopy(p, 0, a, i, p.length);
      i += p.length;
    }
    return a;
  }

  static byte[] packed(String s) {
    byte[] a = s.getBytes(StandardCharsets.UTF_8);
    if (a.length > 255) throw new IllegalArgumentException();
    return join(new byte[] {(byte) a.length}, a);
  }

  static byte[] topic(String name, int id) {
    byte[] n = name.getBytes(StandardCharsets.US_ASCII);
    return ByteBuffer.allocate(19 + n.length)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(0x202)
        .putInt(id)
        .put(new byte[3])
        .putShort((short) (6 + n.length))
        .putShort((short) n.length)
        .put(n)
        .putInt(0)
        .array();
  }

  static int crc(byte[] a, int offset, int count, int v, int poly) {
    for (int i = 0; i < count; i++) {
      v ^= u(a[offset + i]);
      for (int bit = 0; bit < 8; bit++) v = (v >>> 1) ^ ((v & 1) == 0 ? 0 : poly);
    }
    return v;
  }

  static byte[] packet(int target, int seq, int flag, int command, byte[] payload) {
    byte[] a = new byte[payload.length + 13];
    a[0] = 85;
    put(a, 1, 1024 + a.length);
    a[3] = (byte) crc(a, 0, 3, 0x77, 0x8c);
    a[4] = 2;
    a[5] = (byte) target;
    put(a, 6, seq);
    a[8] = (byte) flag;
    a[9] = (byte) (command >> 8);
    a[10] = (byte) command;
    System.arraycopy(payload, 0, a, 11, payload.length);
    put(a, a.length - 2, crc(a, 0, a.length - 2, 0x3692, 0x8408));
    return a;
  }

  static final class Frame {
    final int from, to, seq, flag, cmd;
    final byte[] data;

    Frame(byte[] a, int p, int n) {
      from = u(a[p + 4]);
      to = u(a[p + 5]);
      seq = le(a, p + 6);
      flag = u(a[p + 8]);
      cmd = (u(a[p + 9]) << 8) | u(a[p + 10]);
      data = Arrays.copyOfRange(a, p + 11, p + n - 2);
    }

    byte[] topic(String name) {
      if (cmd != 0x99 || data.length < 23 || le(data, 0) != 0x602) return null;
      int n = le(data, 13), start = 23 + n;
      if (start > data.length
          || n != name.length()
          || le(data, 21 + n) != data.length - start
          || !name.equals(new String(data, 15, n, StandardCharsets.US_ASCII))) return null;
      return Arrays.copyOfRange(data, start, data.length);
    }
  }

  static int parse(byte[] a, int start, int end, Consumer<Frame> frames, boolean stream) {
    int p = start;
    while (p + 4 <= end) {
      if (a[p] != 85 || crc(a, p, 3, 0x77, 0x8c) != u(a[p + 3])) {
        p++;
        continue;
      }
      int n = le(a, p + 1) & 1023;
      if (n < 13) {
        p++;
        continue;
      }
      if (p + n > end) {
        if (stream) break;
        p++;
        continue;
      }
      if (crc(a, p, n - 2, 0x3692, 0x8408) != le(a, p + n - 2)) {
        p++;
        continue;
      }
      frames.accept(new Frame(a, p, n));
      p += n;
    }
    return p;
  }

  static final class Problem extends IOException {
    Problem(String message) {
      super(message);
    }
  }

  static void require(boolean ok, String problem) throws Problem {
    if (!ok) throw new Problem(problem);
  }

  static final byte[] EMPTY = new byte[0];
}
