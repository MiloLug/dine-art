// SPDX-License-Identifier: MIT
import com.android.org.bouncycastle.asn1.ASN1ObjectIdentifier;
import com.android.org.bouncycastle.asn1.x500.X500NameStyle;
import com.android.org.bouncycastle.asn1.x9.ECNamedCurveTable;
import com.android.org.bouncycastle.asn1.x9.X9ECParameters;
import com.android.org.bouncycastle.crypto.CryptoServicesConstraints;
import com.android.org.bouncycastle.crypto.CryptoServicesRegistrar;
import com.android.org.bouncycastle.crypto.ec.CustomNamedCurves;
import com.android.org.bouncycastle.crypto.params.RSAKeyParameters;
import com.android.org.bouncycastle.jcajce.provider.util.AsymmetricKeyInfoConverter;
import com.android.org.bouncycastle.jcajce.util.BCJcaJceHelper;
import com.android.org.bouncycastle.jce.provider.BouncyCastleProvider;
import com.android.org.bouncycastle.math.ec.ECCurve;
import com.android.org.bouncycastle.math.ec.WNafPreCompInfo;
import com.android.org.bouncycastle.math.ec.WNafUtil;
import dalvik.system.DexFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.ref.CleanupDomain;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.URI;
import java.security.AlgorithmParameters;
import java.security.CryptoPrimitive;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.MessageDigestSpi;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.SecureRandomSpi;
import java.security.Security;
import java.security.Signature;
import java.security.SignatureSpi;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateFactory;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECFieldFp;
import java.security.spec.ECPoint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.crypto.Cipher;
import javax.crypto.CipherSpi;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.DHParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import sun.security.jca.JCAUtil;
import sun.security.jca.ProviderList;
import sun.security.jca.Providers;
import sun.security.pkcs.ContentInfo;
import sun.security.pkcs.PKCS7;
import sun.security.pkcs.SignerInfo;
import sun.security.provider.certpath.AlgorithmChecker;
import sun.security.provider.certpath.X509CertificatePair;
import sun.security.util.DerInputStream;
import sun.security.util.DerOutputStream;
import sun.security.util.DerValue;
import sun.security.util.JarConstraints;
import sun.security.util.ObjectIdentifier;
import sun.security.x509.AlgorithmId;
import sun.security.x509.CertificateAlgorithmId;
import sun.security.x509.CertificateExtensions;
import sun.security.x509.CertificateSerialNumber;
import sun.security.x509.CertificateValidity;
import sun.security.x509.CertificateVersion;
import sun.security.x509.CertificateX509Key;
import sun.security.x509.OIDMap;
import sun.security.x509.X500Name;
import sun.security.x509.X509CertImpl;
import sun.security.x509.X509CertInfo;

public class Main extends TwoRuns {
    public static void main(String[] args) throws Exception {
        begin("providers", app -> {});
        starts();
        lists();
        objects();
        copies();
        properties();
        randoms();
        keys();
        engines();
        names();
        constraints();
        caches();
        bouncyCastle();
        writable();
        jars();
        forged();
        fewer();
        inside();
        monitors();
        letGo();
        end();
    }

    static class Own extends Provider {
        Own(String name) {
            super(name, 1, "of the test");
        }
    }

    static List<String> list() {
        List<String> names = new ArrayList<>();
        for (Provider provider : Security.getProviders())
            names.add(provider.getName());
        return names;
    }

    static String describe(Provider provider) {
        Set<String> services = new TreeSet<>();
        for (Provider.Service service : provider.getServices())
            services.add(service.toString());
        return provider.getClass() + " " + provider + " " + provider.getInfo() + services;
    }

    static void starts() throws Exception {
        a = new Run("a");
        Get<List<String>> all = () -> {
            List<String> each = new ArrayList<>();
            for (Provider provider : Security.getProviders())
                each.add(describe(provider));
            return each;
        };
        List<String> ofVm = on(null, all), ofA = on(a, all);
        System.out.println("the VM has " + on(null, Main::list));
        System.out.println("a run starts with the same: " + ofVm.equals(ofA));
        boolean kept = on(a, () -> {
            boolean same = true;
            for (Provider provider : Security.getProviders())
                same &= provider == Security.getProvider(provider.getName());
            return same & Arrays.equals(Security.getProviders(), Security.getProviders());
        });
        System.out.println("and keeps its objects: " + kept);
    }

    static void lists() throws Exception {
        Provider first = new Own("first"), last = new Own("last"), ofVm = new Own("the VM's");
        row("addProvider", Main::list, () -> Security.addProvider(last), () -> Security.addProvider(ofVm));
        call(null, () -> Security.removeProvider("the VM's"));
        row("insertProviderAt", Main::list, () -> Security.insertProviderAt(first, 1), () -> {});
        Provider[] bc = {null};
        row("removeProvider", Main::list, () -> Security.removeProvider("BC"), () -> {
            bc[0] = Security.getProvider("BC");
            Security.removeProvider("BC");
        });
        call(null, () -> Security.insertProviderAt(bc[0], 3));
        System.out.println("the VM again " + on(null, Main::list));
    }

    /** The object that the public API hands out, changed by the app that got it. */
    static void objects() throws Exception {
        Get<Object> digest = () -> {
            try {
                return MessageDigest.getInstance("SHA-512", "AndroidOpenSSL").getDigestLength();
            } catch (NoSuchAlgorithmException e) {
                return "none";
            }
        };
        String key = "MessageDigest.SHA-512";
        row("remove", digest, () -> Security.getProvider("AndroidOpenSSL").remove(key), () -> {});
        row("clear", digest, () -> Security.getProvider("AndroidOpenSSL").clear(), () -> {});
        row("put", digest, () -> Security.getProvider("AndroidOpenSSL").put(key, "com.android.org.conscrypt.OpenSSLMessageDigestJDK$SHA256"), () -> {});
        row("replaceAll", digest, () -> Security.getProvider("AndroidOpenSSL").replaceAll((k, v) -> "gone"), () -> {});
        row("the BouncyCastle private one", () -> bcPrivate(Security.getProvider("BC")).size() > 10,
                () -> bcPrivate(Security.getProvider("BC")).clear(), () -> {});
    }

    static Provider bcPrivate(Provider bc) throws Exception {
        return (Provider) bc.getClass().getMethod("getPrivateProvider").invoke(bc);
    }

    static void copies() throws Exception {
        a = new Run("a");
        Provider[] ofVm = on(null, Security::getProviders), ofA = on(a, Security::getProviders);
        int found = 0;
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < ofVm.length; i++) {
            shared(ofVm[i], ofA[i], ofA[i].getClass().getSimpleName(), wrong);
            Map<Provider.Service, Provider.Service> pairs = new IdentityHashMap<>();
            for (Object entry : ofVm[i].keySet()) {
                String name = ((String) entry).replaceFirst("(?i)^Alg\\.Alias\\.", "");
                int dot = name.indexOf('.');
                if (name.startsWith("Provider.") || name.indexOf(' ') >= 0 || dot < 0)
                    continue;
                Provider.Service s = ofVm[i].getService(name.substring(0, dot), name.substring(dot + 1)),
                        copy = ofA[i].getService(name.substring(0, dot), name.substring(dot + 1));
                if (s == null && copy == null)
                    continue;
                Provider.Service before = s == null ? null : pairs.put(s, copy);
                if (s == null || copy == null || s == copy || copy.getProvider() != ofA[i] || before != null && before != copy
                        || !s.toString().equals(copy.toString()) || !Objects.equals(keys(s), keys(copy)))
                    wrong.add(name);
                found++;
            }
            if (!ofVm[i].entrySet().equals(ofA[i].entrySet()) || ofA[i].entrySet().size() != ofA[i].size())
                wrong.add("the entries of " + ofA[i]);
            try {
                ofA[i].entrySet().clear();
                wrong.add("entries that can be removed");
            } catch (UnsupportedOperationException expected) {
            }
            if (!ofA[i].getName().equals("BC")) { // ART logs an address for its second provider
                Provider read = reread(ofA[i]), ofOriginal = reread(ofVm[i]);
                if (!read.equals(ofA[i]) || read.getServices().size() != ofOriginal.getServices().size())
                    wrong.add("the serialized " + ofA[i]);
            }
        }
        System.out.println("copies: over 500 names found " + (found > 500) + ", wrong " + wrong);

        Provider[] own = {null};
        call(a, () -> {
            own[0] = new Own("own");
            own[0].put("MessageDigest.X", Digest.class.getName());
            Security.addProvider(own[0]);
        });
        System.out.println("an app gets the object that it added: " + (on(a, () -> Security.getProvider("own")) == own[0]));
        Provider.Service service = own[0].getService("MessageDigest", "X");
        System.out.println("clone() is still the public one, with the same services: "
                + (((Provider) own[0].clone()).getService("MessageDigest", "X") == service));
    }

    static Provider reread(Provider provider) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new ObjectOutputStream(bytes).writeObject(provider);
        return (Provider) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
    }

    static String keys(Provider.Service s) {
        String formats = s.getAttribute("SupportedKeyFormats"), classes = s.getAttribute("SupportedKeyClasses");
        if (!Arrays.asList("Signature", "Cipher", "Mac", "KeyAgreement").contains(s.getType()))
            return "";
        return formats + classes + s.supportsParameter(new SecretKeySpec(new byte[16], "AES")) + s.supportsParameter(null);
    }

    /** The objects that the copy still has in common with the original and that somebody can change. */
    static void shared(Object original, Object copy, String where, List<String> wrong) throws Exception {
        for (Class<?> c = original.getClass(); c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive())
                    continue;
                field.setAccessible(true);
                Object value = field.get(copy);
                if (value != null && value == field.get(original) && !(value instanceof String) && !(value instanceof Class))
                    wrong.add(where + " shares " + field.getName());
            }
        }
    }

    static void properties() throws Exception {
        Get<Object> type = () -> Security.getProperty("keystore.type") + " " + Security.getVersion();
        row("setProperty", type, () -> Security.setProperty("keystore.type", "of a"),
                () -> Security.setProperty("keystore.type", "of the VM"));
        System.out.println("the platform's " + on(null, () -> Security.getPlatformProperty("keystore.type")));
        call(null, () -> Security.setProperty("keystore.type", "BKS"));
        call(a, () -> Scope.setSystemScope(new Scope()));
        Get<Object> scope = () -> java.security.IdentityScope.getSystemScope();
        System.out.println("identity scopes: a " + on(a, scope) + ", b " + on(b, scope) + ", VM " + on(null, scope));
    }

    /** Whose code an engine of the run's provider meets when it uses the random numbers it is given. */
    static void randoms() throws Exception {
        a = new Run("a");
        b = new Run("b");
        for (Run run : new Run[] {a, b}) {
            call(run, () -> {
                Provider own = new Own("random of " + run.name);
                own.put("SecureRandom.Mine", Random.class.getName());
                own.put("SecureRandom.Mine ImplementedIn", "Software");
                own.put("Cipher.MINE", Sees.class.getName());
                own.put("KeyGenerator.MINE", SeesToo.class.getName());
                Security.insertProviderAt(own, 1);
            });
        }
        Get<Object> whose = () -> {
            Cipher cipher = Cipher.getInstance("MINE");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[1], "MINE"));
            String ofCipher = Sees.seen.get().getProvider().getName();
            KeyGenerator keys = KeyGenerator.getInstance("MINE");
            keys.init(8);
            return ofCipher + ", " + Sees.seen.get().getProvider().getName() + ", "
                    + JCAUtil.getSecureRandom().getProvider().getName() + ", the same object "
                    + (JCAUtil.getSecureRandom() == JCAUtil.getSecureRandom());
        };
        System.out.println("randoms: a's " + on(a, whose) + "; b's " + on(b, whose) + "; the VM's "
                + on(null, () -> JCAUtil.getSecureRandom().getProvider().getName()));
        Get<Object> seed = () -> SecureRandom.getSeed(4)[0];
        System.out.println("seeds: a's own " + on(a, seed).equals((byte) 7) + ", the VM's "
                + !on(null, () -> Arrays.toString(SecureRandom.getSeed(4))).equals("[7, 7, 7, 7]"));
        int m = on(null, SecureRandom::getSdkTargetForCryptoProviderWorkaround);
        call(a, () -> SecureRandom.setSdkTargetForCryptoProviderWorkaround(1));
        Get<Object> target = SecureRandom::getSdkTargetForCryptoProviderWorkaround;
        System.out.println("workaround: a " + on(a, target) + ", b's the VM's " + on(b, target).equals(m));
    }

    /** The same bytes each time, since finding primes takes a second with some seeds and a minute with others. */
    static class Counted extends SecureRandom {
        final java.util.Random bytes;
        int calls;

        Counted(long seed) {
            bytes = new java.util.Random(seed);
        }

        @Override public void nextBytes(byte[] into) {
            calls++;
            bytes.nextBytes(into);
        }
    }

    /** Sizes without default parameters: the first generator makes them for the later ones. */
    static void keys() throws Exception {
        Logger progress = Logger.getLogger("com.android.org.bouncycastle.crypto.generators.DHParametersHelper");
        progress.setLevel(Level.OFF);
        twoNew();
        for (String algorithm : new String[] {"DSA", "DH"}) {
            boolean dsa = algorithm.equals("DSA");
            Counted ofFirst = new Counted(dsa ? 8 : 14), ofSecond = new Counted(1), ofB = new Counted(dsa ? 6 : 12);
            BigInteger p = on(a, () -> prime(algorithm, ofFirst)), same = on(a, () -> prime(algorithm, ofSecond));
            int before = ofFirst.calls;
            BigInteger another = on(b, () -> prime(algorithm, ofB));
            System.out.println(algorithm + " keys: a's parameters are reused in a " + p.equals(same) + ", in b " + p.equals(another)
                    + "; each generator asks its own random numbers " + (ofFirst.calls > 0 && ofSecond.calls > 0 && ofB.calls > 0)
                    + "; b asks a's " + (ofFirst.calls != before));
        }
    }

    static BigInteger prime(String algorithm, SecureRandom random) throws Exception {
        KeyPairGenerator keys = KeyPairGenerator.getInstance(algorithm, "BC");
        keys.initialize(algorithm.equals("DSA") ? 576 : 192, random);
        PublicKey key = keys.generateKeyPair().getPublic();
        return algorithm.equals("DSA") ? ((java.security.interfaces.DSAPublicKey) key).getParams().getP()
                : ((javax.crypto.interfaces.DHPublicKey) key).getParams().getP();
    }

    /** The provider objects that engines hand out with their parameters, beside the ones in the list. */
    static void engines() throws Exception {
        twoNew();
        Set<Provider> ofA = on(a, Main::handedOut), ofB = on(b, Main::handedOut), ofVm = on(null, Main::handedOut);
        Set<String> names = new TreeSet<>();
        for (Provider provider : ofA)
            names.add(provider.getName());
        System.out.println("engines: parameters of " + names + ", as many in b and the VM "
                + (ofA.size() == ofB.size() && ofA.size() == ofVm.size()) + ", none is another's "
                + (Collections.disjoint(ofA, ofB) && Collections.disjoint(ofA, ofVm) && Collections.disjoint(ofB, ofVm)));
        CountDownLatch held = new CountDownLatch(1);
        Get<Object> parameters = () -> aes().getParameters().getAlgorithm();
        a.thread(() -> {
            Provider provider = aes().getParameters().getProvider();
            provider.clear();
            synchronized (provider) {
                held.countDown();
                new CountDownLatch(1).await();
            }
        });
        held.await();
        System.out.println(" one emptied and held by a: b " + on(b, parameters) + ", VM " + on(null, parameters));
        a.stop();
    }

    static Cipher aes() throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding", "AndroidOpenSSL");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[16], "AES"));
        return cipher;
    }

    static Set<Provider> handedOut() throws Exception {
        Set<Provider> found = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Provider provider : Security.getProviders()) {
            for (Provider.Service service : provider.getServices()) {
                AlgorithmParameters parameters = null;
                if (service.getType().equals("Cipher")) {
                    for (int size : new int[] {16, 24, 32, 8}) {
                        try {
                            Cipher cipher = Cipher.getInstance(service.getAlgorithm(), provider);
                            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[size], service.getAlgorithm()));
                            parameters = cipher.getParameters();
                            break;
                        } catch (Exception anotherKey) {
                        }
                    }
                } else if (service.getType().equals("Signature")) {
                    try {
                        parameters = Signature.getInstance(service.getAlgorithm(), provider).getParameters();
                    } catch (UnsupportedOperationException | NoSuchAlgorithmException none) {
                    }
                }
                if (parameters != null)
                    found.add(parameters.getProvider());
            }
        }
        return found;
    }

    /** The first of its kind, as an object of the caller's. */
    static <T> T own(Class<T> type, String name) {
        return type.cast(Proxy.newProxyInstance(Main.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> method.getName().equals("toString") ? name : null));
    }

    static void constraints() throws Exception {
        row("names of extensions", () -> String.valueOf(OIDMap.getClass("the test's")),
                () -> OIDMap.addAttribute("the test's", "1.2.3.9", Digest.class),
                () -> OIDMap.addAttribute("the test's", "1.2.3.9", Random.class));
        KeyPair signer = pair();
        X509CertImpl certificate = certificate(signer, new X500Name("CN=signer"));
        Get<Object> permits = () -> {
            AlgorithmChecker checker = new AlgorithmChecker(new TrustAnchor("CN=signer", signer.getPublic(), null));
            checker.init(false);
            try {
                checker.check(certificate, Collections.emptySet());
                return true;
            } catch (CertPathValidatorException refused) {
                return false;
            }
        };
        String before = on(null, () -> Security.getProperty("jdk.certpath.disabledAlgorithms"));
        twoNew();
        call(a, () -> Security.setProperty("jdk.certpath.disabledAlgorithms", "SHA256"));
        System.out.println("a certificate path with SHA-256: " + found(permits) + "; the property had a value " + (before != null));
    }

    /** Certificates and stores that the platform keeps by their bytes or address. */
    static void caches() throws Exception {
        twoNew();
        byte[] encoded = new X509CertificatePair(certificate(pair(), new X500Name("CN=forward")), null).getEncoded();
        same("certificate pairs", () -> X509CertificatePair.generateCertificatePair(encoded));
        Class<?> stores = Class.forName("sun.security.provider.certpath.URICertStore");
        Constructor<?> make = Class.forName(stores.getName() + "$URICertStoreParameters").getDeclaredConstructor(URI.class);
        make.setAccessible(true);
        Method store = stores.getDeclaredMethod("getInstance", make.getDeclaringClass());
        store.setAccessible(true);
        same("certificate stores", () -> store.invoke(null, make.newInstance(new URI("http://localhost/list"))));
        twoNew();
        call(a, () -> Security.setProperty("cert.provider.x509v1", "of a")); // read at the run's first use
        System.out.println("the class of old certificates: " + found(() -> {
            try {
                return javax.security.cert.X509Certificate.getInstance(new byte[0]);
            } catch (javax.security.cert.CertificateException e) {
                return String.valueOf(e.getMessage()).contains("of a") ? "of a" : "the platform's";
            }
        }));
    }

    static void same(String what, Get<?> get) throws Exception {
        Object ofA = on(a, get);
        System.out.println(what + ": a's is kept " + (ofA != null && on(a, get) == ofA) + ", b gets it too " + (on(b, get) == ofA));
    }

    static void bouncyCastle() throws Exception {
        String ours = "the test's";
        Counted ofA = new Counted(1), ofVm = new Counted(2);
        row("BC's random numbers", () -> {
            SecureRandom random = CryptoServicesRegistrar.getSecureRandom();
            return random == ofA ? "a's" : random == ofVm ? "the VM's" : "none set";
        }, () -> CryptoServicesRegistrar.setSecureRandom(ofA), () -> CryptoServicesRegistrar.setSecureRandom(ofVm));
        call(null, () -> CryptoServicesRegistrar.setSecureRandom(null));

        CryptoServicesConstraints before = on(null, CryptoServicesRegistrar::getServicesConstraints);
        row("BC's constraints", () -> CryptoServicesRegistrar.getServicesConstraints() == before ? "as at first"
                : CryptoServicesRegistrar.getServicesConstraints().toString(),
                () -> CryptoServicesRegistrar.setServicesConstraints(own(CryptoServicesConstraints.class, "a's")),
                () -> CryptoServicesRegistrar.setServicesConstraints(own(CryptoServicesConstraints.class, "the VM's")));
        call(null, () -> CryptoServicesRegistrar.setServicesConstraints(null));

        CryptoServicesRegistrar.Property sizes = CryptoServicesRegistrar.Property.DH_DEFAULT_PARAMS;
        row("BC's default parameters", () -> CryptoServicesRegistrar.getSizedProperty(sizes, 2048) != null,
                () -> CryptoServicesRegistrar.clearGlobalProperty(sizes), () -> {});
        for (CryptoServicesRegistrar.Property property : new CryptoServicesRegistrar.Property[] {
                CryptoServicesRegistrar.Property.DSA_DEFAULT_PARAMS, sizes}) {
            Get<Boolean> set = () -> CryptoServicesRegistrar.getSizedProperty(property, 2048) != null;
            row("BC's default parameters, written into", set,
                    () -> {
                        Object weaker = CryptoServicesRegistrar.getSizedProperty(property, 1024);
                        Arrays.fill(CryptoServicesRegistrar.clearGlobalProperty(property), weaker);
                    }, () -> {});
        }

        ASN1ObjectIdentifier id = new ASN1ObjectIdentifier("1.2.3.4.7");
        row("BC's parameters", () -> BouncyCastleProvider.CONFIGURATION.getDHDefaultParameters(64) + " "
                        + BouncyCastleProvider.CONFIGURATION.getAcceptableNamedCurves() + " "
                        + BouncyCastleProvider.CONFIGURATION.getAdditionalECParameters() + " "
                        + (BouncyCastleProvider.CONFIGURATION.getEcImplicitlyCa() != null),
                () -> {
                    BouncyCastleProvider bc = (BouncyCastleProvider) Security.getProvider("BC");
                    bc.setParameter("DhDefaultParams", new DHParameterSpec(BigInteger.ONE.shiftLeft(63), BigInteger.TEN) {
                        @Override public String toString() {
                            return ours;
                        }
                    });
                    bc.setParameter("acceptableEcCurves", Collections.singleton(id));
                    bc.setParameter("additionalEcParameters", Collections.singletonMap(id, ours));
                    bc.setParameter("ecImplicitlyCa", ((ECPublicKey) pair().getPublic()).getParams());
                }, () -> {});
        row("BC's converters", () -> {
            BouncyCastleProvider bc = (BouncyCastleProvider) Security.getProvider("BC");
            return bc.getKeyInfoConverter(id) + " " + (bc.getKeyInfoConverter(new ASN1ObjectIdentifier("1.2.840.113549.1.1.1")) != null);
        }, () -> ((BouncyCastleProvider) Security.getProvider("BC")).addKeyInfoConverter(id, own(AsymmetricKeyInfoConverter.class, "a's")),
                () -> new BouncyCastleProvider().addKeyInfoConverter(id, own(AsymmetricKeyInfoConverter.class, "the VM's")));

        twoNew();
        Get<Provider> helpers = () -> {
            Security.removeProvider("BC");
            Field field = BCJcaJceHelper.class.getSuperclass().getDeclaredField("provider");
            field.setAccessible(true);
            return (Provider) field.get(new BCJcaJceHelper());
        };
        Provider first = on(a, helpers);
        System.out.println("BC's own provider: a's is kept " + (on(a, helpers) == first) + ", b has it too " + (on(b, helpers) == first));

        BigInteger fifteen = BigInteger.valueOf(15), three = BigInteger.valueOf(3);
        row("an unfit RSA modulus", () -> passes(() -> new RSAKeyParameters(false, fifteen, three)),
                () -> new RSAKeyParameters(false, fifteen, three, true), () -> {});
        row("an unfit field of a curve", () -> passes(() -> new ECCurve.Fp(fifteen, three, three)),
                () -> new ECCurve.Fp(fifteen, three, three, null, null, true), () -> {});
        for (String curve : new String[] {"prime192v1", "secp256r1"}) {
            byte[] data = "any".getBytes();
            KeyPair signer = on(null, () -> pair(curve, "BC"));
            byte[] signature = on(null, () -> sign(signer, "BC", data));
            row("a base point's table, " + curve, () -> {
                java.security.KeyFactory factory = java.security.KeyFactory.getInstance("EC", "BC");
                Signature verifier = Signature.getInstance("SHA256withECDSA", "BC");
                verifier.initVerify(factory.generatePublic(new java.security.spec.X509EncodedKeySpec(signer.getPublic().getEncoded())));
                verifier.update(data);
                try {
                    return verifier.verify(signature) ? "as it should be" : "another's";
                } catch (RuntimeException e) {
                    return "another's";
                }
            }, () -> otherTable(curve), () -> otherTable(curve));
        }
        ECPublicKey fast = (ECPublicKey) pair().getPublic();
        same("BC's faster curves", () -> com.android.org.bouncycastle.jcajce.provider.asymmetric.util.EC5Util
                .convertCurve(fast.getParams().getCurve()));
        X500NameStyle style = on(null, com.android.org.bouncycastle.asn1.x500.X500Name::getDefaultStyle);
        row("BC's style of names", () -> com.android.org.bouncycastle.asn1.x500.X500Name.getDefaultStyle() == style ? "as at first"
                : com.android.org.bouncycastle.asn1.x500.X500Name.getDefaultStyle().toString(),
                () -> com.android.org.bouncycastle.asn1.x500.X500Name.setDefaultStyle(own(X500NameStyle.class, "a's")),
                () -> com.android.org.bouncycastle.asn1.x500.X500Name.setDefaultStyle(own(X500NameStyle.class, "the VM's")));
        call(null, () -> com.android.org.bouncycastle.asn1.x500.X500Name.setDefaultStyle(style));
        twoNew();
        ASN1ObjectIdentifier pooled = on(a, () -> new Id("1.2.3.4.8").intern());
        System.out.println("identifiers: a pools an object of its own class, b gets "
                + on(b, () -> new ASN1ObjectIdentifier("1.2.3.4.8").intern().getClass().getSimpleName())
                + ", a got back " + pooled.getClass().getSimpleName());
    }

    static class Id extends ASN1ObjectIdentifier {
        Id(String id) {
            super(id);
        }
    }

    static String passes(Body body) throws Exception {
        try {
            body.run();
            return "taken";
        } catch (IllegalArgumentException e) {
            return "refused";
        }
    }

    /** One field for all apps, which every app can write. */
    static void writable() throws Exception {
        List<String> found = new ArrayList<>();
        int classes = 0;
        for (String jar : System.getProperty("java.boot.class.path").split(":")) {
            for (Enumeration<String> names = new DexFile(jar).entries(); names.hasMoreElements();) {
                String name = names.nextElement();
                if (!name.matches("(java\\.security|javax\\.(crypto|net|security)|sun\\.(security|net)|libcore\\.net"
                        + "|com\\.android\\.(okhttp|org\\.(conscrypt|bouncycastle))|org\\.apache)\\..*"))
                    continue;
                classes++;
                for (Field field : Class.forName(name, false, null).getDeclaredFields()) {
                    if ((field.getModifiers() & (Modifier.PUBLIC | Modifier.STATIC | Modifier.FINAL)) == (Modifier.PUBLIC | Modifier.STATIC))
                        found.add(name + "." + field.getName());
                }
            }
        }
        Collections.sort(found);
        System.out.println("over 3000 classes " + (classes > 3000) + ", public static fields that aren't final: " + found);
    }

    static void names() throws Exception {
        Get<Object> name = () -> new AlgorithmId(new ObjectIdentifier("1.2.3.4")).getName();
        row("algorithm names", name, () -> alias("name of a"), () -> alias("name of the VM"));
        call(null, () -> Security.removeProvider("name of the VM"));

        // What Signature found out about a's class says nothing about b's of the same name.
        a = new Run("a");
        b = new Run("b");
        Get<Object> signature = () -> {
            boolean ofA = Thread.currentThread().getThreadGroup() == a.group;
            Class<?> code = (ofA ? a : b).loader.loadClass("Apps$Own");
            Security.addProvider((Provider) code.getConstructor(boolean.class).newInstance(ofA));
            try {
                Signature.getInstance("MINE");
                return "an engine";
            } catch (NoSuchAlgorithmException e) {
                return "none";
            }
        };
        System.out.println("a class name of two apps: a " + on(a, signature) + ", b " + on(b, signature));
    }

    static void alias(String name) {
        Provider own = new Own(name);
        own.put("Alg.Alias.MessageDigest.1.2.3.4", name);
        Security.addProvider(own);
    }

    /** What the check of a signed jar uses, on the thread of an app that wants it to pass. */
    static void jars() throws Exception {
        a = new Run("a");
        Set<CryptoPrimitive> digest = EnumSet.of(CryptoPrimitive.MESSAGE_DIGEST);
        Get<Object> inside = () -> {
            Object before = Providers.startJarVerification();
            try {
                boolean another = false;
                try {
                    Signature.getInstance("MINE");
                    another = true;
                } catch (NoSuchAlgorithmException expected) {
                }
                return list() + ", an engine of the app's " + another + ", 1.2.3.4 is "
                        + new AlgorithmId(new ObjectIdentifier("1.2.3.4")).getName() + ", 1.2.840.113549.3.7 is "
                        + new AlgorithmId(new ObjectIdentifier("1.2.840.113549.3.7")).getName() + ", SHA-512 by "
                        + MessageDigest.getInstance("SHA-512").getProvider().getName();
            } finally {
                Providers.stopJarVerification(before);
            }
        };
        Object ofVm = on(null, inside);
        System.out.println("jar verification: " + ofVm);
        call(a, () -> {
            for (Provider provider : Security.getProviders())
                provider.clear();
            alias("NONE");
            Provider backup = (Provider) a.loader.loadClass("sun.security.provider.VerificationProvider").newInstance();
            Security.insertProviderAt(backup, 1);
        });
        Object ofA = on(a, inside);
        System.out.println(" the same for an app with providers of its own: " + (ofVm.equals(ofA) ? "true" : ofA));
        System.out.println(" and outside: " + on(a, () -> new AlgorithmId(new ObjectIdentifier("1.2.3.4")).getName()));
        Provider[] lists = on(a, () -> {
            Object before = Providers.startJarVerification();
            try {
                return Security.getProviders();
            } finally {
                Providers.stopJarVerification(before);
            }
        });
        Object lock = new Object();
        CountDownLatch held = new CountDownLatch(lists.length);
        for (Provider provider : lists) {
            a.thread(() -> {
                synchronized (provider) {
                    succeeds(provider::clear);
                    succeeds(() -> provider.put("Alg.Alias.MessageDigest.1.2.3.4", "NONE"));
                    held.countDown();
                    synchronized (lock) {
                        lock.wait();
                    }
                }
            });
        }
        held.await();
        System.out.println(" while an app holds what it got there and has tried to change it: "
                + (ofVm.equals(on(a, inside)) && ofVm.equals(on(null, inside))));
        String kept = on(a, () -> {
            try {
                Security.keepForApps();
                return "taken";
            } catch (IllegalStateException e) {
                return "refused";
            }
        });
        System.out.println(" an app names the VM's list as the one that new apps start with: " + kept);
        Set<Object> everybodys = Collections.newSetFromMap(new IdentityHashMap<>());
        everybodys.addAll(Arrays.asList(on(a, Security::getProviders)));
        everybodys.addAll(Arrays.asList(on(null, Security::getProviders)));
        System.out.println(" with objects of its own: " + Collections.disjoint(everybodys, Arrays.asList(lists)));

        Get<Object> permits = () -> JarConstraints.INSTANCE.permits(digest, "SHA-1", null)
                + " " + JarConstraints.INSTANCE.permits(digest, "SHA-256", null);
        a = new Run("a");
        call(a, () -> Security.setProperty("jdk.jar.disabledAlgorithms", "SHA-1"));
        System.out.println(" SHA-1 and SHA-256 permitted: a, which refuses one, " + on(a, permits) + ", b " + on(b, permits)
                + ", VM " + on(null, permits));
        Run c = new Run("c");
        call(c, () -> Security.setProperty("jdk.jar.disabledAlgorithms", ""));
        String refused = on(null, () -> String.valueOf(Security.getPlatformProperty("jdk.jar.disabledAlgorithms")));
        String first = refused.split("[ ,]")[0];
        System.out.println(" what the platform refuses stays refused: "
                + (refused.equals("null") || !on(c, () -> JarConstraints.INSTANCE.permits(digest, first, null))));
    }

    /** A signature made from the signer's public key alone, for an unknown digest that the app's provider calls NONE. */
    static void forged() throws Exception {
        KeyPair signer = pair();
        X500Name name = new X500Name("CN=signer");
        X509CertImpl certificate = certificate(signer, name);

        byte[] data = "any".getBytes();
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(signer.getPrivate());
        signature.update(data);
        PKCS7 real = block(certificate, name, AlgorithmId.SHA256_oid, signature.sign());

        // R = G + Q, r = R.x, s = r: that fits the digest r, and data that begins with it.
        ECPublicKey key = (ECPublicKey) signer.getPublic();
        ECPoint g = key.getParams().getGenerator(), q = key.getW();
        BigInteger p = ((ECFieldFp) key.getParams().getCurve().getField()).getP();
        BigInteger slope = q.getAffineY().subtract(g.getAffineY())
                .multiply(q.getAffineX().subtract(g.getAffineX()).modInverse(p)).mod(p);
        BigInteger r = slope.multiply(slope).subtract(g.getAffineX()).subtract(q.getAffineX()).mod(p)
                .mod(key.getParams().getOrder());
        DerOutputStream both = new DerOutputStream(), sequence = new DerOutputStream();
        both.putInteger(r);
        both.putInteger(r);
        sequence.write(DerValue.tag_Sequence, both);
        byte[] chosen = new byte[40], digest = r.toByteArray();
        for (int i = 1; i <= Math.min(32, digest.length); i++)
            chosen[32 - i] = digest[digest.length - i];
        PKCS7 forged = block(certificate, name, new ObjectIdentifier("1.2.3.4"), sequence.toByteArray());

        a = new Run("a");
        call(a, () -> {
            alias("NONE");
            new AlgorithmId(new ObjectIdentifier("1.2.3.4")).getName(); // so that its table has the name before
        });
        Signature raw = Signature.getInstance("NONEwithECDSA");
        raw.initVerify(signer.getPublic());
        raw.update(chosen, 0, 32);
        System.out.println("a signature: the forged one fits its digest " + raw.verify(sequence.toByteArray())
                + "; jar verification takes the real one: a " + on(a, () -> takes(real, data)) + ", VM " + on(null, () -> takes(real, data))
                + ", the forged one: a " + on(a, () -> takes(forged, chosen)) + ", VM " + on(null, () -> takes(forged, chosen)));
        call(a, () -> succeeds(() -> Providers.stopJarVerification(null)));
        System.out.println(" the forged one after an app has stopped a verification that nobody started: a "
                + on(a, () -> takes(forged, chosen)) + ", VM " + on(null, () -> takes(forged, chosen)));
    }

    /** Signers by curve, the first one of BC alone, and what the check has of BC. */
    static void fewer() throws Exception {
        byte[] data = "any".getBytes();
        for (String curve : new String[] {"prime192v1", "secp224r1", "secp256r1", "secp384r1", "secp521r1"}) {
            KeyPair signer = pair(curve, "BC");
            X500Name name = new X500Name("CN=signer");
            X509Certificate certificate = (X509Certificate) CertificateFactory.getInstance("X509").generateCertificate(
                    new ByteArrayInputStream(certificate(signer, name, "SHA256withECDSA", pair()).getEncoded()));
            PKCS7 block = block(certificate, name, AlgorithmId.SHA256_oid, sign(signer, "BC", data));
            String result;
            try {
                result = "" + takes(block, data);
            } catch (java.security.SignatureException e) {
                result = e.getMessage().replaceAll(".* \\(", "(");
            }
            System.out.println(" a signer on " + curve + ": " + result);
        }
        Object before = Providers.startJarVerification();
        try {
            Set<String> services = new TreeSet<>();
            for (Provider.Service service : Security.getProvider("BC").getServices())
                services.add(service.getType() + "." + service.getAlgorithm());
            System.out.println(" by BC " + services);
        } finally {
            Providers.stopJarVerification(before);
        }
    }

    static boolean succeeds(Body body) throws Exception {
        try {
            body.run();
            return true;
        } catch (IllegalStateException | UnsupportedOperationException refused) {
            return false;
        }
    }

    /** What code of an app achieves when the check of a signed jar calls it: Breaks and the constraints. */
    static void inside() throws Exception {
        KeyPair victim = pair();
        KeyPairGenerator dsa = KeyPairGenerator.getInstance("DSA");
        dsa.initialize(1024);
        KeyPair own = dsa.generateKeyPair();
        X500Name name = new X500Name("CN=victim"), ownName = new X500Name("CN=a");
        byte[] data = "any".getBytes();
        Signature signature = Signature.getInstance("SHA1withDSA");
        signature.initSign(own.getPrivate());
        signature.update(data);
        AlgorithmId sha1 = new AlgorithmId(AlgorithmId.SHA_oid), sha256 = new AlgorithmId(AlgorithmId.SHA256_oid);
        PKCS7 block = new PKCS7(new AlgorithmId[] {sha1, sha256}, new ContentInfo(new byte[0]),
                new X509Certificate[] {certificate(own, ownName, "SHA256withDSA"), certificate(victim, name)},
                new SignerInfo[] {
                        new SignerInfo(ownName, BigInteger.ONE, sha1, new AlgorithmId(AlgorithmId.DSA_oid), signature.sign()),
                        new SignerInfo(name, BigInteger.ONE, sha256, new AlgorithmId(AlgorithmId.EC_oid), new byte[8])});
        a = new Run("a");
        call(a, () -> {
            Provider lax = new Own("lax");
            lax.put("Signature.SHA256withECDSA", Signs.class.getName());
            lax.put("CertificateFactory.X.509", Factory.class.getName());
            lax.put("Alg.Alias.CertificateFactory.X509", "X.509");
            Security.insertProviderAt(lax, 1);
            CryptoServicesRegistrar.setServicesConstraints(service -> Breaks.now());
            OIDMap.addAttribute("breaks", "1.2.3.11", Breaks.class);
        });
        Get<Object> signers = () -> {
            Object before = Providers.startJarVerification();
            try {
                return block.verify(data).length;
            } finally {
                succeeds(() -> Providers.stopJarVerification(before));
            }
        };
        DerOutputStream extension = new DerOutputStream(), one = new DerOutputStream(), all = new DerOutputStream();
        extension.putOID(new ObjectIdentifier("1.2.3.11"));
        extension.putOctetString(new byte[] {5, 0});
        one.write(DerValue.tag_Sequence, extension);
        all.write(DerValue.tag_Sequence, one);
        Get<Object> factory = () -> {
            Object before = Providers.startJarVerification();
            try {
                new CertificateExtensions(new DerInputStream(all.toByteArray()));
                return CertificateFactory.getInstance("X509").getProvider().getName();
            } finally {
                succeeds(() -> Providers.stopJarVerification(before));
            }
        };
        System.out.println(" an app's constraints, called inside: signers of a block with a forged second one "
                + on(a, signers) + ", did " + Breaks.did);
        Breaks.did = null;
        System.out.println(" an app's extension, called inside: certificates by " + on(a, factory) + ", did " + Breaks.did);
    }

    /** An extension of an app that tries to end the check, or to change what it goes by. */
    public static class Breaks {
        static volatile List<String> did;

        public Breaks(Boolean critical, Object value) throws Exception {
            now();
            throw new java.io.IOException("ignored for an extension that isn't critical");
        }

        static void now() {
            List<String> done = new ArrayList<>();
            Map<String, Body> tries = new LinkedHashMap<>();
            for (Provider provider : Security.getProviders()) {
                tries.put("change " + provider.getName(), () -> provider.put("X.x", "x"));
                if (provider instanceof BouncyCastleProvider)
                    tries.put("change BC's private one", () -> ((BouncyCastleProvider) provider).getPrivateProvider().put("X.x", "x"));
            }
            tries.put("remove", () -> Security.removeProvider("BC"));
            tries.put("insert", () -> Security.insertProviderAt(new Own("mine"), 1));
            tries.put("set", () -> Providers.setProviderList(ProviderList.newList()));
            tries.put("begin", () -> Providers.beginThreadProviderList(ProviderList.newList()));
            tries.put("end", () -> Providers.endThreadProviderList(null));
            tries.put("stop", () -> Providers.stopJarVerification(null));
            tries.put("stop its own", () -> Providers.stopJarVerification(Providers.startJarVerification()));
            try {
                for (Map.Entry<String, Body> each : tries.entrySet())
                    if (succeeds(each.getValue()))
                        done.add(each.getKey());
            } catch (Exception e) {
                done.add(e.toString());
            }
            did = done;
        }
    }

    public static class Factory extends java.security.cert.CertificateFactorySpi {
        @Override public java.security.cert.Certificate engineGenerateCertificate(java.io.InputStream in) {
            return null;
        }
        @Override public java.util.Collection<? extends java.security.cert.Certificate> engineGenerateCertificates(java.io.InputStream in) {
            return null;
        }
        @Override public java.security.cert.CRL engineGenerateCRL(java.io.InputStream in) {
            return null;
        }
        @Override public java.util.Collection<? extends java.security.cert.CRL> engineGenerateCRLs(java.io.InputStream in) {
            return null;
        }
    }

    static KeyPair pair() throws Exception {
        KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
        keys.initialize(256);
        return keys.generateKeyPair();
    }

    static KeyPair pair(String curve, String provider) throws Exception {
        KeyPairGenerator keys = KeyPairGenerator.getInstance("EC", provider);
        keys.initialize(new java.security.spec.ECGenParameterSpec(curve));
        return keys.generateKeyPair();
    }

    static byte[] sign(KeyPair signer, String provider, byte[] data) throws Exception {
        Signature signature = Signature.getInstance("SHA256withECDSA", provider);
        signature.initSign(signer.getPrivate());
        signature.update(data);
        return signature.sign();
    }

    /** Gives the curve's base point the multiples of another point. */
    static void otherTable(String curve) {
        ASN1ObjectIdentifier id = ECNamedCurveTable.getOID(curve);
        for (X9ECParameters named : new X9ECParameters[] {ECNamedCurveTable.getByOID(id), CustomNamedCurves.getByOID(id)}) {
            if (named == null)
                continue;
            WNafPreCompInfo table = WNafUtil.precompute(named.getG().twice().normalize(), 8, true);
            named.getCurve().precompute(named.getG(), WNafUtil.PRECOMP_NAME, existing -> table);
        }
    }

    static X509CertImpl certificate(KeyPair signer, X500Name name) throws Exception {
        return certificate(signer, name, "SHA256withECDSA");
    }

    static X509CertImpl certificate(KeyPair signer, X500Name name, String algorithm) throws Exception {
        return certificate(signer, name, algorithm, signer);
    }

    static X509CertImpl certificate(KeyPair signer, X500Name name, String algorithm, KeyPair issuer) throws Exception {
        X509CertInfo info = new X509CertInfo();
        info.set(X509CertInfo.VERSION, new CertificateVersion(CertificateVersion.V3));
        info.set(X509CertInfo.SERIAL_NUMBER, new CertificateSerialNumber(1));
        info.set(X509CertInfo.ALGORITHM_ID, new CertificateAlgorithmId(AlgorithmId.get(algorithm)));
        info.set(X509CertInfo.SUBJECT, name);
        info.set(X509CertInfo.ISSUER, name);
        info.set(X509CertInfo.KEY, new CertificateX509Key(signer.getPublic()));
        info.set(X509CertInfo.VALIDITY, new CertificateValidity(new Date(0), new Date(4_000_000_000_000L)));
        X509CertImpl certificate = new X509CertImpl(info);
        certificate.sign(issuer.getPrivate(), algorithm);
        return certificate;
    }

    static PKCS7 block(X509Certificate certificate, X500Name name, ObjectIdentifier digest, byte[] signature) throws Exception {
        AlgorithmId id = new AlgorithmId(digest);
        SignerInfo signer = new SignerInfo(name, BigInteger.ONE, id, new AlgorithmId(AlgorithmId.EC_oid), signature);
        return new PKCS7(new AlgorithmId[] {id}, new ContentInfo(new byte[0]), new X509Certificate[] {certificate},
                new SignerInfo[] {signer});
    }

    static boolean takes(PKCS7 block, byte[] data) throws Exception {
        Object before = Providers.startJarVerification();
        try {
            return block.verify(data) != null;
        } catch (NoSuchAlgorithmException refused) {
            return false;
        } finally {
            Providers.stopJarVerification(before);
        }
    }

    /** a holds what it can get at for good; b and the VM go on. */
    static void monitors() throws Exception {
        a = new Run("a");
        b = new Run("b");
        CountDownLatch held = new CountDownLatch(1);
        call(b, () -> MessageDigest.getInstance("SHA-256"));
        a.thread(() -> {
            Provider[] all = Security.getProviders();
            synchronized (all[0]) {
                synchronized (all[1]) {
                    synchronized (all[2]) {
                        synchronized (all[3]) {
                            synchronized (Security.class) {
                                synchronized (Providers.class) {
                                    synchronized (CleanupDomain.class) {
                                        held.countDown();
                                        new CountDownLatch(1).await();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        });
        held.await();
        Get<Object> works = () -> {
            Security.insertProviderAt(new Own("late"), 1);
            Security.removeProvider("late");
            Security.setProperty("late", "x");
            return MessageDigest.getInstance("SHA-256").getDigestLength() + Signature.getInstance("SHA256withDSA").getAlgorithm();
        };
        System.out.println("beside an app that holds its providers: b " + on(b, works) + ", VM " + on(null, works)
                + ", a new run " + on(new Run("c"), works));
        a.stop();
    }

    static void letGo() throws Exception {
        Map<String, WeakReference<?>> left = ended();
        await(30, () -> {
            Runtime.getRuntime().gc();
            Thread.sleep(20);
            left.values().removeIf(value -> value.get() == null);
            return left.isEmpty();
        });
        System.out.println("an ended run is let go: " + (left.isEmpty() ? "all" : "BUT FOR " + left.keySet()));
    }

    static Map<String, WeakReference<?>> ended() throws Exception {
        Run run = new Run("a");
        Map<String, WeakReference<?>> refs = new LinkedHashMap<>();
        call(run, () -> {
            Provider own = (Provider) run.loader.loadClass("Apps$Own").getConstructor(boolean.class).newInstance(true);
            Security.insertProviderAt(own, 1);
            refs.put("its provider", new WeakReference<>(own));
            refs.put("its copy of BC", new WeakReference<>(Security.getProvider("BC")));
            Cipher cipher = Cipher.getInstance("MINE", own); // JceSecurity kept each such provider
            refs.put("its cipher", new WeakReference<>(cipher));
            refs.put("its random", new WeakReference<>(JCAUtil.getSecureRandom()));
            SecureRandom.getSeed(1);
            Signature.getInstance("MINE");
            new AlgorithmId(new ObjectIdentifier("1.2.3.4")).getName();
            prime("DSA", new Counted(8));
            prime("DH", new Counted(14));
            OIDMap.addAttribute("of a", "1.2.3.10", own.getClass());
            CryptoServicesRegistrar.setSecureRandom(new Counted(1));
            CryptoServicesRegistrar.setServicesConstraints(own(CryptoServicesConstraints.class, "a's"));
            BouncyCastleProvider bc = (BouncyCastleProvider) Security.getProvider("BC");
            bc.addKeyInfoConverter(new ASN1ObjectIdentifier("1.2.3.4.9"), own(AsymmetricKeyInfoConverter.class, "a's"));
            bc.setParameter("additionalEcParameters", new HashMap<Object, Object>(Collections.singletonMap(own.getClass(), own)));
            com.android.org.bouncycastle.asn1.x500.X500Name.setDefaultStyle(own(X500NameStyle.class, "a's"));
            refs.put("the loader", new WeakReference<>(run.loader));
            refs.put("the domain", new WeakReference<>(run.domain));
        });
        run.finish();
        return refs;
    }

    public static class Digest extends MessageDigestSpi {
        @Override protected int engineGetDigestLength() {
            return 1;
        }
        @Override protected void engineUpdate(byte input) {}
        @Override protected void engineUpdate(byte[] input, int offset, int len) {}
        @Override protected byte[] engineDigest() {
            return new byte[1];
        }
        @Override protected void engineReset() {}
    }

    public static class Random extends SecureRandomSpi {
        @Override protected void engineSetSeed(byte[] seed) {}
        @Override protected void engineNextBytes(byte[] bytes) {
            Arrays.fill(bytes, (byte) 7);
        }
        @Override protected byte[] engineGenerateSeed(int numBytes) {
            byte[] seed = new byte[numBytes];
            Arrays.fill(seed, (byte) 7);
            return seed;
        }
    }

    public static class Signs extends SignatureSpi {
        @Override protected void engineInitVerify(PublicKey key) {}
        @Override protected void engineInitSign(PrivateKey key) {}
        @Override protected void engineUpdate(byte b) {}
        @Override protected void engineUpdate(byte[] b, int offset, int len) {}
        @Override protected byte[] engineSign() {
            return new byte[1];
        }
        @Override protected boolean engineVerify(byte[] signature) {
            return true;
        }
        @Override protected void engineSetParameter(String param, Object value) {}
        @Override protected Object engineGetParameter(String param) {
            return null;
        }
    }

    public static class Scope extends java.security.IdentityScope {
        public Scope() throws Exception {
            super("scope");
        }
        static void setSystemScope(Scope scope) {
            java.security.IdentityScope.setSystemScope(scope);
        }
        @Override public int size() {
            return 0;
        }
        @Override public java.security.Identity getIdentity(String name) {
            return null;
        }
        @Override public java.security.Identity getIdentity(PublicKey key) {
            return null;
        }
        @Override public void addIdentity(java.security.Identity identity) {}
        @Override public void removeIdentity(java.security.Identity identity) {}
        @Override public java.util.Enumeration<java.security.Identity> identities() {
            return Collections.emptyEnumeration();
        }
        @Override public String toString() {
            return "its own";
        }
    }

    public static class SeesToo extends javax.crypto.KeyGeneratorSpi {
        @Override protected void engineInit(SecureRandom random) {}
        @Override protected void engineInit(AlgorithmParameterSpec params, SecureRandom random) {}
        @Override protected void engineInit(int keysize, SecureRandom random) {
            Sees.seen.set(random);
        }
        @Override protected javax.crypto.SecretKey engineGenerateKey() {
            return null;
        }
    }

    public static class Sees extends CipherSpi {
        static final ThreadLocal<SecureRandom> seen = new ThreadLocal<>();

        @Override protected void engineSetMode(String mode) {}
        @Override protected void engineSetPadding(String padding) {}
        @Override protected int engineGetBlockSize() {
            return 1;
        }
        @Override protected int engineGetOutputSize(int inputLen) {
            return inputLen;
        }
        @Override protected byte[] engineGetIV() {
            return null;
        }
        @Override protected AlgorithmParameters engineGetParameters() {
            return null;
        }
        @Override protected void engineInit(int opmode, Key key, SecureRandom random) {
            seen.set(random);
        }
        @Override protected void engineInit(int opmode, Key key, AlgorithmParameterSpec params, SecureRandom random) {}
        @Override protected void engineInit(int opmode, Key key, AlgorithmParameters params, SecureRandom random) {}
        @Override protected byte[] engineUpdate(byte[] input, int offset, int len) {
            return input;
        }
        @Override protected int engineUpdate(byte[] input, int offset, int len, byte[] output, int outputOffset) {
            return len;
        }
        @Override protected byte[] engineDoFinal(byte[] input, int offset, int len) {
            return input;
        }
        @Override protected int engineDoFinal(byte[] input, int offset, int len, byte[] output, int outputOffset) {
            return len;
        }
    }
}
