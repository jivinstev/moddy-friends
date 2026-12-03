package moddyfriends;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A minimal, read-only reader for one table of an SQLite 3 database file, enough to list the Modrinth App's profiles
 * (its app.db) with no SQLite library: the JDK has none, and this installer ships no third-party code.
 *
 * <p>It reads the file format directly (https://www.sqlite.org/fileformat2.html): the header, sqlite_master, the table's
 * b-tree (interior and leaf pages, overflow chains) and its records, with the columns named by the table's CREATE
 * statement. Committed pages still in the write-ahead log ({@code app.db-wal}, which the app keeps while it runs) are
 * read too, checksums checked, so a profile made a minute ago is found. It never writes, never takes a lock, and stops
 * at anything off the format (a page loop, a size past the file) with an IOException.
 */
public final class Sqlite {
    private static final long MAX_FILE = 512L << 20;

    private final byte[] db;
    private final int pageSize, usable;
    private final int pageCount;
    private final Charset text;
    private final Map<Integer, byte[]> wal;

    private Sqlite(byte[] db, byte[] walFile) throws IOException {
        this.db = db;
        if (db.length < 100 || !new String(db, 0, 16, StandardCharsets.ISO_8859_1).equals("SQLite format 3\0"))
            throw new IOException("not an SQLite 3 database");
        int ps = u16(db, 16);
        pageSize = ps == 1 ? 65536 : ps;
        if (pageSize < 512 || Integer.bitCount(pageSize) != 1) throw new IOException("bad page size");
        usable = pageSize - (db[20] & 0xff);
        int enc = (int) u32(db, 56);
        text = enc == 2 ? StandardCharsets.UTF_16LE : enc == 3 ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_8;
        Map<Integer, byte[]> w = new HashMap<>();
        int walPages = readWal(walFile, w);
        wal = w;
        int fromHeader = (int) u32(db, 28);
        int fromFile = db.length / pageSize;
        pageCount = walPages > 0 ? walPages : (fromHeader > 0 && fromHeader <= fromFile ? fromHeader : fromFile);
    }

    /** Every row of {@code table} in {@code dbFile}, as column name -> value (Long, Double, String, byte[] or null). */
    public static List<Map<String, Object>> rows(Path dbFile, String table) throws IOException {
        if (Files.size(dbFile) > MAX_FILE) throw new IOException("database too big");
        byte[] db = Files.readAllBytes(dbFile);
        Path walPath = dbFile.resolveSibling(dbFile.getFileName() + "-wal");
        byte[] wal = Files.isRegularFile(walPath) && Files.size(walPath) <= MAX_FILE ? Files.readAllBytes(walPath) : null;
        return new Sqlite(db, wal).table(table);
    }

    // ── the write-ahead log ───────────────────────────────────────────────────────────────────────────────────────

    /** The pages of every committed transaction in the WAL into {@code out}. -> the database size it commits, or 0. */
    private int readWal(byte[] w, Map<Integer, byte[]> out) {
        if (w == null || w.length < 32) return 0;
        long magic = u32(w, 0);
        if (magic != 0x377f0682L && magic != 0x377f0683L) return 0;
        boolean big = magic == 0x377f0683L;
        if ((int) u32(w, 8) != pageSize) return 0;
        long salt1 = u32(w, 16), salt2 = u32(w, 20);
        long[] sum = checksum(w, 0, 24, 0, 0, big);
        if (sum[0] != u32(w, 24) || sum[1] != u32(w, 28)) return 0;
        Map<Integer, byte[]> pending = new HashMap<>();
        int committedSize = 0;
        for (int off = 32; off + 24 + pageSize <= w.length; off += 24 + pageSize) {
            if (u32(w, off + 8) != salt1 || u32(w, off + 12) != salt2) break;
            sum = checksum(w, off, 8, sum[0], sum[1], big);
            sum = checksum(w, off + 24, pageSize, sum[0], sum[1], big);
            if (sum[0] != u32(w, off + 16) || sum[1] != u32(w, off + 20)) break;
            int pg = (int) u32(w, off);
            byte[] page = new byte[pageSize];
            System.arraycopy(w, off + 24, page, 0, pageSize);
            pending.put(pg, page);
            int size = (int) u32(w, off + 4);
            if (size > 0) {                       // a commit frame: everything up to here is in the database
                out.putAll(pending);
                pending.clear();
                committedSize = size;
            }
        }
        return committedSize;
    }

    private static long[] checksum(byte[] b, int off, int len, long s0, long s1, boolean big) {
        ByteBuffer bb = ByteBuffer.wrap(b, off, len).order(big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        for (int k = 0; k < len; k += 8) {
            long x0 = bb.getInt(off + k) & 0xffffffffL, x1 = bb.getInt(off + k + 4) & 0xffffffffL;
            s0 = (s0 + x0 + s1) & 0xffffffffL;
            s1 = (s1 + x1 + s0) & 0xffffffffL;
        }
        return new long[]{s0, s1};
    }

    // ── pages, b-trees, records ───────────────────────────────────────────────────────────────────────────────────

    private byte[] page(int n) throws IOException {
        if (n < 1 || n > pageCount) throw new IOException("page " + n + " is past the database");
        byte[] w = wal.get(n);
        if (w != null) return w;
        long off = (long) (n - 1) * pageSize;
        if (off + pageSize > db.length) throw new IOException("page " + n + " is past the file");
        byte[] p = new byte[pageSize];
        System.arraycopy(db, (int) off, p, 0, pageSize);
        return p;
    }

    /** Every (rowid, record) of the table b-tree rooted at {@code root}, in rowid order. */
    private void walk(int root, List<Object[]> out, Set<Integer> seen) throws IOException {
        if (!seen.add(root)) throw new IOException("page " + root + " is reached twice");
        byte[] p = page(root);
        int h = root == 1 ? 100 : 0;
        int type = p[h] & 0xff;
        int cells = u16(p, h + 3);
        if (type == 5) {
            for (int c = 0; c < cells; c++) walk((int) u32(p, u16(p, h + 12 + 2 * c)), out, seen);
            walk((int) u32(p, h + 8), out, seen);
        } else if (type == 13) {
            for (int c = 0; c < cells; c++) {
                int at = u16(p, h + 8 + 2 * c);
                long[] v = varint(p, at);
                long payload = v[0];
                at += (int) v[1];
                long[] r = varint(p, at);
                at += (int) r[1];
                out.add(new Object[]{r[0], payload(p, at, payload, seen)});
            }
        } else throw new IOException("page " + root + " is not a table b-tree page (type " + type + ")");
    }

    private byte[] payload(byte[] p, int at, long size, Set<Integer> seen) throws IOException {
        if (size < 0 || size > MAX_FILE) throw new IOException("a record is too big");
        int x = usable - 35;
        int local;
        if (size <= x) local = (int) size;
        else {
            int m = ((usable - 12) * 32 / 255) - 23;
            int k = (int) (m + ((size - m) % (usable - 4)));
            local = k <= x ? k : m;
        }
        byte[] out = new byte[(int) size];
        if (at + local > p.length) throw new IOException("a cell runs past its page");
        System.arraycopy(p, at, out, 0, local);
        int done = local;
        int next = local < size ? (int) u32(p, at + local) : 0;
        while (done < size) {
            if (next == 0 || !seen.add(-next)) throw new IOException("a broken overflow chain");
            byte[] o = page(next);
            int n = (int) Math.min(usable - 4, size - done);
            System.arraycopy(o, 4, out, done, n);
            done += n;
            next = (int) u32(o, 0);
        }
        return out;
    }

    private List<Object> record(byte[] r) throws IOException {
        long[] hv = varint(r, 0);
        int hdr = (int) hv[0], at = (int) hv[1];
        if (hdr > r.length) throw new IOException("a record header runs past the record");
        List<Long> types = new ArrayList<>();
        while (at < hdr) {
            long[] t = varint(r, at);
            types.add(t[0]);
            at += (int) t[1];
        }
        List<Object> vals = new ArrayList<>();
        int body = hdr;
        for (long t : types) {
            int len;
            Object v;
            if (t == 0) { len = 0; v = null; }
            else if (t >= 1 && t <= 6) {
                len = t <= 4 ? (int) t : t == 5 ? 6 : 8;
                if (body + len > r.length) throw new IOException("a record runs short");
                long n = r[body];                          // sign-extended first byte
                for (int k = 1; k < len; k++) n = (n << 8) | (r[body + k] & 0xff);
                v = n;
            } else if (t == 7) {
                len = 8;
                if (body + len > r.length) throw new IOException("a record runs short");
                v = ByteBuffer.wrap(r, body, 8).getDouble();
            } else if (t == 8 || t == 9) { len = 0; v = t == 8 ? 0L : 1L; }
            else if (t >= 12) {
                len = (int) ((t - (t % 2 == 0 ? 12 : 13)) / 2);
                if (body + len > r.length) throw new IOException("a record runs short");
                byte[] b = new byte[len];
                System.arraycopy(r, body, b, 0, len);
                v = t % 2 == 0 ? b : new String(b, text);
            } else throw new IOException("a reserved serial type");
            body += len;
            vals.add(v);
        }
        return vals;
    }

    private List<Map<String, Object>> table(String name) throws IOException {
        List<Object[]> master = new ArrayList<>();
        walk(1, master, new HashSet<>());
        for (Object[] row : master) {
            List<Object> m = record((byte[]) row[1]);
            if (m.size() >= 5 && "table".equals(m.get(0)) && name.equalsIgnoreCase(String.valueOf(m.get(1)))
                    && m.get(3) instanceof Long && m.get(4) instanceof String) {
                String sql = (String) m.get(4);
                if (sql.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").contains("WITHOUT ROWID"))
                    throw new IOException("table " + name + " is a WITHOUT ROWID table");
                List<String[]> cols = columns(sql);
                List<Object[]> rows = new ArrayList<>();
                walk((int) (long) (Long) m.get(3), rows, new HashSet<>());
                List<Map<String, Object>> out = new ArrayList<>();
                for (Object[] r : rows) {
                    List<Object> vals = record((byte[]) r[1]);
                    Map<String, Object> d = new LinkedHashMap<>();
                    for (int c = 0; c < cols.size(); c++) {
                        Object v = c < vals.size() ? vals.get(c) : null;
                        if (cols.get(c)[1] != null && v == null) v = r[0];       // INTEGER PRIMARY KEY: the rowid
                        d.put(cols.get(c)[0], v);
                    }
                    out.add(d);
                }
                return out;
            }
        }
        throw new IOException("no table " + name);
    }

    /** The column names in a CREATE TABLE statement; [1] is non-null for an INTEGER PRIMARY KEY (the rowid). */
    static List<String[]> columns(String sql) throws IOException {
        String s = stripComments(sql);
        int open = s.indexOf('('), close = s.lastIndexOf(')');
        if (open < 0 || close < open) throw new IOException("no column list");
        List<String> defs = new ArrayList<>();
        int depth = 0, start = open + 1;
        char quote = 0;
        for (int k = open + 1; k < close; k++) {
            char c = s.charAt(k);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"' || c == '`') quote = c;
            else if (c == '[') quote = ']';
            else if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                defs.add(s.substring(start, k).trim());
                start = k + 1;
            }
        }
        defs.add(s.substring(start, close).trim());
        List<String[]> out = new ArrayList<>();
        for (String d : defs) {
            String up = d.toUpperCase(Locale.ROOT);
            if (d.isEmpty() || up.matches("(CONSTRAINT|PRIMARY|UNIQUE|CHECK|FOREIGN)\\b.*")) continue;
            String name, rest;
            char c0 = d.charAt(0);
            if (c0 == '"' || c0 == '`' || c0 == '[' || c0 == '\'') {
                char end = c0 == '[' ? ']' : c0;
                int e = d.indexOf(end, 1);
                if (e < 0) throw new IOException("an unterminated column name");
                name = d.substring(1, e);
                rest = d.substring(e + 1);
            } else {
                String[] parts = d.split("\\s+", 2);
                name = parts[0];
                rest = parts.length > 1 ? parts[1] : "";
            }
            String r = rest.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
            boolean rowid = r.startsWith("INTEGER") && r.contains("PRIMARY KEY") && !r.contains("PRIMARY KEY DESC");
            out.add(new String[]{name, rowid ? "rowid" : null});
        }
        return out;
    }

    private static String stripComments(String s) {
        StringBuilder b = new StringBuilder();
        char quote = 0;
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (quote != 0) {
                b.append(c);
                if (c == quote) quote = 0;
            } else if (c == '-' && k + 1 < s.length() && s.charAt(k + 1) == '-') {
                while (k < s.length() && s.charAt(k) != '\n') k++;
                b.append(' ');
            } else if (c == '/' && k + 1 < s.length() && s.charAt(k + 1) == '*') {
                int e = s.indexOf("*/", k + 2);
                k = e < 0 ? s.length() : e + 1;
                b.append(' ');
            } else {
                if (c == '\'' || c == '"' || c == '`') quote = c;
                else if (c == '[') quote = ']';
                b.append(c);
            }
        }
        return b.toString();
    }

    private static long[] varint(byte[] b, int at) throws IOException {
        long v = 0;
        for (int k = 0; k < 9; k++) {
            if (at + k >= b.length) throw new IOException("a varint runs past its page");
            int x = b[at + k] & 0xff;
            if (k == 8) return new long[]{(v << 8) | x, 9};
            v = (v << 7) | (x & 0x7f);
            if ((x & 0x80) == 0) return new long[]{v, k + 1};
        }
        throw new IOException("unreachable");
    }

    private static int u16(byte[] b, int at) throws IOException {
        if (at + 2 > b.length || at < 0) throw new IOException("a read past the page");
        return ((b[at] & 0xff) << 8) | (b[at + 1] & 0xff);
    }

    private static long u32(byte[] b, int at) {
        if (at + 4 > b.length || at < 0) return 0;
        return ((long) (b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16) | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }
}
