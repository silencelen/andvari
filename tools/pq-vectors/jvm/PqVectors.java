import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.agreement.X25519Agreement;
import org.bouncycastle.crypto.digests.SHAKEDigest;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters;
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;

/**
 * Cross-engine ML-KEM-768 and X25519 vectors on the JVM, outside the product build.
 *
 * Compiled with plain javac against a Bouncy Castle provider jar, bcprov-jdk18on 1.87 or later
 * (ML-KEM as FIPS 203 has it, in org.bouncycastle.crypto.kems / .params / .generators):
 *
 *   javac -cp bcprov.jar -d out tools/pq-vectors/jvm/PqVectors.java
 *   java -cp out:bcprov.jar PqVectors emit spec/test-vectors/ml-kem-768.json
 *   java -cp out:bcprov.jar PqVectors check spec/test-vectors/ml-kem-768.json
 *   java -cp out:bcprov.jar:lazysodium.jar:jna.jar:... PqVectors check-lazysodium FILE
 *
 * "emit" computes every expected value with Bouncy Castle and writes the file; it first
 * checks Bouncy Castle against the accumulated known answers, so a file is never written
 * from an engine that misses them. "check" grades Bouncy Castle against a file; and
 * "check-lazysodium" grades the X25519 rows through the libsodium that lazysodium loads.
 * Each check prints one line, "engine version: N/N identical", and exits non-zero on any
 * difference.
 */
public final class PqVectors {

    static final MLKEMParameters P = MLKEMParameters.ml_kem_768;
    static final int SEED = 64, MSG = 32, EK = 1184, DK = 2400, CT = 1088, SS = 32;

    /** Known answers of the accumulated test over a SHAKE128 stream (see the file's sources). */
    static final long[] ACC_N = {100, 10000};
    static final String[] ACC_HASH = {
        "1114b1b6699ed191734fa339376afa7e285c9e6acf6ff0177d346696ce564415",
        "8a518cc63da366322a8e7a818c7a0d63483cb3528d34a4cf42f35d5ad73f22fc",
    };

    /** RFC 7748 section 6.1. */
    static final String RFC_A_SK = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a";
    static final String RFC_A_PK = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a";
    static final String RFC_B_SK = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb";
    static final String RFC_B_PK = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f";
    static final String RFC_K = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742";

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: PqVectors emit|check|check-lazysodium FILE");
            System.exit(2);
        }
        Path file = Path.of(args[1]);
        switch (args[0]) {
            case "emit" -> emit(file);
            case "check" -> System.exit(checkBc(file) ? 0 : 1);
            case "check-lazysodium" -> System.exit(checkLazysodium(file) ? 0 : 1);
            default -> {
                System.err.println("unknown mode " + args[0]);
                System.exit(2);
            }
        }
    }

    // ----- Bouncy Castle primitives -----

    static MLKEMPrivateKeyParameters keyFromSeed(byte[] seed) {
        return new MLKEMPrivateKeyParameters(P, seed);
    }

    static byte[][] encaps(MLKEMPrivateKeyParameters dk, byte[] m) {
        SecretWithEncapsulation s = new MLKEMGenerator(null)
            .internalGenerateEncapsulated(dk.getPublicKeyParameters(), m);
        return new byte[][] {s.getEncapsulation(), s.getSecret()};
    }

    static byte[] decaps(MLKEMPrivateKeyParameters dk, byte[] ct) {
        return new MLKEMExtractor(dk).extractSecret(ct);
    }

    static byte[] x25519Base(byte[] sk) {
        return new X25519PrivateKeyParameters(sk, 0).generatePublicKey().getEncoded();
    }

    static byte[] x25519(byte[] sk, byte[] pk) {
        X25519Agreement a = new X25519Agreement();
        a.init(new X25519PrivateKeyParameters(sk, 0));
        byte[] out = new byte[32];
        a.calculateAgreement(new X25519PublicKeyParameters(pk, 0), out, 0);
        return out;
    }

    /** J(z || c) of FIPS 203: SHAKE256, 32 bytes. The value an invalid ciphertext must give. */
    static byte[] implicitRejection(byte[] seed, byte[] ct) {
        SHAKEDigest j = new SHAKEDigest(256);
        j.update(seed, 32, 32);
        j.update(ct, 0, ct.length);
        byte[] out = new byte[32];
        j.doFinal(out, 0, 32);
        return out;
    }

    static String accumulated(long n) {
        SHAKEDigest s = new SHAKEDigest(128);
        SHAKEDigest o = new SHAKEDigest(128);
        byte[] seed = new byte[SEED], msg = new byte[MSG], ct1 = new byte[CT];
        for (long i = 0; i < n; i++) {
            s.doOutput(seed, 0, SEED);
            MLKEMPrivateKeyParameters dk = keyFromSeed(seed);
            byte[] ek = dk.getPublicKey();
            o.update(ek, 0, ek.length);
            s.doOutput(msg, 0, MSG);
            byte[][] cs = encaps(dk, msg);
            o.update(cs[0], 0, cs[0].length);
            o.update(cs[1], 0, cs[1].length);
            if (!Arrays.equals(decaps(dk, cs[0]), cs[1])) throw new IllegalStateException("decaps differs at " + i);
            s.doOutput(ct1, 0, CT);
            byte[] k1 = decaps(dk, ct1);
            o.update(k1, 0, k1.length);
        }
        byte[] out = new byte[32];
        o.doFinal(out, 0, 32);
        return hex(out);
    }

    static String bcVersion() {
        String v = MLKEMParameters.class.getPackage().getImplementationVersion();
        if (v != null) return v;
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(
                Path.of(MLKEMParameters.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toFile())) {
            v = jar.getManifest().getMainAttributes().getValue("Bundle-Version");
        } catch (Exception e) {
            v = null;
        }
        return v != null ? v : "unknown";
    }

    // ----- emit -----

    static void emit(Path file) throws Exception {
        for (int i = 0; i < ACC_N.length; i++) {
            String got = accumulated(ACC_N[i]);
            if (!got.equals(ACC_HASH[i])) {
                System.err.println("Bouncy Castle misses the accumulated answer for " + ACC_N[i] + ": " + got);
                System.exit(1);
            }
        }
        // The first four iterations of the accumulated stream, then two fixed edge inputs.
        List<byte[][]> inputs = new ArrayList<>(); // {seed, m, foreign ct}
        List<String> names = new ArrayList<>();
        SHAKEDigest s = new SHAKEDigest(128);
        for (int i = 0; i < 4; i++) {
            byte[] seed = new byte[SEED], m = new byte[MSG], ct1 = new byte[CT];
            s.doOutput(seed, 0, SEED);
            s.doOutput(m, 0, MSG);
            s.doOutput(ct1, 0, CT);
            inputs.add(new byte[][] {seed, m, ct1});
            names.add("stream-" + i);
        }
        inputs.add(new byte[][] {filled(SEED, 0x00), filled(MSG, 0x00), filled(CT, 0x00)});
        names.add("all-zero");
        inputs.add(new byte[][] {filled(SEED, 0xff), filled(MSG, 0xff), filled(CT, 0xff)});
        names.add("all-ff");

        StringBuilder b = new StringBuilder();
        b.append("{\n");
        b.append("  \"about\": ").append(q("ML-KEM-768 (FIPS 203) and X25519 results that every engine must reproduce byte for byte. Hex throughout. seed is d || z (64 bytes); m is the 32-byte encapsulation randomness; dk is the 2400-byte decapsulation key of FIPS 203; ss is the 32-byte shared key.")).append(",\n");
        b.append("  \"sources\": [\n");
        b.append("    ").append(q("accumulated: the known answers of the Go standard library test crypto/mlkem TestAccumulated (the C2SP CCTV accumulated vectors for ML-KEM-768), which tie every engine to FIPS 203 independently of this file.")).append(",\n");
        b.append("    ").append(q("cases: inputs are the first four iterations of the same SHAKE128 stream and two fixed edge inputs; outputs computed by Bouncy Castle " + bcVersion() + " after it reproduced both accumulated answers.")).append(",\n");
        b.append("    ").append(q("rejections: each ss also equals J(z || ct) = SHAKE256(z || ct, 32), the implicit-rejection value of FIPS 203.")).append(",\n");
        b.append("    ").append(q("x25519.rfc7748: RFC 7748 section 6.1."));
        b.append("\n  ],\n");

        b.append("  \"accumulated\": {\n");
        b.append("    \"about\": ").append(q("s = SHAKE128 of the empty input, read as a stream; o = a SHAKE128 accumulator. Each iteration: seed = 64 bytes of s; (ek, dk) = KeyGen(seed); absorb ek in o; m = 32 bytes of s; (ss, ct) = Encaps(ek, m); absorb ct then ss; Decaps(dk, ct) must equal ss; ct1 = 1088 bytes of s; absorb Decaps(dk, ct1). hash = the first 32 bytes of o.")).append(",\n");
        b.append("    \"rows\": [\n");
        for (int i = 0; i < ACC_N.length; i++) {
            b.append("      {\"iterations\": ").append(ACC_N[i]).append(", \"hash\": ").append(q(ACC_HASH[i])).append("}");
            b.append(i + 1 < ACC_N.length ? ",\n" : "\n");
        }
        b.append("    ]\n  },\n");

        b.append("  \"cases\": [\n");
        for (int i = 0; i < inputs.size(); i++) {
            byte[] seed = inputs.get(i)[0], m = inputs.get(i)[1], foreign = inputs.get(i)[2];
            MLKEMPrivateKeyParameters dk = keyFromSeed(seed);
            byte[] ek = dk.getPublicKey();
            byte[] dkBytes = dk.getEncoded();
            if (ek.length != EK || dkBytes.length != DK) throw new IllegalStateException("unexpected key sizes");
            byte[][] cs = encaps(dk, m);
            byte[] flipFirst = cs[0].clone();
            flipFirst[0] ^= 0x01;
            byte[] flipLast = cs[0].clone();
            flipLast[CT - 1] ^= (byte) 0x80;
            byte[][] rej = {flipFirst, flipLast, foreign};
            String[] rejNames = {"ct with bit 0 of byte 0 flipped", "ct with bit 7 of byte 1087 flipped", "foreign ct"};
            b.append("    {\n");
            b.append("      \"name\": ").append(q(names.get(i))).append(",\n");
            b.append("      \"seed\": ").append(q(hex(seed))).append(",\n");
            b.append("      \"ek\": ").append(q(hex(ek))).append(",\n");
            b.append("      \"dk\": ").append(q(hex(dkBytes))).append(",\n");
            b.append("      \"m\": ").append(q(hex(m))).append(",\n");
            b.append("      \"ct\": ").append(q(hex(cs[0]))).append(",\n");
            b.append("      \"ss\": ").append(q(hex(cs[1]))).append(",\n");
            b.append("      \"rejections\": [\n");
            for (int r = 0; r < rej.length; r++) {
                byte[] k = decaps(dk, rej[r]);
                if (!Arrays.equals(k, implicitRejection(seed, rej[r]))) throw new IllegalStateException("rejection differs from J");
                b.append("        {\"name\": ").append(q(rejNames[r])).append(", \"ct\": ").append(q(hex(rej[r])))
                    .append(", \"ss\": ").append(q(hex(k))).append("}").append(r + 1 < rej.length ? ",\n" : "\n");
            }
            b.append("      ]\n");
            b.append("    }").append(i + 1 < inputs.size() ? ",\n" : "\n");
        }
        b.append("  ],\n");

        appendRefusals(b, inputs.get(0)[0], inputs.get(0)[1], names.get(0));

        b.append("  \"x25519\": {\n");
        b.append("    \"about\": ").append(q("X25519 (RFC 7748) on the same seeds: aSk = seed[0..32), bSk = seed[32..64); aPk and bPk from the base point; k = X25519(aSk, bPk), which must also equal X25519(bSk, aPk).")).append(",\n");
        b.append("    \"rfc7748\": {\"aSk\": ").append(q(RFC_A_SK)).append(", \"aPk\": ").append(q(RFC_A_PK))
            .append(", \"bSk\": ").append(q(RFC_B_SK)).append(", \"bPk\": ").append(q(RFC_B_PK)).append(", \"k\": ").append(q(RFC_K)).append("},\n");
        b.append("    \"rows\": [\n");
        for (int i = 0; i < inputs.size(); i++) {
            byte[] seed = inputs.get(i)[0];
            byte[] aSk = Arrays.copyOfRange(seed, 0, 32), bSk = Arrays.copyOfRange(seed, 32, 64);
            byte[] aPk = x25519Base(aSk), bPk = x25519Base(bSk);
            byte[] k = x25519(aSk, bPk);
            if (!Arrays.equals(k, x25519(bSk, aPk))) throw new IllegalStateException("x25519 not symmetric");
            b.append("      {\"name\": ").append(q(names.get(i))).append(", \"aPk\": ").append(q(hex(aPk)))
                .append(", \"bPk\": ").append(q(hex(bPk))).append(", \"k\": ").append(q(hex(k))).append("}")
                .append(i + 1 < inputs.size() ? ",\n" : "\n");
        }
        b.append("    ]\n  },\n");
        b.append("  \"combiner\": []\n");
        b.append("}\n");
        Files.writeString(file, b.toString(), StandardCharsets.UTF_8);
        System.out.println("wrote " + file);
    }

    /** Points of small order (u coordinates, RFC 7748 encoding): any scalar gives the all-zero result. */
    static final String[][] LOW_ORDER = {
        {"u = 0", "0000000000000000000000000000000000000000000000000000000000000000"},
        {"u = 1", "0100000000000000000000000000000000000000000000000000000000000000"},
        {"point of order 8", "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800"},
        {"other point of order 8", "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157"},
        {"u = p - 1", "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"},
        {"u = p", "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"},
        {"u = p + 1", "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"},
    };

    static void appendRefusals(StringBuilder b, byte[] seed, byte[] m, String caseName) {
        MLKEMPrivateKeyParameters dk = keyFromSeed(seed);
        byte[] ek = dk.getPublicKey();
        byte[] dkBytes = dk.getEncoded();
        byte[] ct = encaps(dk, m)[0];

        // The first coefficient of t-hat is the low 12 bits of bytes 0..1: set it to q = 3329.
        byte[] ekFirst = ek.clone();
        ekFirst[0] = (byte) 0x01;
        ekFirst[1] = (byte) ((ekFirst[1] & 0xf0) | 0x0d);
        // The last coefficient (768th) is the high 12 bits of bytes 1150..1151: set it to 4095.
        byte[] ekLast = ek.clone();
        ekLast[1150] = (byte) (ekLast[1150] | 0xf0);
        ekLast[1151] = (byte) 0xff;
        // dk = dkPKE (1152) || ek (1184) || H(ek) (32) || z (32): a wrong H(ek) fails the FIPS 203 hash check.
        byte[] dkHash = dkBytes.clone();
        dkHash[2336] ^= 0x01;

        List<String> rows = new ArrayList<>();
        rows.add(row("ek coefficient 0 equals q (3329)", "encaps", caseName, "ek", ekFirst));
        rows.add(row("ek last coefficient equals 4095", "encaps", caseName, "ek", ekLast));
        rows.add(row("ek of 1183 bytes", "encaps", caseName, "ek", Arrays.copyOf(ek, EK - 1)));
        rows.add(row("ek of 1185 bytes", "encaps", caseName, "ek", Arrays.copyOf(ek, EK + 1)));
        rows.add(row("m of 31 bytes", "encaps", caseName, "m", Arrays.copyOf(m, MSG - 1)));
        rows.add(row("m of 33 bytes", "encaps", caseName, "m", Arrays.copyOf(m, MSG + 1)));
        rows.add(row("ct of 1087 bytes", "decaps", caseName, "ct", Arrays.copyOf(ct, CT - 1)));
        rows.add(row("ct of 1089 bytes", "decaps", caseName, "ct", Arrays.copyOf(ct, CT + 1)));
        rows.add(row("dk of 2399 bytes", "decaps", caseName, "dk", Arrays.copyOf(dkBytes, DK - 1)));
        rows.add(row("dk of 2401 bytes", "decaps", caseName, "dk", Arrays.copyOf(dkBytes, DK + 1)));
        rows.add(row("dk whose H(ek) does not match its ek", "decaps", caseName, "dk", dkHash));
        rows.add("        {\"name\": " + q("seed of 63 bytes") + ", \"op\": \"keygen\", \"seed\": " + q(hex(Arrays.copyOf(seed, SEED - 1))) + ", \"expect\": \"refused\"}");
        rows.add("        {\"name\": " + q("seed of 65 bytes") + ", \"op\": \"keygen\", \"seed\": " + q(hex(Arrays.copyOf(seed, SEED + 1))) + ", \"expect\": \"refused\"}");

        byte[] aSk = Arrays.copyOfRange(seed, 0, 32);
        List<String> xRows = new ArrayList<>();
        for (String[] p : LOW_ORDER) {
            byte[] raw = new byte[32];
            org.bouncycastle.math.ec.rfc7748.X25519.scalarMult(aSk, 0, unhex(p[1]), 0, raw, 0);
            if (!Arrays.equals(raw, new byte[32])) throw new IllegalStateException(p[0] + " is not of small order");
            xRows.add("        {\"name\": " + q(p[0]) + ", \"sk\": " + q(hex(aSk)) + ", \"pk\": " + q(p[1]) + ", \"expect\": \"refused\"}");
        }

        b.append("  \"refusals\": {\n");
        b.append("    \"about\": ").append(q("Inputs every engine must refuse (an error, no value). mlkem rows take the named case's inputs with one input replaced: encaps uses the case's ek and m, decaps the case's dk and ct. The ek rows fail the FIPS 203 modulus check (section 7.2), the dk row its hash check (section 7.3); the length rows are the input checks of both. A tampered ct of the right length is not refused: see each case's rejections. x25519 rows are points of small order, whose result is all zero (RFC 7748 section 6.1).")).append(",\n");
        b.append("    \"mlkem\": [\n").append(String.join(",\n", rows)).append("\n    ],\n");
        b.append("    \"x25519\": [\n").append(String.join(",\n", xRows)).append("\n    ]\n");
        b.append("  },\n");
    }

    static String row(String name, String op, String caseName, String field, byte[] value) {
        return "        {\"name\": " + q(name) + ", \"op\": " + q(op) + ", \"case\": " + q(caseName) + ", " + q(field) + ": " + q(hex(value)) + ", \"expect\": \"refused\"}";
    }

    /** Runs one refusal row; true when the engine refused it. */
    interface Attempt { void run() throws Exception; }

    static boolean refused(Attempt a) {
        try {
            a.run();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    static void refusalRows(Map<String, Object> v, Tally t, KemOps kem, Mult mult) {
        Map<String, Map<String, Object>> cases = new LinkedHashMap<>();
        for (Object o : list(v.get("cases"))) cases.put((String) map(o).get("name"), map(o));
        Map<String, Object> rf = map(v.get("refusals"));
        if (kem != null) {
            for (Object o : list(rf.get("mlkem"))) {
                Map<String, Object> r = map(o);
                Map<String, Object> c = cases.get((String) r.get("case"));
                String op = (String) r.get("op");
                byte[] in1, in2;
                Attempt a;
                switch (op) {
                    case "keygen" -> a = () -> kem.keygen(unhex((String) r.get("seed")));
                    case "encaps" -> {
                        in1 = unhex((String) r.getOrDefault("ek", c.get("ek")));
                        in2 = unhex((String) r.getOrDefault("m", c.get("m")));
                        final byte[] ek = in1, m = in2;
                        a = () -> kem.encaps(ek, m);
                    }
                    case "decaps" -> {
                        in1 = unhex((String) r.getOrDefault("dk", c.get("dk")));
                        in2 = unhex((String) r.getOrDefault("ct", c.get("ct")));
                        final byte[] dk = in1, ct = in2;
                        a = () -> kem.decaps(dk, ct);
                    }
                    default -> throw new IllegalArgumentException("unknown op " + op);
                }
                t.refusal("refusal " + r.get("name"), refused(a));
            }
        }
        if (mult != null) {
            for (Object o : list(rf.get("x25519"))) {
                Map<String, Object> r = map(o);
                byte[] sk = unhex((String) r.get("sk")), pk = unhex((String) r.get("pk"));
                t.refusal("refusal x25519 " + r.get("name"), refused(() -> mult.apply(sk, pk)));
            }
        }
    }

    interface KemOps {
        void keygen(byte[] seed) throws Exception;
        void encaps(byte[] ek, byte[] m) throws Exception;
        void decaps(byte[] dk, byte[] ct) throws Exception;
    }

    static final KemOps BC_KEM = new KemOps() {
        public void keygen(byte[] seed) {
            keyFromSeed(seed);
        }
        public void encaps(byte[] ek, byte[] m) {
            new MLKEMGenerator(null).internalGenerateEncapsulated(
                new org.bouncycastle.crypto.params.MLKEMPublicKeyParameters(P, ek), m);
        }
        public void decaps(byte[] dk, byte[] ct) {
            new MLKEMExtractor(new MLKEMPrivateKeyParameters(P, dk)).extractSecret(ct);
        }
    };

    /** The FIPS 203 modulus check (section 7.2): every 12-bit coefficient of t-hat is below q. */
    static boolean ekModulusOk(byte[] ek) {
        for (int i = 0; i + 3 <= EK - 32; i += 3) {
            int c0 = (ek[i] & 0xff) | ((ek[i + 1] & 0x0f) << 8);
            int c1 = ((ek[i + 1] & 0xff) >> 4) | ((ek[i + 2] & 0xff) << 4);
            if (c0 >= 3329 || c1 >= 3329) return false;
        }
        return true;
    }

    /**
     * The input checks of FIPS 203 sections 7.1 to 7.3, made before the engine is called: the
     * lengths, the ek modulus check and the dk hash check (H(ek) inside dk).
     */
    static KemOps withInputChecks(KemOps kem) {
        return new KemOps() {
            public void keygen(byte[] seed) throws Exception {
                if (seed.length != SEED) throw new IllegalArgumentException("seed length");
                kem.keygen(seed);
            }
            public void encaps(byte[] ek, byte[] m) throws Exception {
                if (ek.length != EK || !ekModulusOk(ek)) throw new IllegalArgumentException("ek refused");
                if (m.length != MSG) throw new IllegalArgumentException("m length");
                kem.encaps(ek, m);
            }
            public void decaps(byte[] dk, byte[] ct) throws Exception {
                if (ct.length != CT) throw new IllegalArgumentException("ct length");
                if (dk.length != DK) throw new IllegalArgumentException("dk length");
                org.bouncycastle.crypto.digests.SHA3Digest h = new org.bouncycastle.crypto.digests.SHA3Digest(256);
                h.update(dk, 1152, EK);
                byte[] got = new byte[32];
                h.doFinal(got, 0);
                if (!Arrays.equals(got, Arrays.copyOfRange(dk, 1152 + EK, 1152 + EK + 32))) {
                    throw new IllegalArgumentException("dk hash check");
                }
                kem.decaps(dk, ct);
            }
        };
    }

    // ----- check -----

    static final class Tally {
        int ok, total;
        final List<String> misses = new ArrayList<>();
        void eq(String what, byte[] got, String want) {
            total++;
            if (hex(got).equals(want)) ok++; else misses.add(what);
        }
        void refusal(String what, boolean refused) {
            total++;
            if (refused) ok++; else misses.add(what + " (accepted)");
        }
    }

    static boolean checkBc(Path file) throws Exception {
        Map<String, Object> v = vectors(file);
        Tally t = new Tally();
        for (Object o : list(map(v.get("accumulated")).get("rows"))) {
            Map<String, Object> r = map(o);
            long n = ((Number) r.get("iterations")).longValue();
            t.eq("accumulated " + n, unhex(accumulated(n)), (String) r.get("hash"));
        }
        for (Object o : list(v.get("cases"))) {
            Map<String, Object> c = map(o);
            String name = (String) c.get("name");
            byte[] seed = unhex((String) c.get("seed"));
            MLKEMPrivateKeyParameters own = keyFromSeed(seed);
            t.eq(name + " ek", own.getPublicKey(), (String) c.get("ek"));
            t.eq(name + " dk", own.getEncoded(), (String) c.get("dk"));
            // Seed order: the seed-form key keeps d || z as given, the key pair generator
            // called with d and z apart gives the same dk, and dk ends with z.
            t.eq(name + " seed form keeps d || z", own.getSeed(), (String) c.get("seed"));
            MLKEMKeyPairGenerator gen = new MLKEMKeyPairGenerator();
            // BC 1.87 has no public (d, z) entry: its generator draws d then z from the random it is given.
            final byte[] feed = seed.clone();
            java.security.SecureRandom fixed = new java.security.SecureRandom() {
                int at = 0;
                @Override public void nextBytes(byte[] b) { System.arraycopy(feed, at, b, 0, b.length); at += b.length; }
            };
            gen.init(new MLKEMKeyGenerationParameters(fixed, P));
            byte[] dApart = ((MLKEMPrivateKeyParameters) gen.generateKeyPair().getPrivate())
                .getParametersWithFormat(MLKEMPrivateKeyParameters.EXPANDED_KEY).getEncoded();
            t.eq(name + " dk from d and z apart", dApart, (String) c.get("dk"));
            t.eq(name + " dk ends with z", Arrays.copyOfRange(own.getEncoded(), DK - 32, DK),
                ((String) c.get("seed")).substring(64));
            // Encapsulate to the file's ek and decapsulate with the file's dk, so the check
            // also proves that keys written by another engine are read the same way.
            MLKEMPrivateKeyParameters dk = new MLKEMPrivateKeyParameters(P, unhex((String) c.get("dk")));
            byte[][] cs = encaps(dk, unhex((String) c.get("m")));
            t.eq(name + " ct", cs[0], (String) c.get("ct"));
            t.eq(name + " ss", cs[1], (String) c.get("ss"));
            t.eq(name + " decaps", decaps(dk, unhex((String) c.get("ct"))), (String) c.get("ss"));
            for (Object ro : list(c.get("rejections"))) {
                Map<String, Object> r = map(ro);
                byte[] ct = unhex((String) r.get("ct"));
                t.eq(name + " " + r.get("name"), decaps(dk, ct), (String) r.get("ss"));
                t.eq(name + " " + r.get("name") + " = J(z || ct)", implicitRejection(seed, ct), (String) r.get("ss"));
            }
        }
        x25519Rows(v, t, PqVectors::x25519Base, PqVectors::x25519);
        refusalRows(v, t, null, PqVectors::x25519);
        Tally raw = new Tally(), checked = new Tally();
        refusalRows(v, raw, BC_KEM, null);
        refusalRows(v, checked, withInputChecks(BC_KEM), null);
        String engine = "Bouncy Castle " + bcVersion();
        int total = t.total + raw.total;
        System.out.println(engine + ": " + (t.ok + raw.ok) + "/" + total + " identical");
        for (String m : t.misses) System.out.println("  differs: " + m);
        System.out.println(engine + " with the input checks: " + (t.ok + checked.ok) + "/" + total + " identical");
        for (String m : raw.misses) System.out.println("  left to the input checks: " + m);
        for (String m : checked.misses) System.out.println("  differs even with the input checks: " + m);
        return t.ok == t.total && checked.ok == checked.total;
    }

    interface Base { byte[] apply(byte[] sk) throws Exception; }
    interface Mult { byte[] apply(byte[] sk, byte[] pk) throws Exception; }

    static void x25519Rows(Map<String, Object> v, Tally t, Base base, Mult mult) throws Exception {
        Map<String, Object> x = map(v.get("x25519"));
        Map<String, Object> rfc = map(x.get("rfc7748"));
        byte[] aSk = unhex((String) rfc.get("aSk")), bSk = unhex((String) rfc.get("bSk"));
        t.eq("x25519 rfc7748 aPk", base.apply(aSk), (String) rfc.get("aPk"));
        t.eq("x25519 rfc7748 bPk", base.apply(bSk), (String) rfc.get("bPk"));
        t.eq("x25519 rfc7748 k by a", mult.apply(aSk, unhex((String) rfc.get("bPk"))), (String) rfc.get("k"));
        t.eq("x25519 rfc7748 k by b", mult.apply(bSk, unhex((String) rfc.get("aPk"))), (String) rfc.get("k"));
        Map<String, byte[]> seeds = new LinkedHashMap<>();
        for (Object o : list(v.get("cases"))) seeds.put((String) map(o).get("name"), unhex((String) map(o).get("seed")));
        for (Object o : list(x.get("rows"))) {
            Map<String, Object> r = map(o);
            String name = (String) r.get("name");
            byte[] seed = seeds.get(name);
            byte[] a = Arrays.copyOfRange(seed, 0, 32), b = Arrays.copyOfRange(seed, 32, 64);
            t.eq("x25519 " + name + " aPk", base.apply(a), (String) r.get("aPk"));
            t.eq("x25519 " + name + " bPk", base.apply(b), (String) r.get("bPk"));
            t.eq("x25519 " + name + " k by a", mult.apply(a, unhex((String) r.get("bPk"))), (String) r.get("k"));
            t.eq("x25519 " + name + " k by b", mult.apply(b, unhex((String) r.get("aPk"))), (String) r.get("k"));
        }
    }

    static boolean checkLazysodium(Path file) throws Exception {
        Map<String, Object> v = vectors(file);
        Object sodium = Class.forName("com.goterl.lazysodium.SodiumJava").getConstructor().newInstance();
        Method base = sodium.getClass().getMethod("crypto_scalarmult_base", byte[].class, byte[].class);
        Method mult = sodium.getClass().getMethod("crypto_scalarmult", byte[].class, byte[].class, byte[].class);
        Tally t = new Tally();
        Mult m = (sk, pk) -> {
            byte[] out = new byte[32];
            if ((int) mult.invoke(sodium, out, sk, pk) != 0) throw new IllegalStateException("scalarmult refused");
            return out;
        };
        x25519Rows(v, t, sk -> {
            byte[] out = new byte[32];
            if ((int) base.invoke(sodium, out, sk) != 0) throw new IllegalStateException("scalarmult_base refused");
            return out;
        }, m);
        refusalRows(v, t, null, m);
        String jar = Path.of(sodium.getClass().getProtectionDomain().getCodeSource().getLocation().toURI())
            .getFileName().toString();
        return report("libsodium through " + jar.replace(".jar", "") + " (X25519 only)", t);
    }

    static boolean report(String engine, Tally t) {
        System.out.println(engine + ": " + t.ok + "/" + t.total + " identical");
        for (String m : t.misses) System.out.println("  differs: " + m);
        return t.ok == t.total;
    }

    // ----- small helpers -----

    static byte[] filled(int n, int value) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) value);
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    static byte[] unhex(String s) {
        if (s.length() % 2 != 0) throw new IllegalArgumentException("odd hex");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\');
            b.append(c);
        }
        return b.append('"').toString();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) { return (Map<String, Object>) o; }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) { return (List<Object>) o; }

    static Map<String, Object> vectors(Path file) throws Exception {
        return map(new Json(Files.readString(file, StandardCharsets.UTF_8)).value());
    }

    /** A strict reader for the plain JSON this tool writes: objects, arrays, strings, integers. */
    static final class Json {
        final String s;
        int i;
        Json(String s) { this.s = s; }

        Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (c == '-' || Character.isDigit(c)) return number();
            throw new IllegalArgumentException("unexpected " + c + " at " + i);
        }

        Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            ws();
            if (s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                String k = string();
                ws();
                expect(':');
                m.put(k, value());
                ws();
                if (s.charAt(i) == ',') { i++; continue; }
                expect('}');
                return m;
            }
        }

        List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++;
            ws();
            if (s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value());
                ws();
                if (s.charAt(i) == ',') { i++; continue; }
                expect(']');
                return l;
            }
        }

        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (s.charAt(i) != '"') {
                char c = s.charAt(i++);
                if (c == '\\') c = s.charAt(i++);
                b.append(c);
            }
            i++;
            return b.toString();
        }

        Long number() {
            int start = i;
            if (s.charAt(i) == '-') i++;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            return Long.parseLong(s.substring(start, i));
        }

        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        void expect(char c) {
            if (s.charAt(i) != c) throw new IllegalArgumentException("expected " + c + " at " + i);
            i++;
        }
    }
}
