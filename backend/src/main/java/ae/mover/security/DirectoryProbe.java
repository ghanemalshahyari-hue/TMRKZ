package ae.mover.security;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Why the protected connection to the enterprise directory fails, said exactly (ADR-144). A directory's name often stands for
 * several domain controllers, each with its own certificate, so one may be refused while another is accepted: every address the
 * name resolves to is tried. Two handshakes are made with each: one that only records the certificates the server shows and
 * always stops there, then the real one with the trust and the host-name check in force. No credential is ever sent, and the
 * outcome changes no check: a refused server stays refused until someone trusts its issuer.
 */
public final class DirectoryProbe {

    /** OK, UNREACHABLE, NO_TLS, EXPIRED, UNTRUSTED, NAME_MISMATCH or OTHER. */
    public record Address(String address, String reason, String message, List<X509Certificate> chain, boolean nameMatches) {

        public boolean ok() {
            return "OK".equals(reason);
        }
    }

    private static final int MAX_ADDRESSES = 8;
    /** The LDAP extended request 1.3.6.1.4.1.1466.20037 (StartTLS), message 1. */
    private static final byte[] START_TLS = startTls();

    private DirectoryProbe() {
    }

    public static List<Address> run(LdapProperties p) {
        URI u = URI.create(p.url().trim());
        boolean ldaps = "ldaps".equalsIgnoreCase(u.getScheme());
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : ldaps ? 636 : 389;
        InetAddress[] all;
        try {
            all = InetAddress.getAllByName(host);
        } catch (IOException e) {
            return List.of(new Address(host, "UNREACHABLE", "لا يُعرف عنوان لاسم الخادم " + host + " (خدمة الأسماء DNS).", List.of(), false));
        }
        return each(all, new Target(host, port, ldaps, ldaps ? "LDAPS" : "StartTLS", Path.of(p.caDir()), p.caCertificatesPem(), false,
                Math.min(p.connectTimeoutMs(), 8000)));
    }

    /** The same for an https server (the model server, ADR-174), trusted by the runtime's authorities or by the ones given. */
    static List<Address> https(String host, int port, Path caDir, String pem, int timeout) {
        InetAddress[] all;
        try {
            all = InetAddress.getAllByName(host);
        } catch (IOException e) {
            return List.of(new Address(host, "UNREACHABLE", "لا يُعرف عنوان لاسم الخادم " + host + " (خدمة الأسماء DNS).", List.of(), false));
        }
        return each(all, new Target(host, port, true, "HTTPS", caDir, pem, true, timeout));
    }

    private record Target(String host, int port, boolean tlsAtOnce, String mode, Path caDir, String pem, boolean defaults, int timeout) {
    }

    private static List<Address> each(InetAddress[] all, Target t) {
        List<Address> out = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Address>> futures = new ArrayList<>();
            for (InetAddress a : Arrays.copyOf(all, Math.min(all.length, MAX_ADDRESSES))) {
                futures.add(pool.submit(() -> one(t, a)));
            }
            for (Future<Address> f : futures) {
                out.add(f.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
        return out;
    }

    private static Address one(Target t, InetAddress address) {
        String host = t.host();
        int port = t.port();
        int timeout = t.timeout();
        boolean ldaps = t.tlsAtOnce();
        String at = address.getHostAddress();
        Recorder recorder = new Recorder();
        try {
            SSLContext record = SSLContext.getInstance("TLS");
            record.init(null, new TrustManager[]{recorder}, null);
            handshake(record, address, host, port, ldaps, timeout);
        } catch (Unreachable e) {
            return new Address(at, "UNREACHABLE", "لا يرد الخادم على المنفذ " + port + " (العنوان، المنفذ أو الجدار الناري).", List.of(), false);
        } catch (IOException | GeneralSecurityException e) {
            if (recorder.chain.isEmpty()) {
                return new Address(at, "NO_TLS", "يرد الخادم لكنه لا يبدأ اتصالاً مؤمَّناً على المنفذ " + port + " بوضع "
                        + t.mode() + ": " + said(e), List.of(), false);
            }
        }
        List<X509Certificate> chain = recorder.chain;
        if (chain.isEmpty()) {
            return new Address(at, "NO_TLS", "لم يعرض الخادم شهادة.", List.of(), false);
        }
        X509Certificate leaf = chain.get(0);
        boolean name = names(leaf, host);
        X509TrustManager trust;
        SSLContext real;
        try {
            if (t.defaults()) {
                real = Trust.withDefaults(t.caDir(), t.pem());
                trust = Trust.managerWithDefaults(t.caDir(), t.pem());
            } else {
                real = Trust.only(t.caDir(), t.pem());
                TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(Trust.store(t.caDir(), t.pem()));
                trust = (X509TrustManager) tmf.getTrustManagers()[0];
            }
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            return new Address(at, "OTHER", "تعذرت قراءة شهادات الثقة على الخادم: " + said(e), chain, name);
        }
        try {
            handshake(real, address, host, port, ldaps, timeout);
            return new Address(at, "OK", "الاتصال المؤمَّن ناجح: الشهادة موثوقة واسم الخادم مطابق.", chain, name);
        } catch (IOException | RuntimeException e) {
            Instant now = Instant.now();
            for (X509Certificate c : chain) {
                String health = CertificateInspector.health(c, now);
                if ("EXPIRED".equals(health) || "NOT_YET_VALID".equals(health)) {
                    return new Address(at, "EXPIRED", "الشهادة " + cn(c) + ("EXPIRED".equals(health) ? " منتهية الصلاحية" : " لم تبدأ صلاحيتها بعد")
                            + "؛ يجددها المسؤول عن الخادم.", chain, name);
                }
            }
            if (!trusted(trust, chain)) {
                return new Address(at, "UNTRUSTED", "شهادة الخادم " + cn(leaf) + " أصدرتها جهة ليست في قائمة الثقة: "
                        + CertificateInspector.cn(leaf.getIssuerX500Principal().getName()) + "."
                        + (name ? "" : " " + mismatch(leaf, host)), chain, name);
            }
            if (!name) {
                return new Address(at, "NAME_MISMATCH", mismatch(leaf, host), chain, false);
            }
            return new Address(at, "OTHER", "رُفض الاتصال المؤمَّن: " + said(e), chain, true);
        }
    }

    /**
     * What would have to be trusted for the refused addresses: for each, the authority that signed the server's certificate when
     * the server shows it, else (the server shows only its own certificate) that certificate alone.
     */
    public static List<X509Certificate> offer(List<Address> addresses) {
        LinkedHashSet<X509Certificate> out = new LinkedHashSet<>();
        for (Address a : addresses) {
            if ("UNTRUSTED".equals(a.reason())) {
                List<X509Certificate> path = CertificateInspector.chainOf(a.chain().get(0), a.chain());
                out.add(path.size() > 1 ? path.get(1) : path.get(0));
            }
        }
        return List.copyOf(out);
    }

    static Map<String, Object> view(Address a, Instant now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("address", a.address());
        m.put("ok", a.ok());
        m.put("reason", a.reason());
        m.put("message", a.message());
        m.put("chain", a.chain().stream().map(c -> CertificateInspector.describe(c, now)).toList());
        return m;
    }

    private static String mismatch(X509Certificate leaf, String host) {
        List<String> names = new ArrayList<>(CertificateInspector.names(leaf, 2));
        names.addAll(CertificateInspector.names(leaf, 7));
        return "اسم الخادم في الإعدادات " + host + " ليس من أسماء الشهادة ("
                + (names.isEmpty() ? cn(leaf) : String.join("، ", names)) + "): اكتب في الإعدادات أحد هذه الأسماء.";
    }

    /** As JSSE's own check for LDAP: the alternative names, or the common name when the certificate has none. */
    private static boolean names(X509Certificate leaf, String host) {
        return CertificateInspector.hostMatches(leaf, host)
                || CertificateInspector.names(leaf, 2).isEmpty() && cn(leaf).equalsIgnoreCase(host);
    }

    private static boolean trusted(X509TrustManager trust, List<X509Certificate> chain) {
        try {
            trust.checkServerTrusted(chain.toArray(new X509Certificate[0]), "UNKNOWN");
            return true;
        } catch (CertificateException | RuntimeException e) {
            return false; // an empty trust folder is a runtime error of the validator, not a certificate one
        }
    }

    private static String cn(X509Certificate c) {
        return CertificateInspector.cn(c.getSubjectX500Principal().getName());
    }

    private static String said(Exception e) {
        return String.valueOf(e.getMessage()).replaceAll("[\\r\\n]+", " ");
    }

    // ---- one handshake with one address -----------------------------------------------------------------------------

    private static void handshake(SSLContext ssl, InetAddress address, String host, int port, boolean ldaps, int timeout) throws IOException {
        try (Socket plain = new Socket()) {
            try {
                plain.connect(new InetSocketAddress(address, port), timeout);
            } catch (IOException e) {
                throw new Unreachable(e);
            }
            plain.setSoTimeout(timeout);
            if (!ldaps) {
                negotiate(plain);
            }
            // the factory of the real connections: the certificate must name the host that was dialled
            try (SSLSocket s = (SSLSocket) new DirectoryAuthenticator.TrustedSocketFactory(ssl).createSocket(plain, host, port, true)) {
                s.startHandshake();
            }
        }
    }

    private static void negotiate(Socket s) throws IOException {
        s.getOutputStream().write(START_TLS);
        s.getOutputStream().flush();
        DataInputStream in = new DataInputStream(s.getInputStream());
        if (in.readUnsignedByte() != 0x30) {
            throw new IOException("not an LDAP answer");
        }
        int length = length(in);
        if (length < 8 || length > 65536) {
            throw new IOException("unexpected LDAP answer");
        }
        byte[] body = new byte[length];
        in.readFully(body); // exactly the answer: what follows belongs to the TLS handshake
        DataInputStream b = new DataInputStream(new java.io.ByteArrayInputStream(body));
        b.readUnsignedByte();
        b.skipNBytes(length(b)); // the message number
        if (b.readUnsignedByte() != 0x78) {
            throw new IOException("StartTLS not answered");
        }
        length(b);
        b.readUnsignedByte();
        b.readUnsignedByte();
        int code = b.readUnsignedByte();
        if (code != 0) {
            throw new IOException("StartTLS refused (LDAP " + code + ")");
        }
    }

    /** A BER length; Active Directory writes the long form even for short values. */
    private static int length(DataInputStream in) throws IOException {
        int n = in.readUnsignedByte();
        if (n < 0x80) {
            return n;
        }
        int bytes = n & 0x7f;
        if (bytes == 0 || bytes > 4) {
            throw new IOException("unexpected LDAP length");
        }
        int v = 0;
        for (int i = 0; i < bytes; i++) {
            v = v << 8 | in.readUnsignedByte();
        }
        if (v < 0) {
            throw new IOException("unexpected LDAP length");
        }
        return v;
    }

    private static byte[] startTls() {
        byte[] oid = "1.3.6.1.4.1.1466.20037".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] out = new byte[9 + oid.length];
        byte[] head = {0x30, (byte) (oid.length + 7), 0x02, 0x01, 0x01, 0x77, (byte) (oid.length + 2), (byte) 0x80, (byte) oid.length};
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(oid, 0, out, head.length, oid.length);
        return out;
    }

    private static final class Unreachable extends IOException {
        Unreachable(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /** Records what the server shows and refuses it, so this handshake never becomes a usable connection. */
    private static final class Recorder implements X509TrustManager {
        private volatile List<X509Certificate> chain = List.of();

        @Override
        public void checkClientTrusted(X509Certificate[] c, String authType) throws CertificateException {
            throw new CertificateException("not a client");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] c, String authType) throws CertificateException {
            chain = List.of(c);
            throw new CertificateException("recorded only");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /** The same reason, from the exception of an ordinary connection, for the log and for whoever administers. */
    static String reason(Throwable e) {
        for (Throwable t = e; t != null; t = t instanceof javax.naming.NamingException n && n.getRootCause() != null ? n.getRootCause() : t.getCause()) {
            String m = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
            if (t instanceof java.security.cert.CertificateExpiredException || m.contains("notafter") || m.contains("expired")) {
                return "شهادة خادم الدليل منتهية الصلاحية";
            }
            if (m.contains("certification path") || m.contains("trustanchors")) {
                return "شهادة خادم الدليل صادرة من جهة ليست في قائمة الثقة";
            }
            if (m.contains("subject alternative") || m.contains("no name matching") || m.contains("doesn't match")) {
                return "اسم خادم الدليل في الإعدادات ليس من أسماء شهادته";
            }
        }
        return "الشهادة أو اسم الخادم";
    }
}
