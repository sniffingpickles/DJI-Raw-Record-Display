package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import java.io.*;
import java.net.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

/** Follows only the new recording. File bodies stay in memory. */
final class Movie {
  static final Pattern NAME =
      Pattern.compile("(DCIM/DJI_\\d{3}/DJI_)(\\d{14})_(\\d{4,5})_([A-Z0-9_]{1,14})");
  static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.US);
  final Session s;
  final Slices slices;
  final ClipIndex index = new ClipIndex();
  final byte[] buf = new byte[65536];
  final Set<String> used = new HashSet<>();
  String prefix, path, firstPath;
  int next, initial, segment, candidate, misses, requests, retries;
  long firstTime,
      base,
      offset,
      total,
      progress,
      bytes,
      uiAt,
      lastBytes,
      firstData,
      lastFrame,
      firstStamp;
  volatile int received, clip, skips;
  volatile double mbps, inputFps;
  volatile long lag;
  int previousCount;

  Movie(Session s) throws Exception {
    this.s = s;
    slices =
        new Slices(
            (nal, intra) -> {
              s.pipeline.offer(nal, intra);
              received++;
              lastFrame = now();
              if (received == 1) {
                firstTime = now();
                s.log("first_frame_ms=" + (firstTime - s.activeSince));
                s.step("Buffering video", "Filling the startup buffer before the first picture.");
              }
            });
    for (String entry : s.control.names) {
      Matcher m = NAME.matcher(entry);
      if (!m.matches()) continue;
      int i = Integer.parseInt(m.group(3));
      if (i >= next) {
        prefix = m.group(1);
        next = i + 1;
      }
      used.add(entry);
    }
    initial = next;
    require(prefix != null && initial < 10000, "Use DJI’s default file numbering.");
  }

  String name(long at, int number, String ending) {
    return prefix
        + CLOCK.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
        + String.format(Locale.US, "_%04d_", number)
        + ending;
  }

  List<String> candidates() {
    if (segment > 0) {
      // Observed AC203 loop naming keeps timestamp and DCF index across all segments.
      return Collections.singletonList(
          name(base, initial, String.format(Locale.US, "D_%03d", segment + 1)));
    }
    LinkedHashSet<String> keys = new LinkedHashSet<>();
    for (int distance = 0; distance <= 13; distance++) {
      for (int sign : new int[] {1, -1}) {
        int off = distance * sign;
        keys.add(name(s.shutter + (s.delta + off) * 1000L, initial, "D_001"));
        if (distance <= 3) keys.add(name(s.shutter + off * 1000L, initial, "D_001"));
      }
    }
    keys.removeAll(used);
    return new ArrayList<>(keys);
  }

  int pull(String key, int amount) throws Exception {
    URL address = new URL("http://" + Link.HOST + "/v2?storage=0&path=" + key + ".MP4");
    HttpURLConnection c = (HttpURLConnection) s.camera.openConnection(address, Proxy.NO_PROXY);
    c.setConnectTimeout(1100);
    c.setReadTimeout(2000);
    c.setInstanceFollowRedirects(false);
    c.setUseCaches(false);
    c.setRequestProperty("Accept-Encoding", "identity");
    c.setRequestProperty("Range", "bytes=" + offset + "-" + (offset + amount - 1));
    int got = 0;
    boolean complete = false;
    requests++;
    try {
      int rc = c.getResponseCode();
      String range = c.getHeaderField("Content-Range");
      if (rc != 206 || range == null || !range.startsWith("bytes " + offset + "-")) return 0;
      long size = Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
      if (size <= offset) return 0;
      total = size;
      try (InputStream in = c.getInputStream()) {
        if (path == null) {
          DataInputStream header = new DataInputStream(in);
          header.readFully(buf, 0, 8);
          require(
              buf[4] == 'f' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p',
              "Camera returned an unsupported file.");
          Matcher m = NAME.matcher(key);
          require(m.matches(), "Unexpected file pattern.");
          long stamp =
              LocalDateTime.parse(m.group(2), CLOCK)
                  .atZone(ZoneId.systemDefault())
                  .toInstant()
                  .toEpochMilli();
          if (segment == 0) {
            base = stamp;
            if (s.options.learn) s.app.calibrated((int) Math.round((stamp - s.shutter) / 1000.0));
          }
          next = Integer.parseInt(m.group(3));
          path = key;
          used.add(key);
          clip = segment + 1;
          firstStamp = stamp;
          if (clip == 1) firstPath = key;
          s.log(
              "clip="
                  + clip
                  + " suffix="
                  + m.group(4)
                  + " file_step="
                  + (next - initial)
                  + " clock_delta="
                  + Math.round((stamp - s.shutter) / 1000.0)
                  + " requests="
                  + requests
                  + " freeMB="
                  + s.control.free);
          if (firstData == 0) firstData = uiAt = now();
          offset = got = 8;
          bytes += 8;
          progress = now();
          slices.push(buf, 8);
        }
        while (got < amount) {
          s.checkLive();
          int n = in.read(buf, 0, Math.min(buf.length, amount - got));
          if (n <= 0) break;
          got += n;
          bytes += n;
          offset += n;
          progress = now();
          if (slices.count > 2900) index.inspect(buf, n);
          slices.push(buf, n);
          stats();
        }
        complete = true;
      }
    } finally {
      if (!complete) c.disconnect();
    }
    return got;
  }

  void checkRetention() {
    if (firstPath == null || !used.contains(firstPath) || path.equals(firstPath)) return;
    HttpURLConnection conn = null;
    try {
      URL u = new URL("http://" + Link.HOST + "/v2?storage=0&path=" + firstPath + ".MP4");
      conn = (HttpURLConnection) s.camera.openConnection(u, Proxy.NO_PROXY);
      conn.setConnectTimeout(450);
      conn.setReadTimeout(500);
      conn.setUseCaches(false);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestProperty("Range", "bytes=0-7");
      int code = conn.getResponseCode();
      long length = conn.getContentLengthLong();
      s.log(
          "first_clip_check at="
              + clip
              + " http="
              + code
              + " length="
              + length
              + " freeMB="
              + s.control.free);
    } catch (Exception ex) {
      s.log("first_clip_check inconclusive");
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  int checkedClip;

  void stats() {
    long t = now(), ms = t - uiAt;
    if (ms < 2000) return;
    mbps = (bytes - lastBytes) * .008 / ms;
    inputFps = (received - previousCount) * 1000.0 / ms;
    lag = Math.max(0, t - s.activeSince - s.pipeline.sent * 1001L / 60);
    s.log(
        String.format(
            Locale.US,
            "frames=%d out=%d queue=%d input=%.1f fps=%.2f Mbps=%.1f clip=%d fileFrames=%d lagMs=%d"
                + " skips=%d retries=%d",
            received,
            s.pipeline.sent,
            s.pipeline.queue.size(),
            inputFps,
            s.pipeline.fps,
            mbps,
            clip,
            slices.count,
            lag,
            skips,
            retries));
    previousCount = received;
    lastBytes = bytes;
    uiAt = t;
  }

  void follow() throws Exception {
    progress = now();
    List<String> keys = candidates();
    while (true) {
      s.checkLive();
      long t = now();
      if (path != null && offset > 8000000 && slices.count == 0)
        throw new Problem("Unsupported video profile. Select HEVC 10-bit at 1080p60.");
      if (t - progress > 23000)
        throw new Problem(
            path == null
                ? "Loop file missing. Check the clock offset in Settings and use default DJI names."
                : "Video stopped arriving. Move closer and reconnect.");
      if (path != null
          && slices.count > 3150
          && offset >= total
          && t - progress > (index.expected > 0 ? 80 : 600)
          && t - s.activeSince > (segment + 1) * 60000L - 1000) {
        s.log(
            "boundary clip="
                + clip
                + " frames="
                + slices.count
                + " videoIndex="
                + index.expected
                + " read_bytes="
                + offset);
        index.reset();
        segment++;
        next++;
        path = null;
        offset = total = 0;
        slices.restart(false);
        keys = candidates();
        candidate = 0;
        progress = t;
      }
      if (path == null && segment == 0 && t - s.activeSince < 850) {
        s.pause(80);
        continue;
      }
      String key = path == null ? keys.get(candidate++ % keys.size()) : path;
      int ask =
          (int)
              (offset == 0 ? 131072 : total > offset ? Math.min(total - offset, 3145728) : 262144);
      int n = 0;
      try {
        n = pull(key, ask);
      } catch (Problem ex) {
        throw ex;
      } catch (IOException ex) {
        retries++;
        if (retries < 4) s.log("http " + ex.getClass().getSimpleName());
      }
      if (n == 0) {
        misses++;
        if (path == null && candidate % Math.max(35, keys.size()) == 0)
          s.log("waiting clip=" + (segment + 1) + " tries=" + candidate);
        s.pause(path == null && segment == 0 ? 28 : 65);
      }
      if ((clip == 2 || clip == 7 || clip == 8)
          && checkedClip != clip
          && slices.count > 550
          && s.pipeline.queue.size() > 70) {
        checkedClip = clip;
        checkRetention();
      }
      if (s.pipeline.queue.size() > 160) s.pause(70);
    }
  }
}
