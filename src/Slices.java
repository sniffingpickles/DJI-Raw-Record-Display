package dev.oa4.loop;

import java.util.Arrays;

/** The previously measured single-slice HEVC Main 10 profile, not a general MP4 demuxer. */
final class Slices {
  static final byte[] CSD =
      Wire.hex(
          "0000000140010c01ffff22200000030000030000030000030096ac0c000003019000005da9400000000142010122200000030000030000030000030096a003c08010e7ed96bbb726bb135010101040000019000005da82000000014401c073c089");

  interface Sink {
    void accept(byte[] nal, boolean key) throws Exception;
  }

  private final byte[] buf = new byte[2097152];
  private final Sink sink;
  int end, count;
  boolean primed;

  Slices(Sink sink) {
    this.sink = sink;
  }

  void restart(boolean reset) {
    count = 0;
    end = 0;
    if (reset) primed = false;
  }

  void push(byte[] data, int n) throws Exception {
    Wire.require(end + n <= buf.length, "Unexpected video slice size.");
    System.arraycopy(data, 0, buf, end, n);
    end += n;
    int p = 0;
    while (p + 7 <= end) {
      if (buf[p] != 0 || (buf[p + 1] & 255) > 24 || buf[p + 5] != 1) {
        p++;
        continue;
      }
      int code = buf[p + 6] & 248;
      boolean key = buf[p + 4] == 40 && code == 168;
      if (!key && !(primed && buf[p + 4] == 2 && code == 208)) {
        p++;
        continue;
      }
      int len = ((buf[p + 1] & 255) << 16) | ((buf[p + 2] & 255) << 8) | (buf[p + 3] & 255);
      if (len < 512 || len > 1600000) {
        p++;
        continue;
      }
      if (end - p < len + 4) break;
      byte[] unit = Arrays.copyOfRange(buf, p, p + 4 + len);
      unit[0] = unit[1] = unit[2] = 0;
      unit[3] = 1;
      primed = true;
      sink.accept(unit, key);
      count++;
      p += len + 4;
    }
    if (p > 0) {
      end -= p;
      System.arraycopy(buf, p, buf, 0, end);
    }
  }
}
