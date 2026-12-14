package dev.oa4.loop;

import static dev.oa4.loop.Wire.*;

import android.media.*;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.concurrent.*;

/** Single GL thread, paced from the measured 60000/1001 camera timeline. */
final class Pipeline implements AutoCloseable {
  final Session s;
  final Surface preview;
  final Thread worker = new Thread(this::process, "Loop-video");
  final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(240);
  final CountDownLatch armed = new CountDownLatch(1);
  volatile int shown, sent, underflows, ptsErrors;
  volatile String failed;
  volatile double fps, outputMbps;
  volatile long previous = -1, firstOutput, lastOutput, firstShown, totalBytes;
  volatile boolean done;
  Monitor monitor;
  MediaCodec encoder, decoder;
  final MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();
  long window, bytes;
  int startCount;

  Pipeline(Session session, Surface output) {
    s = session;
    preview = output;
  }

  void start() throws Exception {
    worker.start();
    require(armed.await(10, TimeUnit.SECONDS), "Phone codecs did not start.");
    if (failed != null) throw new Problem(failed);
  }

  void offer(byte[] unit, boolean key) throws Exception {
    while (!queue.offer(unit, 50, TimeUnit.MILLISECONDS)) s.checkLive();
  }

  void drain() throws Exception {
    for (; ; ) {
      int index = encoder.dequeueOutputBuffer(encInfo, 0);
      if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue;
      if (index < 0) return;
      boolean config = (encInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
      if (encInfo.size > 0) {
        if (monitor != null && (config || s.usb)) {
          ByteBuffer src = encoder.getOutputBuffer(index);
          byte[] chunk = new byte[encInfo.size];
          src.position(encInfo.offset);
          src.get(chunk);
          if (config) monitor.config = chunk;
          else
            monitor.send(
                encInfo.presentationTimeUs,
                chunk,
                (encInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0);
        }
        if (!config) {
          sent++;
          bytes += encInfo.size;
          totalBytes += encInfo.size;
          if (previous >= encInfo.presentationTimeUs) ptsErrors++;
          previous = encInfo.presentationTimeUs;
          long t = now();
          if (sent == 1) firstOutput = t;
          lastOutput = t;
          if (window == 0) window = t;
          if (t - window >= 2000) {
            fps = (sent - startCount) * 1000.0 / (t - window);
            outputMbps = bytes * .008 / (t - window);
            window = t;
            startCount = sent;
            bytes = 0;
          }
        }
      }
      encoder.releaseOutputBuffer(index, false);
    }
  }

  void process() {
    Surface output = null;
    Renderer gl = new Renderer();
    try {
      MediaFormat enc = MediaFormat.createVideoFormat("video/avc", 1920, 1080);
      enc.setInteger(
          MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
      enc.setInteger(MediaFormat.KEY_BIT_RATE, s.options.mbps * 1000000);
      enc.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
      enc.setInteger(
          MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
      enc.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
      enc.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
      encoder = MediaCodec.createEncoderByType("video/avc");
      encoder.configure(enc, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
      output = encoder.createInputSurface();
      encoder.start();
      gl.init(preview, output);
      MediaFormat dec = MediaFormat.createVideoFormat("video/hevc", 1920, 1080);
      dec.setByteBuffer("csd-0", ByteBuffer.wrap(Slices.CSD));
      dec.setFloat(MediaFormat.KEY_FRAME_RATE, 60000f / 1001f);
      dec.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2097152);
      decoder = MediaCodec.createDecoderByType("video/hevc");
      decoder.configure(dec, gl.decoder, null, 0);
      decoder.start();
      if (s.options.usb) monitor = new Monitor(s);
      s.log("codecs " + decoder.getName() + " -> " + encoder.getName());
      armed.countDown();
      MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
      int fed = 0;
      byte[] next = null;
      long anchor = 0;
      // The first new file can trail the camera by more than 3 seconds.
      // Pre-roll once, then follow a single clock for all clips.
      while (!done && (queue.size() < 40 || now() - s.activeSince < s.options.bufferMs))
        Thread.sleep(10);
      while (!done) {
        drain();
        if (next == null) next = queue.poll(2, TimeUnit.MILLISECONDS);
        if (next != null) {
          int i = decoder.dequeueInputBuffer(1800);
          if (i >= 0) {
            ByteBuffer b = decoder.getInputBuffer(i);
            b.clear();
            b.put(next);
            decoder.queueInputBuffer(i, 0, next.length, fed * 1001000L / 60, 0);
            fed++;
            next = null;
          }
        }
        int k = decoder.dequeueOutputBuffer(info, 2400);
        if (k >= 0) {
          long time = System.nanoTime(), pts = shown * 1001000000L / 60;
          if (anchor == 0) anchor = time;
          if (time - anchor - pts > 180000000L) {
            anchor = time - pts;
            underflows++;
            s.log("rebuffer count=" + underflows + " frame=" + shown);
          }
          long sleep = anchor + pts - time;
          if (sleep > 0) TimeUnit.NANOSECONDS.sleep(sleep);
          decoder.releaseOutputBuffer(k, true);
          gl.draw(pts + 1000000000L);
          if (shown == 0) {
            firstShown = now();
            s.log("first_picture_ms=" + (firstShown - s.startAt));
          }
          shown++;
          drain();
          if (shown > sent + 120) throw new Problem("Encoder has stalled.");
        }
      }
    } catch (Exception e) {
      if (!done) {
        failed =
            e instanceof Problem
                ? e.getMessage()
                : "Video pipeline failed. Check the HEVC profile.";
        s.log("video failure " + e.getClass().getSimpleName() + " at " + e.getStackTrace()[0]);
      }
    } finally {
      armed.countDown();
      if (monitor != null) monitor.close();
      release(decoder);
      gl.close();
      if (output != null) output.release();
      release(encoder);
      s.log(
          "video end preview="
              + shown
              + " encoded="
              + sent
              + " ptsErrors="
              + ptsErrors
              + " rebuffers="
              + underflows);
    }
  }

  void release(MediaCodec c) {
    if (c != null) {
      try {
        c.stop();
      } catch (Exception ignored) {
      }
      c.release();
    }
  }

  public void close() {
    done = true;
    worker.interrupt();
    try {
      worker.join(2600);
    } catch (InterruptedException ignored) {
    }
  }
}
