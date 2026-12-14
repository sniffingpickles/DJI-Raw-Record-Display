package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import java.io.*;
import java.time.*;
import java.util.*;

/** Host-only regression checks. These never access a radio or a camera. */
public class Checks {
  static void test(boolean pass) {
    if (!pass) throw new AssertionError();
  }

  static byte[] unit(int len, boolean intra, Random rnd) {
    byte[] b = new byte[len + 4];
    rnd.nextBytes(b);
    b[0] = 0;
    b[1] = (byte) (len >> 16);
    b[2] = (byte) (len >> 8);
    b[3] = (byte) len;
    b[4] = (byte) (intra ? 40 : 2);
    b[5] = 1;
    b[6] = (byte) (intra ? 168 : 208);
    return b;
  }

  static void testWire() {
    byte[] expected = hex("551104920201500140028e000118005214");
    test(Arrays.equals(expected, packet(1, 0x0150, 0x40, 0x28e, hex("00011800"))));
    byte[] corrupt = expected.clone();
    corrupt[11] = 7;
    for (int i = 1; i < expected.length; i++) {
      List<Frame> frames = new ArrayList<>();
      byte[] a = join(corrupt, expected, expected);
      int at = parse(a, 0, expected.length * 2 + i, frames::add, true);
      test(frames.size() == 1 && at == expected.length * 2);
      parse(a, at, a.length, frames::add, true);
      test(frames.size() == 2 && frames.get(0).seq == 0x150 && frames.get(1).cmd == 0x28e);
    }
    String key = "cam_video_param_v2";
    byte[] x = join(topic(key, 1), hex("000002000a06"));
    x[1] = 6;
    put(x, 11, x.length - 13);
    byte[] f = packet(2, 4, 0x40, 0x99, x);
    List<Frame> parsed = new ArrayList<>();
    parse(f, 0, f.length, parsed::add, false);
    test(parsed.size() == 1 && Arrays.equals(parsed.get(0).topic(key), hex("0a06")));
    test(parsed.get(0).topic("cam_status") == null);
  }

  static void testCuts() throws Exception {
    test(Slices.CSD.length == 97);
    Random rnd = new Random(17);
    ArrayDeque<byte[]> expected = new ArrayDeque<>();
    int[] count = {0};
    Slices slices =
        new Slices(
            (b, k) -> {
              byte[] raw = expected.removeFirst();
              test(k == (raw[4] == 40));
              raw[0] = raw[1] = raw[2] = 0;
              raw[3] = 1;
              test(Arrays.equals(raw, b));
              count[0]++;
            });
    for (int clip = 0; clip < 8; clip++) {
      slices.restart(clip == 0);
      for (int j = 0; j < 3600; j++) {
        byte[] u = unit(j % 60 == 0 ? 82033 : 580 + rnd.nextInt(2800), j % 60 == 0, rnd);
        expected.add(u);
        byte[] a = join(new byte[rnd.nextInt(70)], u);
        int off = 0;
        while (off < a.length) {
          int end = Math.min(a.length, off + (j == 0 ? 1 + off % 1177 : 1 + rnd.nextInt(65536)));
          slices.push(Arrays.copyOfRange(a, off, end), end - off);
          off = end;
        }
      }
      test(slices.count == 3600 && expected.isEmpty());
    }
    test(count[0] == 28800);
  }

  static void testIndex() {
    byte[] entries =
        hex(
            "0000002068646c72000000000000000076696465000000000000000000000000000038447374737a000000000000000000000e0c");
    for (int n = 1; n <= entries.length; n++) {
      ClipIndex index = new ClipIndex();
      for (int i = 0; i < entries.length; i += n) {
        byte[] b = Arrays.copyOfRange(entries, i, Math.min(i + n, entries.length));
        index.inspect(b, b.length);
      }
      test(index.expected == 3596);
      index.reset();
      test(index.expected == 0);
    }
  }

  static void testLoopFiles() throws Exception {
    ZoneId zone = ZoneId.of("Asia/Tokyo");
    LocalDateTime start = LocalDateTime.of(2031, 6, 30, 23, 59, 45);
    long shutter = start.atZone(zone).toInstant().toEpochMilli();
    String previous = "DCIM/DJI_002/DJI_20310630120000_0041_D";
    String clip = "DCIM/DJI_002/DJI_20310701000100_0042_D_001";
    Set<String> before = LoopFiles.paths(previous + ".MP4\0" + previous + ".LRF\0");
    test(before.equals(Set.of(previous)));
    LoopFiles files = new LoopFiles(before, zone);
    Set<String> after = LoopFiles.paths(previous + "\0" + clip + ".MP4\0" + clip + ".LRF");
    test(after.equals(Set.of(previous, clip)));
    test(!files.candidates(shutter, 0).contains(clip));
    long sent = shutter + 1330, received = shutter + 1390;
    Integer hint = LoopFiles.httpOffset(shutter + 76000, sent, received);
    test(hint == 75);
    test(LoopFiles.httpOffset(shutter - 29000, sent, received) == -30);
    test(LoopFiles.httpOffset(0, sent, received) == null);
    test(LoopFiles.httpOffset(shutter + 172800000L, sent, received) == null);
    test(LoopFiles.httpOffset(shutter, received, sent) == null);
    test(LoopFiles.httpOffset(shutter, sent, received + 2400) == null);
    test(files.liveCandidates(shutter, 300, true, null).get(0).equals(files.first(start)));
    test(files.liveCandidates(shutter, 300, true, hint).get(0).equals(clip));
    test(files.liveCandidates(shutter, 0, true, hint).get(0).equals(clip));
    test(files.liveCandidates(shutter, 0, true, hint - 2).contains(clip));
    test(!files.liveCandidates(shutter, 0, false, hint).contains(clip));
    test(files.liveCandidates(shutter, 75, false, hint - 30).get(0).equals(clip));
    test(files.liveCandidates(shutter, 75, true, 3600).containsAll(files.candidates(shutter, 75)));
    LoopFiles.Result result = files.recover(after, shutter, 0);
    test(result.finding == LoopFiles.Finding.OUT_OF_RANGE && result.seconds == 75);
    test(files.candidates(shutter, result.seconds).get(0).equals(clip));
    test(files.recover(after, shutter, 75).finding == LoopFiles.Finding.IN_RANGE);
    test(LoopFiles.segment(clip, 2).equals("DCIM/DJI_002/DJI_20310701000100_0042_D_002"));
    LoopFiles retry = new LoopFiles(after, zone);
    test(
        retry
            .candidates(shutter + 60000, result.seconds)
            .get(0)
            .equals("DCIM/DJI_002/DJI_20310701000200_0043_D_001"));
    for (int skew : new int[] {-86400, -300, -14, -13, -3, 0, 3, 13, 14, 300, 86400}) {
      String key = files.first(start.plusSeconds(skew));
      test(files.offset(key, shutter) == skew);
      test(files.candidates(shutter, 0).contains(key) == (Math.abs(skew) <= 13));
      test(files.candidates(shutter, 500).contains(key) == (Math.abs(skew) <= 3));
    }
    test(files.recover(before, shutter, 0).finding == LoopFiles.Finding.MISSING);
    test(
        files.recover(Set.of(LoopFiles.segment(clip, 2)), shutter, 0).finding
            == LoopFiles.Finding.MISSING);
    test(
        files.recover(Set.of(clip, LoopFiles.segment(clip, 2)), shutter, 0).finding
            == LoopFiles.Finding.AMBIGUOUS);
    for (String mismatch :
        new String[] {
          clip.replace("_0042_", "_0046_"),
          clip.replace("_0042_", "_00042_"),
          clip.replace("DJI_002/", "DJI_003/")
        })
      test(files.recover(Set.of(mismatch), shutter, 0).finding == LoopFiles.Finding.NUMBER_CHANGED);
    for (String bad :
        new String[] {
          clip.replace("20310701", "20310631"),
          files.first(start.plusSeconds(86401)),
          files.first(start.minusSeconds(86401))
        }) test(files.recover(Set.of(bad), shutter, 0).finding == LoopFiles.Finding.BAD_TIME);
    LoopFiles wide = new LoopFiles(Set.of(previous.replace("_0041_", "_10001_")), zone);
    test(wide.first(start).endsWith("_10002_D_001"));
    test(files.offset(files.first(start.minusSeconds(31)), shutter + 650) == -32);
  }

  static void testPreferences() {
    Options o = new Options(0, Integer.MAX_VALUE, Integer.MIN_VALUE, true, false, true);
    test(o.offset == 0 && o.bufferMs == 4300 && o.mbps == 8 && o.stats && !o.usb && o.learn);
    for (int ms : Options.BUFFERS)
      for (int rate : Options.RATES) {
        Options testCase = new Options(ms, rate, 74, false, true, false);
        test(
            testCase.bufferMs == ms
                && testCase.mbps == rate
                && testCase.offset == 74
                && !testCase.learn
                && testCase.usb
                && !testCase.stats);
      }
    test(Options.parseOffset(" -86400 ") == -86400 && Options.parseOffset(" +86400") == 86400);
    test(Options.parseOffset("−75") == -75 && Options.parseOffset("0") == 0);
    for (String bad : new String[] {"", " ", "00.5", "a", "86401", "-86401", "-2147483648"}) {
      try {
        Options.parseOffset(bad);
        throw new AssertionError("invalid clock offset accepted");
      } catch (NumberFormatException expected) {
      }
    }
    test(Options.timer(-1).equals("0:00") && Options.timer(125000).equals("2:05"));
    test(Options.waitHint(false, false, 25000).contains("20–40"));
    test(Options.waitHint(true, false, 1200).contains("5–10"));
    test(Options.waitHint(true, false, 11000).contains("waiting"));
    test(Options.waitHint(true, true, 11000).contains("finish"));
    test(
        Options.rate(0, 0, 0) == 0
            && Math.abs(Options.rate(26700, 1000, 446366) - 59.9485) < .0001);
  }

  public static void main(String[] args) throws Exception {
    testLoopFiles();
    testPreferences();
    testWire();
    testCuts();
    testIndex();
    System.out.println(
        "OK: loop lookup and clock recovery, settings, timers, measured fps, packet bytes, CRC,"
            + " split input, status, 28,800 synthetic slices across eight files.");
  }
}
