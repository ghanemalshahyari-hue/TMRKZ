import java.nio.file.Path;
import java.util.List;

/**
 * An update never touches a certificate or a key, wherever the installation keeps it (ADR-145). Compiled with
 * ops/update/UpdateWorker.java in the same (unnamed) package; run by certificates-kept.sh with TMRKZ_INSTALL_DIR set.
 */
public class CertificatesKeptTest {
    public static void main(String[] a) throws Exception {
        List<UpdateWorker.Rule> rules = UpdateWorker.rules();
        int bad = 0;
        for (String p : List.of("ops/keycloak/truststores/organisation-ca.pem", "ops/keycloak/truststores/ca.crt", "ops/tls/private/server.crt",
                "ops/tls/private/server.key", "ops/tls/server.p7b", "certs/ca.pem", "ops/anything/new/issuer.cer", "ca.der", "backend/x/store.p12")) {
            String c = UpdateWorker.classify(p, rules);
            boolean ok = "protected".equals(c);
            System.out.println((ok ? "  ok    " : "  FAIL  ") + p + " -> " + c);
            bad += ok ? 0 : 1;
        }
        for (String p : List.of("ops/keycloak/truststores/README.md", "ops/tls/keep-certificates.sh", "backend/src/main/java/ae/mover/security/CertificateService.java")) {
            String c = UpdateWorker.classify(p, rules);
            System.out.println(("app".equals(c) ? "  ok    " : "  FAIL  ") + p + " -> " + c);
            bad += "app".equals(c) ? 0 : 1;
        }
        System.exit(bad == 0 ? 0 : 1);
    }
}
