package ae.mover.maplibrary;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the tables of an SQLite file row by row (public file format, sqlite.org/fileformat2.html). Read only, no SQL and no native
 * library: MBTiles and GeoPackage are SQLite files, and nothing in them is ever executed.
 */
final class Sqlite implements Closeable {

    private static final int MAX_VALUE = 64 * 1024 * 1024;

    record Table(String name, String type, long root, String sql, List<String> columns, int rowidColumn) {
        int column(String name) {
            return columns.indexOf(name);
        }
    }

    interface Row {
        void accept(Object[] values) throws IOException;
    }

    private final FileChannel in;
    private final int pageSize;
    private final int usable;
    private final long pages;
    private final Charset charset;
    private long visited;
    final Map<String, Table> tables = new LinkedHashMap<>();

    Sqlite(Path file) throws IOException {
        in = FileChannel.open(file, StandardOpenOption.READ);
        try {
            byte[] h = new byte[100];
            ByteBuffer b = ByteBuffer.wrap(h);
            while (b.hasRemaining() && in.read(b, b.position()) > 0) {
                // the header is read whole
            }
            if (b.hasRemaining() || !new String(h, 0, 15, StandardCharsets.US_ASCII).equals("SQLite format 3")) {
                throw new MapFileException("الملف تالف: ليس قاعدة SQLite كما يجب أن يكون.");
            }
            int size = b.getShort(16) & 0xffff;
            pageSize = size == 1 ? 65_536 : size;
            usable = pageSize - (h[20] & 255);
            if (Integer.bitCount(pageSize) != 1 || pageSize < 512 || usable < 480) {
                throw new MapFileException("الملف تالف.");
            }
            pages = in.size() / pageSize;
            if ((b.getInt(28) & 0xffffffffL) > pages) {
                throw new MapFileException("الملف غير مكتمل: ينقصه جزء من نهايته. انسخه من جديد ثم أعد رفعه.");
            }
            charset = switch (b.getInt(56)) {
                case 2 -> StandardCharsets.UTF_16LE;
                case 3 -> StandardCharsets.UTF_16BE;
                default -> StandardCharsets.UTF_8;
            };
            walk(1, 0, -1, v -> {
                if (v.length >= 5 && v[1] instanceof String name && v[4] instanceof String sql) {
                    boolean table = "table".equals(v[0]);
                    List<String> columns = new ArrayList<>();
                    int rowid = table ? columns(sql, columns) : -1;
                    tables.put(name.toLowerCase(Locale.ROOT), new Table(name, String.valueOf(v[0]), v[3] instanceof Long l ? l : 0, sql, columns, rowid));
                }
            });
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    boolean hasTable(String name) {
        Table t = tables.get(name);
        return t != null && t.type.equals("table");
    }

    void scan(String name, Row row) throws IOException {
        Table t = tables.get(name);
        if (t == null || !t.type.equals("table")) {
            throw new MapFileException("ينقص الملف الجدول «" + name + "».");
        }
        if (t.sql.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").contains("WITHOUT ROWID")) {
            throw new MapFileException("طريقة حفظ الملف غير مدعومة. احفظه من جديد بصيغة PMTiles أو MBTiles عادية.");
        }
        visited = 0;
        walk(t.root, 0, t.rowidColumn, row);
    }

    /** The column names in their order; returns the one that is the row's own number, or -1. */
    private static int columns(String sql, List<String> out) {
        String s = sql.replaceAll("--[^\\n]*", " ").replaceAll("(?s)/\\*.*?\\*/", " ");
        int open = s.indexOf('(');
        if (open < 0) {
            return -1;
        }
        int rowid = -1;
        int depth = 0;
        int from = open + 1;
        char quote = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
            } else if (c == '"' || c == '\'' || c == '`') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' || c == ',' && depth == 1) {
                depth -= c == ')' ? 1 : 0;
                if (depth == 0 || c == ',') {
                    String def = s.substring(from, i).strip();
                    from = i + 1;
                    String upper = def.toUpperCase(Locale.ROOT);
                    if (!def.isEmpty() && !upper.matches("(?s)(PRIMARY\\s+KEY|UNIQUE|CHECK|FOREIGN\\s+KEY|CONSTRAINT)\\b.*")) {
                        char q = def.charAt(0);
                        int end = q == '"' || q == '`' ? def.indexOf(q, 1) : q == '[' ? def.indexOf(']') : -1;
                        String name = end > 0 ? def.substring(1, end) : def.split("\\s+")[0];
                        if (upper.matches("(?s).*\\sINTEGER\\s.*PRIMARY\\s+KEY.*")) {
                            rowid = out.size();
                        }
                        out.add(name.toLowerCase(Locale.ROOT));
                    }
                    if (depth == 0) {
                        break;
                    }
                }
            }
        }
        return rowid;
    }

    private ByteBuffer page(long n) throws IOException {
        if (n < 1 || n > pages) {
            throw new MapFileException("الملف تالف: فيه إحالة إلى صفحة غير موجودة.");
        }
        ByteBuffer b = ByteBuffer.allocate(pageSize);
        while (b.hasRemaining()) {
            if (in.read(b, (n - 1) * pageSize + b.position()) < 0) {
                throw new MapFileException("الملف غير مكتمل.");
            }
        }
        return b.flip();
    }

    private void walk(long n, int depth, int rowidColumn, Row row) throws IOException {
        if (depth > 30 || ++visited > pages + 1) {
            throw new MapFileException("الملف تالف.");
        }
        ByteBuffer p = page(n);
        int h = n == 1 ? 100 : 0;
        int type = p.get(h);
        int cells = p.getShort(h + 3) & 0xffff;
        try {
            if (type == 5) {
                for (int i = 0; i < cells; i++) {
                    walk(p.getInt(p.getShort(h + 12 + 2 * i) & 0xffff) & 0xffffffffL, depth + 1, rowidColumn, row);
                }
                walk(p.getInt(h + 8) & 0xffffffffL, depth + 1, rowidColumn, row);
            } else if (type == 13) {
                for (int i = 0; i < cells; i++) {
                    p.position(p.getShort(h + 8 + 2 * i) & 0xffff);
                    long length = varint(p);
                    long rowid = varint(p);
                    row.accept(record(payload(p, length), rowidColumn, rowid));
                }
            } else {
                throw new MapFileException("الملف تالف: صفحة من نوع غير معروف.");
            }
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new MapFileException("الملف تالف.");
        }
    }

    private byte[] payload(ByteBuffer p, long length) throws IOException {
        if (length < 0 || length > MAX_VALUE) {
            throw new MapFileException("الملف تالف: قيمة أكبر من المسموح.");
        }
        int max = usable - 35;
        int local = (int) length;
        if (length > max) {
            int min = (usable - 12) * 32 / 255 - 23;
            int k = min + (int) ((length - min) % (usable - 4));
            local = k <= max ? k : min;
        }
        byte[] out = new byte[(int) length];
        p.get(out, 0, local);
        int at = local;
        long next = at < length ? p.getInt() & 0xffffffffL : 0;
        while (at < length) {
            ByteBuffer o = page(next);
            next = o.getInt() & 0xffffffffL;
            int take = (int) Math.min(usable - 4, length - at);
            o.get(out, at, take);
            at += take;
        }
        return out;
    }

    private Object[] record(byte[] bytes, int rowidColumn, long rowid) {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        int headerEnd = (int) varint(b);
        List<Long> types = new ArrayList<>();
        while (b.position() < headerEnd) {
            types.add(varint(b));
        }
        Object[] out = new Object[types.size()];
        for (int i = 0; i < out.length; i++) {
            long t = types.get(i);
            if (t >= 12) {
                byte[] v = new byte[(int) ((t - (t % 2 == 0 ? 12 : 13)) / 2)];
                b.get(v);
                out[i] = t % 2 == 0 ? v : new String(v, charset);
            } else if (t == 7) {
                out[i] = b.getDouble();
            } else if (t == 8 || t == 9) {
                out[i] = t - 8;
            } else if (t > 0) {
                int size = t <= 4 ? (int) t : t == 5 ? 6 : 8;
                long v = b.get();
                for (int k = 1; k < size; k++) {
                    v = v << 8 | b.get() & 255;
                }
                out[i] = v;
            }
        }
        if (rowidColumn >= 0 && rowidColumn < out.length && out[rowidColumn] == null) {
            out[rowidColumn] = rowid;
        }
        return out;
    }

    private static long varint(ByteBuffer b) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            byte c = b.get();
            v = v << 7 | c & 127;
            if (c >= 0) {
                return v;
            }
        }
        return v << 8 | b.get() & 255;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
