package de.privatepublic.pi.synth.sample;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads a WAV file into one mono channel (the channels averaged), for the
 * Granular engine. Its own RIFF parser, since javax.sound reads neither the
 * sampler chunk nor every format reliably: PCM 8 (unsigned), 16, 24 and 32
 * bit, float 32 and 64, plain or WAVE_FORMAT_EXTENSIBLE, any channel count.
 * Chunks it doesn't know are skipped, in any order; the {@code smpl} chunk
 * gives the root key ({@code dwMIDIUnityNote}), also after the audio.
 * Reads at most {@code maxSeconds} of audio and skips the rest.
 * No I/O policy: the caller opens and closes the stream.
 */
public final class WavReader {

	private WavReader() {}

	/** What a file holds: mono audio at its own rate, the root key (MIDI
	 * note, −1 without a {@code smpl} chunk) and whether it was cut. */
	public record Decoded(float[] mono, int sampleRate, int rootNote, boolean truncated) {}

	/** A file that can't be read as a WAV, with the reason for a notice. */
	public static final class WavException extends IOException {
		private static final long serialVersionUID = 1L;
		public WavException(String reason) { super(reason); }
	}

	private static final int FORMAT_PCM = 1, FORMAT_FLOAT = 3, FORMAT_EXTENSIBLE = 0xFFFE;

	public static Decoded read(final InputStream source, final double maxSeconds) throws IOException {
		final InputStream in = source instanceof BufferedInputStream ? source : new BufferedInputStream(source, 1 << 16);
		final byte[] head = new byte[12];
		if (readUpTo(in, head, 12) < 12 || !tag(head, 0, "RIFF") || !tag(head, 8, "WAVE")) {
			throw new WavException("not a WAV file");
		}
		int format = 0, channels = 0, rate = 0, bits = 0, blockAlign = 0;
		boolean haveFormat = false;
		float[] mono = null;
		boolean truncated = false;
		int root = -1;
		final byte[] ch = new byte[8];
		while (true) {
			if (!readChunkHeader(in, ch)) break;
			final long size = u32(ch, 4);
			if (tag(ch, 0, "fmt ")) {
				if (size < 16) throw new WavException("broken format chunk");
				final byte[] f = new byte[(int) Math.min(size, 64)];
				readFully(in, f, f.length);
				skip(in, size - f.length + (size & 1));
				format = u16(f, 0);
				channels = u16(f, 2);
				rate = (int) u32(f, 4);
				blockAlign = u16(f, 12);
				bits = u16(f, 14);
				if (format == FORMAT_EXTENSIBLE) {
					if (f.length < 26) throw new WavException("broken format chunk");
					format = u16(f, 24); // the sub-format GUID starts with the format code
				}
				haveFormat = true;
			}
			else if (tag(ch, 0, "data")) {
				if (!haveFormat) throw new WavException("audio before its format");
				checkFormat(format, channels, rate, bits, blockAlign);
				// 0 or 0xFFFFFFFF: a writer that never went back to fill it in
				final boolean unknown = size == 0 || size == 0xFFFFFFFFL;
				final long frames = unknown ? Long.MAX_VALUE : size / blockAlign;
				final long cap = (long) Math.floor(maxSeconds * rate);
				final long take = Math.min(frames, cap);
				final DataResult r = readFrames(in, format, channels, bits, blockAlign, take);
				mono = r.mono;
				if (unknown) {
					// no size to skip by: whatever follows can't be found
					truncated = r.complete && in.read() >= 0;
					break;
				}
				else {
					truncated = frames > cap;
					if (r.mono.length < take) break; // file shorter than it says
					skip(in, (frames - take) * blockAlign + (size - frames * blockAlign) + (size & 1));
				}
			}
			else if (tag(ch, 0, "smpl")) {
				final byte[] s = new byte[(int) Math.min(size, 36)];
				readFully(in, s, s.length);
				skip(in, size - s.length + (size & 1));
				if (s.length >= 16) {
					final long note = u32(s, 12);
					root = note <= 127 ? (int) note : -1;
				}
			}
			else {
				skip(in, size + (size & 1));
			}
		}
		if (mono == null) throw new WavException(haveFormat ? "no audio in the file" : "no format chunk");
		if (mono.length == 0) throw new WavException("no audio in the file");
		return new Decoded(mono, rate, root, truncated);
	}

	/**
	 * The root key alone (MIDI note from the {@code smpl} chunk, −1 if there
	 * is none or the file isn't a WAV): walks the chunk headers and skips the
	 * audio, so it costs a few reads, not the file.
	 */
	public static int rootNote(final InputStream source) {
		try {
			final InputStream in = source instanceof BufferedInputStream ? source : new BufferedInputStream(source, 4096);
			final byte[] head = new byte[12];
			if (readUpTo(in, head, 12) < 12 || !tag(head, 0, "RIFF") || !tag(head, 8, "WAVE")) return -1;
			final byte[] ch = new byte[8];
			while (readChunkHeader(in, ch)) {
				final long size = u32(ch, 4);
				if (tag(ch, 0, "smpl")) {
					final byte[] s = new byte[16];
					if (size < 16 || readUpTo(in, s, 16) < 16) return -1;
					final long note = u32(s, 12);
					return note <= 127 ? (int) note : -1;
				}
				if (tag(ch, 0, "data") && (size == 0 || size == 0xFFFFFFFFL)) return -1; // no way past it
				skip(in, size + (size & 1));
			}
		} catch (IOException e) {
			// unreadable: no root
		}
		return -1;
	}

	private static void checkFormat(int format, int channels, int rate, int bits, int blockAlign) throws WavException {
		if (channels < 1) throw new WavException("no channels");
		if (rate < 4000 || rate > 384000) throw new WavException("unusual sample rate " + rate);
		final boolean ok = format == FORMAT_PCM && (bits == 8 || bits == 16 || bits == 24 || bits == 32)
				|| format == FORMAT_FLOAT && (bits == 32 || bits == 64);
		if (!ok) throw new WavException("unsupported format (" + format + ", " + bits + " bit)");
		if (blockAlign != channels * (bits / 8)) throw new WavException("broken format chunk");
	}

	private record DataResult(float[] mono, boolean complete) {}

	/** Up to {@code take} frames, averaged to mono; {@code complete}: all of them were there. */
	private static DataResult readFrames(InputStream in, int format, int channels, int bits, int blockAlign, long take) throws IOException {
		final int bytesPer = bits / 8;
		final int framesPerRead = Math.max(1, (1 << 16) / blockAlign);
		final byte[] buf = new byte[framesPerRead * blockAlign];
		float[] out = new float[(int) Math.min(take, 1 << 20)];
		int n = 0;
		final float inv = 1f / channels;
		while (n < take) {
			final int want = (int) Math.min(framesPerRead, take - n);
			final int got = readUpTo(in, buf, want * blockAlign) / blockAlign;
			if (n + got > out.length) {
				out = java.util.Arrays.copyOf(out, (int) Math.min(take, Math.max((long) out.length * 2, n + got)));
			}
			for (int f = 0; f < got; f++) {
				float sum = 0;
				int p = f * blockAlign;
				for (int c = 0; c < channels; c++, p += bytesPer) {
					sum += sampleAt(buf, p, format, bits);
				}
				out[n + f] = sum * inv;
			}
			n += got;
			if (got < want) {
				return new DataResult(java.util.Arrays.copyOf(out, n), false);
			}
		}
		return new DataResult(n == out.length ? out : java.util.Arrays.copyOf(out, n), true);
	}

	private static float sampleAt(byte[] b, int p, int format, int bits) {
		if (format == FORMAT_FLOAT) {
			if (bits == 32) {
				final float v = Float.intBitsToFloat(s32(b, p));
				return Float.isFinite(v) ? v : 0f;
			}
			final double v = Double.longBitsToDouble((s32(b, p) & 0xFFFFFFFFL) | ((long) s32(b, p + 4) << 32));
			return Double.isFinite(v) ? (float) v : 0f;
		}
		switch (bits) {
		case 8:  return ((b[p] & 0xFF) - 128) / 128f;
		case 16: return (short) ((b[p] & 0xFF) | (b[p + 1] << 8)) / 32768f;
		case 24: return ((b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | (b[p + 2] << 16)) / 8388608f;
		default: return s32(b, p) / 2147483648f;
		}
	}

	private static boolean readChunkHeader(InputStream in, byte[] ch) throws IOException {
		final int n = readUpTo(in, ch, 8);
		return n == 8; // a partial header at the end is trailing junk
	}

	private static int readUpTo(InputStream in, byte[] b, int len) throws IOException {
		int n = 0;
		while (n < len) {
			final int r = in.read(b, n, len - n);
			if (r < 0) break;
			n += r;
		}
		return n;
	}

	private static void readFully(InputStream in, byte[] b, int len) throws IOException {
		if (readUpTo(in, b, len) < len) throw new WavException("file ends early");
	}

	private static void skip(InputStream in, long n) throws IOException {
		while (n > 0) {
			final long s = in.skip(n);
			if (s <= 0) {
				if (in.read() < 0) return; // the end: nothing more to skip
				n--;
			}
			else n -= s;
		}
	}

	private static boolean tag(byte[] b, int p, String t) {
		return b[p] == t.charAt(0) && b[p + 1] == t.charAt(1) && b[p + 2] == t.charAt(2) && b[p + 3] == t.charAt(3);
	}

	private static int u16(byte[] b, int p) { return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8); }
	private static int s32(byte[] b, int p) { return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | (b[p + 3] << 24); }
	private static long u32(byte[] b, int p) { return s32(b, p) & 0xFFFFFFFFL; }
}
