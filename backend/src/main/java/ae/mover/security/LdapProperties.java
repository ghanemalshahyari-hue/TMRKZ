package ae.mover.security;

import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * The enterprise directory for manual sign-in (username and password checked by an LDAP bind, as in TNQL). A connection is
 * always protected: {@code ldaps://} or StartTLS, trusting only the CA certificates in {@code caDir}, with host-name
 * verification; there is no setting that turns validation off.
 *
 * <p>Two ways to verify the password (ADR-070): with {@code directBindPattern} (exactly one {@code {username}} marker, e.g.
 * {@code {username}@corp.example} or {@code uid={username},ou=people,dc=example}) the person binds as themselves, as TNQL/Duty do,
 * and the same authenticated connection then finds their one entry under {@code usersDn}; without it, a read-only service account
 * ({@code bindDn}) finds exactly one entry and the person's own bind follows (ADR-016).
 *
 * <p>No service account is ever required (ADR-100, owner 24 Nov 2026: «anyone who has LDAP credentials»). {@code domain}
 * ({@code LDAP_DOMAIN}, MOVER's name) gives the pattern {@code {username}@domain}; with neither a pattern, a domain nor a complete
 * service account, the domain is the {@code DC=} parts of {@code usersDn} ({@code OU=Staff,DC=corp,DC=example} →
 * {@code corp.example}), which is how Active Directory accepts {@code sAMAccountName@dnsDomain}. A wrong guess is only a refused
 * bind: the directory still checks every password.
 *
 * <p>{@code caCertificatesPem} (ADR-092): the CA certificates pasted in «إعدادات التكامل», trusted together with the files of
 * {@code caDir}; the settings saved there replace these environment values as a whole ({@link IntegrationSettingsService}).
 *
 * <p>The employment attributes (ADR-068: unit ID, unit name, main unit ID, rank, position) are the NAMES of the directory
 * attributes that carry them in this organisation (LDAP_ATTR_*). Empty means not read; nothing is assumed. A name that is not
 * a plain attribute name, or a direct-bind pattern without exactly one marker, stops the application at start, so a typing
 * mistake is never silently ignored.
 */
@ConfigurationProperties(prefix = "tmrkz.ldap")
public record LdapProperties(
        String url,
        boolean startTls,
        String bindDn,
        String bindCredential,
        String usersDn,
        String usernameAttribute,
        String uuidAttribute,
        String employeeNumberAttribute,
        String userObjectClass,
        String caDir,
        String issuer,
        int connectTimeoutMs,
        int readTimeoutMs,
        int maxFailures,
        int lockMinutes,
        String unitIdAttribute,
        String unitNameAttribute,
        String mainUnitIdAttribute,
        String rankAttribute,
        String positionAttribute,
        String directBindPattern,
        String caCertificatesPem,
        String domain,
        String displayNameAttribute,
        String mainUnitNameAttribute) {

    static final Pattern ATTRIBUTE = Pattern.compile("^[A-Za-z][A-Za-z0-9-]{0,63}$");
    static final Pattern DOMAIN = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9.-]{0,252}[A-Za-z0-9])?$");
    /** The one place the login goes in a direct-bind pattern. */
    public static final String USERNAME_MARKER = "{username}";

    /** Active Directory's account name, and the user number people sign in with here (owner, 30 Dec 2026). */
    static final String AD_LOGIN = "sAMAccountName";
    static final String AD_USER_NUMBER = "employeeID";
    /** Owner, 30 Dec 2026: in the organisation's Active Directory the name is read from {@code sn} and the rank from this one. */
    static final String AD_NAME = "sn";
    static final String AD_RANK = "MilRankName";
    /** Owner, 30 Dec 2026: the main unit's number and its name, the person's own unit (by name only), the position, the number. */
    static final String AD_MAIN_UNIT = "MilMainUnit";
    static final String AD_MAIN_UNIT_NAME = "MilCurrentUnitName";
    static final String AD_UNIT_NAME = "MilOriginalUnitName";
    static final String AD_POSITION = "MilOccupation";
    static final String AD_NUMBER = "MilNumber";

    /**
     * No attribute chosen for the name: an Active Directory gives it in {@code sn} (ADR-152); any other directory, or an entry
     * without it, in {@code displayName}, then {@code cn}.
     */
    public LdapProperties(String url, boolean startTls, String bindDn, String bindCredential, String usersDn, String usernameAttribute,
                          String uuidAttribute, String employeeNumberAttribute, String userObjectClass, String caDir, String issuer,
                          int connectTimeoutMs, int readTimeoutMs, int maxFailures, int lockMinutes, String unitIdAttribute,
                          String unitNameAttribute, String mainUnitIdAttribute, String rankAttribute, String positionAttribute,
                          String directBindPattern, String caCertificatesPem, String domain) {
        this(url, startTls, bindDn, bindCredential, usersDn, usernameAttribute, uuidAttribute, employeeNumberAttribute, userObjectClass,
                caDir, issuer, connectTimeoutMs, readTimeoutMs, maxFailures, lockMinutes, unitIdAttribute, unitNameAttribute,
                mainUnitIdAttribute, rankAttribute, positionAttribute, directBindPattern, caCertificatesPem, domain, null, null);
    }

    @ConstructorBinding
    public LdapProperties {
        url = text(url);
        bindDn = text(bindDn);
        bindCredential = text(bindCredential);
        usersDn = text(usersDn);
        directBindPattern = text(directBindPattern);
        if (usernameAttribute == null || usernameAttribute.isBlank()) usernameAttribute = "uid";
        if (uuidAttribute == null || uuidAttribute.isBlank()) uuidAttribute = "entryUUID";
        if (employeeNumberAttribute == null || employeeNumberAttribute.isBlank()) employeeNumberAttribute = "employeeNumber";
        if (userObjectClass == null || userObjectClass.isBlank()) userObjectClass = "inetOrgPerson";
        usernameAttribute = usernameAttribute.trim();
        uuidAttribute = uuidAttribute.trim();
        employeeNumberAttribute = employeeNumberAttribute.trim();
        userObjectClass = userObjectClass.trim();
        if (caDir == null || caDir.isBlank()) caDir = "/etc/tmrkz/ldap-ca";
        caCertificatesPem = text(caCertificatesPem);
        if (issuer == null || issuer.isBlank()) issuer = "urn:tmrkz:directory";
        if (connectTimeoutMs <= 0) connectTimeoutMs = 5000;
        if (readTimeoutMs <= 0) readTimeoutMs = 10000;
        if (maxFailures <= 0) maxFailures = 5;
        if (lockMinutes <= 0) lockMinutes = 15;
        directBindPattern = pattern(directBindPattern);
        domain = text(domain);
        if (domain != null && !DOMAIN.matcher(domain).matches()) {
            throw new IllegalArgumentException("LDAP_DOMAIN is not a domain name");
        }
        if (directBindPattern == null) {
            // ADR-100: each person binds as themselves unless a complete service account is given
            String d = domain != null ? domain : bindDn == null || bindCredential == null ? domainOf(usersDn) : null;
            if (d != null) {
                directBindPattern = USERNAME_MARKER + "@" + d;
            }
        }
        unitIdAttribute = optional("LDAP_ATTR_UNIT_ID", unitIdAttribute);
        unitNameAttribute = optional("LDAP_ATTR_UNIT_NAME", unitNameAttribute);
        mainUnitIdAttribute = optional("LDAP_ATTR_MAIN_UNIT_ID", mainUnitIdAttribute);
        rankAttribute = optional("LDAP_ATTR_RANK", rankAttribute);
        positionAttribute = optional("LDAP_ATTR_POSITION", positionAttribute);
        displayNameAttribute = optional("display name", displayNameAttribute);
        mainUnitNameAttribute = optional("main unit name", mainUnitNameAttribute);
        if (activeDirectory(usernameAttribute, uuidAttribute, directBindPattern)) {
            if (displayNameAttribute == null) displayNameAttribute = AD_NAME;
            if (rankAttribute == null) rankAttribute = AD_RANK;
            if (mainUnitIdAttribute == null) mainUnitIdAttribute = AD_MAIN_UNIT;
            if (positionAttribute == null) positionAttribute = AD_POSITION;
            if (mainUnitNameAttribute == null) mainUnitNameAttribute = AD_MAIN_UNIT_NAME;
            // settings saved while that variable was taken for the person's own unit name
            if (unitNameAttribute == null || unitIdAttribute == null && AD_MAIN_UNIT_NAME.equalsIgnoreCase(unitNameAttribute)) {
                unitNameAttribute = AD_UNIT_NAME;
            }
        }
    }

    private static boolean activeDirectory(String login, String uuid, String pattern) {
        return AD_LOGIN.equalsIgnoreCase(login) || AD_USER_NUMBER.equalsIgnoreCase(login) || "objectGUID".equalsIgnoreCase(uuid)
                || pattern != null && pattern.startsWith(USERNAME_MARKER + "@");
    }

    /** By its names, or because people bind as {@code user@domain}. */
    boolean activeDirectory() {
        return activeDirectory(usernameAttribute, uuidAttribute, directBindPattern);
    }

    /** An optional attribute name: blank is "not read"; anything that is not a plain attribute name is refused. */
    private static String optional(String setting, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String n = name.trim();
        if (!ATTRIBUTE.matcher(n).matches()) {
            throw new IllegalArgumentException(setting + " is not a directory attribute name");
        }
        return n;
    }

    /** Exactly one {@code {username}} marker, no control character; the pattern itself is not secret but is not echoed. */
    private static String pattern(String p) {
        if (p == null) {
            return null;
        }
        int first = p.indexOf(USERNAME_MARKER);
        boolean controls = p.chars().anyMatch(Character::isISOControl);
        if (first < 0 || p.indexOf(USERNAME_MARKER, first + 1) >= 0 || controls || p.length() > 512) {
            throw new IllegalArgumentException("LDAP_DIRECT_BIND_PATTERN must contain exactly one " + USERNAME_MARKER
                    + " marker and no control character");
        }
        return p;
    }

    /** The same directory, trusting these CA certificates in addition to the CA folder (null: the folder alone). */
    LdapProperties withCa(String pem) {
        return new LdapProperties(url, startTls, bindDn, bindCredential, usersDn, usernameAttribute, uuidAttribute, employeeNumberAttribute,
                userObjectClass, caDir, issuer, connectTimeoutMs, readTimeoutMs, maxFailures, lockMinutes, unitIdAttribute, unitNameAttribute,
                mainUnitIdAttribute, rankAttribute, positionAttribute, directBindPattern, pem, domain, displayNameAttribute,
                mainUnitNameAttribute);
    }

    /** The {@code DC=} parts of a DN as a DNS domain ({@code OU=x,DC=corp,DC=example} → {@code corp.example}); null if none. */
    public static String domainOf(String dn) {
        if (dn == null || dn.isBlank()) {
            return null;
        }
        try {
            java.util.List<javax.naming.ldap.Rdn> rdns = new javax.naming.ldap.LdapName(dn.trim()).getRdns();
            java.util.List<String> parts = new java.util.ArrayList<>();
            for (int i = rdns.size() - 1; i >= 0; i--) { // getRdns() lists the rightmost first
                javax.naming.ldap.Rdn r = rdns.get(i);
                if ("dc".equalsIgnoreCase(r.getType())) {
                    parts.add(String.valueOf(r.getValue()).trim());
                }
            }
            String d = String.join(".", parts);
            return parts.isEmpty() || !DOMAIN.matcher(d).matches() ? null : d;
        } catch (javax.naming.InvalidNameException e) {
            return null;
        }
    }

    /**
     * The domain of a {@code {username}@domain} pattern: the person signs in to Active Directory with their own account, and
     * the directory's own names (sAMAccountName, userPrincipalName, objectGUID) are accepted next to the configured ones.
     */
    public String upnSuffix() {
        String m = USERNAME_MARKER + "@";
        return directBindPattern != null && directBindPattern.startsWith(m) ? directBindPattern.substring(m.length()) : null;
    }

    private static String text(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }

    /** The person binds as themselves (ADR-070) rather than being found first by a service account. */
    public boolean direct() {
        return directBindPattern != null;
    }

    public boolean configured() {
        return notBlank(url) && notBlank(usersDn) && secure() && (direct() || (notBlank(bindDn) && notBlank(bindCredential)));
    }

    /** Only protected channels are accepted. */
    public boolean secure() {
        return notBlank(url) && (url.trim().toLowerCase(java.util.Locale.ROOT).startsWith("ldaps://") || startTls);
    }

    /** The employment attributes this installation reads (none by default). */
    public java.util.List<String> employmentAttributes() {
        return java.util.stream.Stream.of(unitIdAttribute, unitNameAttribute, mainUnitIdAttribute, mainUnitNameAttribute, rankAttribute,
                        positionAttribute)
                .filter(java.util.Objects::nonNull).distinct().toList();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** Never the bind credential (LDAP specification §27). */
    @Override
    public String toString() {
        return "LdapProperties[" + url + ", startTls=" + startTls + ", usersDn=" + usersDn + ", direct=" + direct() + "]";
    }
}
