package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ae.mover.security.DirectoryAuthenticator;
import ae.mover.security.DirectoryProbe;
import ae.mover.security.LdapProperties;

/** ADR-144: the exact reason a directory server's protected connection is refused, and what trusting it takes. No database. */
class DirectoryProbeTest {

    /** A server that only makes the LDAPS handshake with the given certificates. */
    private record Server(SSLServerSocket socket) implements AutoCloseable {

        static Server start(PrivateKey key, X509Certificate... chain) throws Exception {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setKeyEntry("s", key, "x".toCharArray(), chain);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "x".toCharArray());
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            SSLServerSocket s = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            Thread.ofVirtual().start(() -> {
                while (!s.isClosed()) {
                    try {
                        SSLSocket c = (SSLSocket) s.accept();
                        Thread.ofVirtual().start(() -> {
                            try (c) {
                                c.startHandshake();
                                c.getInputStream().read();
                            } catch (Exception ignored) {
                                // the client refused
                            }
                        });
                    } catch (Exception e) {
                        return;
                    }
                }
            });
            return new Server(s);
        }

        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    private static LdapProperties props(Server s, Path caDir, String pem) {
        return new LdapProperties("ldaps://127.0.0.1:" + s.socket().getLocalPort(), false, null, null, "dc=corp,dc=test", null, null, null, null,
                caDir.toString(), null, 3000, 3000, 0, 0, null, null, null, null, null, null, pem, null);
    }

    private static String pem(List<X509Certificate> certs) throws Exception {
        return TlsTestPki.pem(certs.toArray());
    }

    private static TlsTestPki.Issued server(String cn, TlsTestPki.Issued issuer, String ip) throws Exception {
        java.time.Instant now = java.time.Instant.now();
        return TlsTestPki.server(cn, issuer, List.of(cn), ip == null ? List.of() : List.of(ip),
                org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_serverAuth, now.minusSeconds(3600), now.plusSeconds(86400 * 90), null);
    }

    @Test
    @DisplayName("Root trusted but the server omits its intermediate: UNTRUSTED; the server's own certificate is offered and lifts it")
    void missingIntermediate() throws Exception {
        TlsTestPki.Issued root = TlsTestPki.root("Probe Root");
        TlsTestPki.Issued ca = TlsTestPki.intermediate("Probe Issuing CA", root);
        TlsTestPki.Issued dc = server("dc1.corp.test", ca, "127.0.0.1");
        Path dir = Files.createTempDirectory("probe-ca");
        Files.writeString(dir.resolve("root.pem"), TlsTestPki.pem(root.cert()));
        try (Server s = Server.start(dc.keys().getPrivate(), dc.cert())) {
            List<DirectoryProbe.Address> r = DirectoryProbe.run(props(s, dir, null));
            assertThat(r).singleElement().satisfies(a -> {
                assertThat(a.reason()).as(a.message()).isEqualTo("UNTRUSTED");
                assertThat(a.message()).contains("Probe Issuing CA");
            });
            assertThat(DirectoryProbe.offer(r)).containsExactly(dc.cert());
            LdapProperties trusted = props(s, dir, pem(DirectoryProbe.offer(r)));
            assertThat(DirectoryProbe.run(trusted).get(0).ok()).isTrue();
            // the issuing CA alone is enough as well (what the organisation's CA file brings)
            assertThat(DirectoryProbe.run(props(s, dir, TlsTestPki.pem(ca.cert()))).get(0).ok()).isTrue();
        }
        // the same server showing its intermediate needs nothing more
        try (Server s = Server.start(dc.keys().getPrivate(), dc.cert(), ca.cert())) {
            assertThat(DirectoryProbe.run(props(s, dir, null)).get(0).ok()).isTrue();
        }
    }

    @Test
    @DisplayName("Unknown issuer shown by the server: the issuing CA is offered, not the server's own certificate")
    void unknownIssuer() throws Exception {
        TlsTestPki.Issued root = TlsTestPki.root("Other Root");
        TlsTestPki.Issued ca = TlsTestPki.intermediate("Other Issuing CA", root);
        TlsTestPki.Issued dc = server("dc2.corp.test", ca, "127.0.0.1");
        Path empty = Files.createTempDirectory("probe-none");
        try (Server s = Server.start(dc.keys().getPrivate(), dc.cert(), ca.cert())) {
            List<DirectoryProbe.Address> r = DirectoryProbe.run(props(s, empty, TlsTestPki.pem(TlsTestPki.root("Unrelated").cert())));
            assertThat(r.get(0).reason()).isEqualTo("UNTRUSTED");
            assertThat(DirectoryProbe.offer(r)).containsExactly(ca.cert());
            assertThat(DirectoryProbe.run(props(s, empty, pem(DirectoryProbe.offer(r)))).get(0).ok()).isTrue();
        }
    }

    @Test
    @DisplayName("Another name on the certificate, an expired certificate and a closed port are told apart; nothing is offered for them")
    void otherReasons() throws Exception {
        TlsTestPki.Issued root = TlsTestPki.root("Name Root");
        Path dir = Files.createTempDirectory("probe-names");
        Files.writeString(dir.resolve("root.pem"), TlsTestPki.pem(root.cert()));
        TlsTestPki.Issued named = server("dc3.corp.test", root, null);
        try (Server s = Server.start(named.keys().getPrivate(), named.cert())) {
            List<DirectoryProbe.Address> r = DirectoryProbe.run(props(s, dir, null));
            assertThat(r.get(0).reason()).isEqualTo("NAME_MISMATCH");
            assertThat(r.get(0).message()).contains("dc3.corp.test").contains("127.0.0.1");
            assertThat(DirectoryProbe.offer(r)).isEmpty();
            // the ordinary connection says the same reason to whoever administers
            assertThat(new DirectoryAuthenticator(props(s, dir, null)).test(props(s, dir, null), null, null).ok()).isFalse();
        }
        java.time.Instant now = java.time.Instant.now();
        TlsTestPki.Issued old = TlsTestPki.server("dc4.corp.test", root, List.of("dc4.corp.test"), List.of("127.0.0.1"),
                org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_serverAuth, now.minusSeconds(86400 * 30), now.minusSeconds(86400), null);
        try (Server s = Server.start(old.keys().getPrivate(), old.cert())) {
            List<DirectoryProbe.Address> r = DirectoryProbe.run(props(s, dir, null));
            assertThat(r.get(0).reason()).isEqualTo("EXPIRED");
            assertThat(DirectoryProbe.offer(r)).isEmpty();
            Server closed = new Server(s.socket());
            closed.close();
            assertThat(DirectoryProbe.run(props(closed, dir, null)).get(0).reason()).isEqualTo("UNREACHABLE");
        }
    }
}
