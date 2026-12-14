package dev.oa4.loop;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import java.io.*;
import java.util.concurrent.*;

/** An optional ADB-forwarded local video sink. Never binds a network port. */
final class Monitor implements AutoCloseable {
  static final class Sample {
    final long pts;
    final byte[] data;
    final boolean key;

    Sample(long time, byte[] b, boolean i) {
      pts = time;
      data = b;
      key = i;
    }
  }

  final Session session;
  volatile LocalServerSocket server;
  volatile LocalSocket client;
  final BlockingQueue<Sample> packets = new ArrayBlockingQueue<>(100);
  volatile byte[] config;
  volatile boolean done;

  Monitor(Session s) {
    session = s;
    new Thread(this::run, "Loop-private-output").start();
  }

  void send(long pts, byte[] bytes, boolean key) {
    if (session.usb && !packets.offer(new Sample(pts, bytes, key))) {
      session.log("receiver queue full");
      session.usb = false;
      disconnect();
    }
  }

  void run() {
    try {
      server = new LocalServerSocket("dev.oa4.loop.monitor");
      while (!done) {
        try (LocalSocket sock = server.accept()) {
          if (sock.getPeerCredentials().getUid() != 2000) continue;
          client = sock;
          packets.clear();
          session.usb = true;
          DataOutputStream out =
              new DataOutputStream(new BufferedOutputStream(sock.getOutputStream(), 65536));
          boolean streaming = false;
          while (!done && session.usb) {
            Sample p = packets.poll(300, TimeUnit.MILLISECONDS);
            if (p == null) continue;
            if (!streaming && (!p.key || config == null)) continue;
            if (!streaming) {
              out.writeInt(config.length);
              out.write(config);
              streaming = true;
              session.log("USB receiver linked");
            }
            out.writeLong(p.pts);
            out.writeInt(p.data.length);
            out.write(p.data);
            out.flush();
          }
        } catch (IOException ignored) {
        } finally {
          client = null;
          session.usb = false;
        }
      }
    } catch (Exception e) {
      if (!done) session.log("USB monitor unavailable");
    } finally {
      try {
        if (server != null) server.close();
      } catch (Exception ignored) {
      }
    }
  }

  void disconnect() {
    try {
      if (client != null) client.close();
    } catch (Exception ignored) {
    }
  }

  public void close() {
    done = true;
    disconnect();
    try {
      if (server != null) server.close();
    } catch (Exception ignored) {
    }
  }
}
