package dev.oa4.loop;

/**
 * Read only the video sample count, if a finished MP4 appends its index to our range reads. No
 * lookup through arbitrary paths. On some recordings the header is rewritten in place.
 */
final class ClipIndex {
  private final byte[] scratch = new byte[65536 + 24];
  private int carry;
  private boolean video;
  int expected;

  private static int be(byte[] a, int p) {
    return (a[p] << 24) | ((a[p + 1] & 255) << 16) | ((a[p + 2] & 255) << 8) | (a[p + 3] & 255);
  }

  void reset() {
    carry = expected = 0;
    video = false;
  }

  void inspect(byte[] chunk, int count) {
    if (expected != 0) return;
    System.arraycopy(chunk, 0, scratch, carry, count);
    int n = count + carry;
    for (int i = 4; i + 16 <= n; i++) {
      if (scratch[i] == 'h' && be(scratch, i) == 0x68646c72) {
        video = be(scratch, i + 12) == 0x76696465; // hdlr / vide
      } else if (video && scratch[i] == 's' && be(scratch, i) == 0x7374737a) {
        int samples = be(scratch, i + 12), length = be(scratch, i - 4);
        if (samples > 0
            && samples < 5000
            && be(scratch, i + 8) == 0
            && length == 20 + samples * 4) {
          expected = samples;
          return;
        }
      }
    }
    carry = Math.min(20, n);
    System.arraycopy(scratch, n - carry, scratch, 0, carry);
  }
}
