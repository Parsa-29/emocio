import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** JDK 17 source launcher. Only --lab creates a signing key, held in memory for one run. */
public final class Catalog {
    private static final List<String> NAMES =
        List.of("Image", "initrd", "linux.ext4", "workspace.ext4", "terminal.ext4");
    // Match the Android reader's per-artifact limits before publishing any metadata.
    private static final long MAX_IMAGE = 2_147_483_648L;
    private static final byte[] ZERO = new byte[256 * 1024];

    private record Asset(String name, long length, String hash) {}

    private static long positive(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("Invalid number");
        return Long.parseLong(value);
    }

    private static List<Asset> readManifest(Path file, String seed) throws IOException {
        List<String> rows = Files.readAllLines(file, StandardCharsets.US_ASCII);
        if (rows.size() != 4) throw new IOException("Expected four rows in " + file);
        Asset[] assets = new Asset[4];
        for (int i = 0; i < rows.size(); ++i) {
            String[] row = rows.get(i).split(" ", -1);
            String name = i == 3 ? seed : NAMES.get(i);
            if (row.length != 3 || !row[0].equals(name) || !row[2].matches("[a-f0-9]{64}"))
                throw new IOException("Invalid manifest row for " + name);
            long length = positive(row[1]);
            if (length > MAX_IMAGE) throw new IOException("Image exceeds client limit " + name);
            assets[i] = new Asset(name, length, row[2]);
        }
        return List.of(assets);
    }

    private static String packageAsset(Path source, Path stage, Asset asset) throws Exception {
        String file = asset.name + ".acimg";
        Path packed = stage.resolve(file);
        if (!Files.isRegularFile(source.resolve(file), NOFOLLOW_LINKS))
            throw new IOException("Missing regular file " + file);

        if (Files.size(source.resolve(file)) > MAX_IMAGE)
            throw new IOException("Package exceeds client limit " + file);

        // Hash exactly the bytes copied into the feed, including the gzip trailer.
        MessageDigest compressed = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new DigestInputStream(Files.newInputStream(source.resolve(file)), compressed)) {
            Files.copy(in, packed);
        }
        MessageDigest plain = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[ZERO.length];
        long remaining = asset.length;
        long allocated = 0;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(packed), 64 * 1024)) {
            while (remaining > 0) {
                int size = (int) Math.min(block.length, remaining);
                if (in.readNBytes(block, 0, size) != size) throw new IOException("Short image " + file);
                remaining -= size;
                plain.update(block, 0, size);
                // Sparse writer materializes the last block even when it is all zero.
                if (remaining == 0 || !Arrays.equals(block, ZERO)) allocated += size;
            }
            if (in.read() != -1) throw new IOException("Oversize image " + file);
        }
        HexFormat hex = HexFormat.of();
        if (!asset.hash.equals(hex.formatHex(plain.digest()))) throw new IOException("Hash mismatch " + file);
        String digest = hex.formatHex(compressed.digest());
        Path published = Files.move(packed, stage.resolve(digest + "." + file));
        return asset.name + " " + asset.length + " " + asset.hash + " " + Files.size(published) + " "
            + digest + " " + allocated + "\n";
    }

    private static void signLab(Path stage, byte[] catalog) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var pair = generator.generateKeyPair();
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        signer.update(catalog);
        Base64.Encoder encoder = Base64.getEncoder();
        Files.writeString(stage.resolve("catalog.sig"), encoder.encodeToString(signer.sign()) + "\n");
        Files.writeString(stage.resolve("public.txt"), encoder.encodeToString(pair.getPublic().getEncoded()) + "\n");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4 || !(args[3].equals("--lab") || args[3].equals("--unsigned")))
            throw new IllegalArgumentException("Catalog.java ASSETS NEW_FEED VERSION --lab|--unsigned");
        Path source = Path.of(args[0]);
        Path dest = Path.of(args[1]).toAbsolutePath();
        long version = positive(args[2]);
        if (Files.exists(dest, NOFOLLOW_LINKS)) throw new IOException("Choose a new feed directory");
        var workspace = readManifest(source.resolve("manifest.txt"), NAMES.get(3));
        var terminal = readManifest(source.resolve("terminal.txt"), NAMES.get(4));
        if (!workspace.subList(0, 3).equals(terminal.subList(0, 3)))
            throw new IOException("Common manifest rows disagree");

        Files.createDirectories(dest.getParent());
        Path stage = Files.createTempDirectory(dest.getParent(), ".feed-");
        try {
            StringBuilder text = new StringBuilder("emocio-1 " + version + "\n");
            for (Asset asset : workspace) text.append(packageAsset(source, stage, asset));
            text.append(packageAsset(source, stage, terminal.get(3)));
            byte[] catalog = text.toString().getBytes(StandardCharsets.US_ASCII);
            Files.write(stage.resolve("catalog.txt"), catalog);
            if (args[3].equals("--lab")) signLab(stage, catalog);
            Files.move(stage, dest);
        } finally {
            if (Files.exists(stage)) {
                try (var children = Files.list(stage)) {
                    for (Path child : children.toList()) Files.delete(child);
                }
                Files.delete(stage);
            }
        }
    }
}
