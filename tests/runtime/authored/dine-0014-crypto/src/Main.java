// SPDX-License-Identifier: MIT
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.AlgorithmParameters;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.TreeSet;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class Main {
    static final byte[] TEXT = "attack at dawn".getBytes();

    public static void main(String[] args) throws Exception {
        for (Provider provider : Security.getProviders()) System.out.println("provider " + provider.getName());
        System.out.println("SHA-256 " + hex(MessageDigest.getInstance("SHA-256").digest("abc".getBytes())));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("Jefe".getBytes(), "HmacSHA256"));
        System.out.println("HmacSHA256 " + hex(mac.doFinal("what do ya want for nothing?".getBytes())));
        parameters();
        signatures();
        agreement();
        keyStores();
        byte[] a = new byte[16], b = new byte[16];
        new SecureRandom().nextBytes(a);
        SecureRandom.getInstance("SHA1PRNG").nextBytes(b);
        System.out.println("random differs: " + !Arrays.equals(a, b));
        left("KEM", "KDF", "Hpke");
        left("TrustManagerFactory", "KeyManagerFactory");
    }

    static void parameters() throws Exception {
        SecretKey key = new SecretKeySpec(new byte[16], "AES");
        for (String name : new String[] {"AES/GCM/NoPadding", "AES/CBC/PKCS5Padding", "AES/CTR/NoPadding"}) {
            Cipher cipher = Cipher.getInstance(name);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] sealed = cipher.doFinal(TEXT);
            AlgorithmParameters parameters = cipher.getParameters();
            byte[] iv = name.contains("GCM") ? parameters.getParameterSpec(GCMParameterSpec.class).getIV()
                    : parameters.getParameterSpec(IvParameterSpec.class).getIV();
            AlgorithmParameters copy = AlgorithmParameters.getInstance(parameters.getAlgorithm());
            copy.init(parameters.getEncoded());
            Cipher back = Cipher.getInstance(name);
            back.init(Cipher.DECRYPT_MODE, key, copy);
            System.out.println(name + " " + parameters.getAlgorithm() + " " + Arrays.equals(iv, cipher.getIV()) + " "
                    + new String(back.doFinal(sealed)));
            if (name.contains("GCM")) {
                sealed[0] ^= 1;
                back.init(Cipher.DECRYPT_MODE, key, copy);
                try {
                    System.out.println("changed text opened: " + new String(back.doFinal(sealed)));
                } catch (AEADBadTagException e) {
                    System.out.println("changed text refused");
                }
            }
        }
    }

    static void signatures() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        sign("SHA256withECDSA", ec.generateKeyPair());
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(1024);
        KeyPair pair = rsa.generateKeyPair();
        sign("SHA256withRSA", pair);
        sign("SHA256withRSA/PSS", pair);
        for (String name : new String[] {"RSA/ECB/PKCS1Padding", "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"}) {
            Cipher cipher = Cipher.getInstance(name);
            cipher.init(Cipher.ENCRYPT_MODE, pair.getPublic());
            byte[] sealed = cipher.doFinal(TEXT);
            cipher.init(Cipher.DECRYPT_MODE, pair.getPrivate());
            System.out.println(name + " " + new String(cipher.doFinal(sealed)));
        }
    }

    static void sign(String name, KeyPair pair) throws Exception {
        Signature signature = Signature.getInstance(name);
        signature.initSign(pair.getPrivate());
        signature.update(TEXT);
        byte[] signed = signature.sign();
        signature.initVerify(pair.getPublic());
        signature.update(TEXT);
        boolean good = signature.verify(signed);
        signature.update(TEXT, 1, TEXT.length - 1);
        System.out.println(name + " good " + good + ", other text " + signature.verify(signed));
    }

    static void agreement() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair one = generator.generateKeyPair(), two = generator.generateKeyPair();
        byte[][] secrets = new byte[2][];
        for (int i = 0; i < 2; i++) {
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(i == 0 ? one.getPrivate() : two.getPrivate());
            agreement.doPhase(i == 0 ? two.getPublic() : one.getPublic(), true);
            secrets[i] = agreement.generateSecret();
        }
        System.out.println("ECDH agrees: " + Arrays.equals(secrets[0], secrets[1]));
    }

    static void keyStores() throws Exception {
        char[] password = "secret".toCharArray();
        KeyStore store = KeyStore.getInstance("BKS");
        store.load(null, null);
        store.setKeyEntry("key", new SecretKeySpec(TEXT, "AES"), password, null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.store(out, password);
        String wrong = "opened";
        try {
            KeyStore.getInstance("BKS").load(new ByteArrayInputStream(out.toByteArray()), "wrong".toCharArray());
        } catch (IOException e) {
            wrong = "refused";
        }
        store = KeyStore.getInstance("BKS");
        store.load(new ByteArrayInputStream(out.toByteArray()), password);
        System.out.println("BKS " + new String(store.getKey("key", password).getEncoded()) + ", wrong password " + wrong);
        System.out.println("default type " + KeyStore.getDefaultType());
    }

    static void left(String... types) {
        for (String type : types) {
            TreeSet<String> names = new TreeSet<>();
            for (Provider provider : Security.getProviders()) {
                for (Provider.Service service : provider.getServices()) {
                    if (service.getType().equals(type)) names.add(service.getAlgorithm());
                }
            }
            System.out.println(type + " " + names);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format("%02x", b));
        return out.toString();
    }
}
