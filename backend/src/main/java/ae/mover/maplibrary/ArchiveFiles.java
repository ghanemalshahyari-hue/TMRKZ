package ae.mover.maplibrary;

import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Goes through a ZIP or TAR file entry by entry. An entry's name is only a label: nothing is ever written under it, so a name such as
 * «../../x» reaches no folder. The total unpacked size is limited, and links and special files are passed over.
 */
final class ArchiveFiles {

    static final int MAX_ENTRIES = 3_000_000;

    interface Visitor {
        void accept(String path, InputStream in) throws IOException;
    }

    private ArchiveFiles() {
    }

    static boolean is(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        return p.endsWith(".zip") || p.endsWith(".tar") || p.endsWith(".tar.gz") || p.endsWith(".tgz");
    }

    static void walk(String name, Path file, long most, Visitor visitor) throws IOException {
        long[] left = {most, MAX_ENTRIES};
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            zip(file, left, visitor);
        } else {
            tar(name, file, left, visitor);
        }
    }

    private static void entry(long[] left) {
        if (--left[1] < 0) {
            throw new MapFileException("في الملف المضغوط عدد من الملفات أكبر من المسموح.");
        }
    }

    private static InputStream limited(InputStream in, long[] left) {
        return new FilterInputStream(in) {
            private void took(long n) {
                if (n > 0 && (left[0] -= n) < 0) {
                    throw new MapFileException("محتوى الملف المضغوط أكبر من المسموح بعد فكّه.");
                }
            }

            @Override
            public int read() throws IOException {
                int b = super.read();
                took(b < 0 ? 0 : 1);
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                took(n);
                return n;
            }

            @Override
            public long skip(long n) throws IOException {
                long s = super.skip(n);
                took(s);
                return s;
            }

            @Override
            public void close() {
                // the walk closes the archive itself
            }
        };
    }

    private static void zip(Path file, long[] left, Visitor visitor) throws IOException {
        try (ZipFile z = open(file)) {
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements();) {
                ZipEntry n = e.nextElement();
                entry(left);
                if (n.isDirectory()) {
                    continue;
                }
                try (InputStream in = z.getInputStream(n)) {
                    visitor.accept(clean(n.getName()), limited(in, left));
                }
            }
        } catch (ZipException e) {
            throw new MapFileException(String.valueOf(e.getMessage()).contains("encrypted") ? "الملف المضغوط محمي بكلمة مرور. ارفعه بلا كلمة مرور."
                    : "الملف المضغوط تالف أو غير مكتمل.");
        }
    }

    private static ZipFile open(Path file) throws IOException {
        try {
            return new ZipFile(file.toFile(), StandardCharsets.UTF_8);
        } catch (ZipException e) {
            // names written by an older program in Arabic Windows
            return new ZipFile(file.toFile(), Charset.forName("windows-1256"));
        }
    }

    private static String clean(String name) {
        String n = name.replace('\\', '/').replaceAll("\\p{Cntrl}", "");
        return n.length() > 400 ? n.substring(n.length() - 400) : n;
    }

    private static void tar(String name, Path file, long[] left, Visitor visitor) throws IOException {
        boolean packed = !name.toLowerCase(Locale.ROOT).endsWith(".tar");
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(file), 1 << 16); InputStream in = packed ? new BufferedInputStream(new GZIPInputStream(raw), 1 << 16) : raw) {
            byte[] h = new byte[512];
            String longName = null;
            while (in.readNBytes(h, 0, 512) == 512 && h[0] != 0) {
                entry(left);
                long size = size(h);
                char type = (char) h[156];
                if (type == 'L' || type == 'x') {
                    if (size > 1 << 20) {
                        throw new MapFileException("ملف TAR تالف.");
                    }
                    String s = new String(in.readNBytes((int) size), StandardCharsets.UTF_8);
                    if (type == 'L') {
                        longName = s.replace("\0", "");
                    } else {
                        for (String line : s.split("\n")) {
                            int at = line.indexOf(" path=");
                            longName = at > 0 ? line.substring(at + 6) : longName;
                        }
                    }
                } else {
                    String prefix = new String(h, 257, 5, StandardCharsets.US_ASCII).equals("ustar") && h[262] == 0 ? text(h, 345, 155) : "";
                    String path = longName != null ? longName : (prefix.isEmpty() ? "" : prefix + "/") + text(h, 0, 100);
                    longName = null;
                    long[] rest = {size};
                    InputStream one = new FilterInputStream(in) {
                        @Override
                        public int read() throws IOException {
                            byte[] b = new byte[1];
                            return read(b, 0, 1) < 1 ? -1 : b[0] & 255;
                        }

                        @Override
                        public int read(byte[] b, int off, int len) throws IOException {
                            if (rest[0] <= 0) {
                                return -1;
                            }
                            int n = in.read(b, off, (int) Math.min(len, rest[0]));
                            if (n < 0) {
                                throw new MapFileException("ملف TAR غير مكتمل.");
                            }
                            rest[0] -= n;
                            return n;
                        }
                    };
                    if (type == '0' || type == 0) {
                        visitor.accept(clean(path), limited(one, left));
                    }
                    one.transferTo(java.io.OutputStream.nullOutputStream());
                }
                in.skipNBytes((512 - size % 512) % 512);
            }
        } catch (java.util.zip.ZipException | java.io.EOFException e) {
            throw new MapFileException("ملف TAR تالف أو غير مكتمل.");
        }
    }

    private static long size(byte[] h) {
        long v = 0;
        if ((h[124] & 128) != 0) {
            for (int i = 128; i < 136; i++) {
                v = v << 8 | h[i] & 255;
            }
        } else {
            for (int i = 124; i < 136; i++) {
                if (h[i] >= '0' && h[i] <= '7') {
                    v = v * 8 + h[i] - '0';
                }
            }
        }
        if (v < 0) {
            throw new MapFileException("ملف TAR تالف.");
        }
        return v;
    }

    private static String text(byte[] b, int at, int length) {
        int end = at;
        while (end < at + length && b[end] != 0) {
            end++;
        }
        return new String(b, at, end - at, StandardCharsets.UTF_8);
    }
}
