package app.easyddl.core;

import org.json.JSONObject;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/** Authenticated encryption for a sync workspace. Only its format identifier and random workspace ID are public. */
public final class SyncEnvelope {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final byte[] MAGIC = {'Q', 'H', 'S', 1};
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_BYTES = MAGIC.length + 2 * Long.BYTES;
    private static final int OVERHEAD = HEADER_BYTES + NONCE_BYTES + TAG_BITS / Byte.SIZE;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder RECOVERY_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private SyncEnvelope() {}

    public static final class KeyMismatch extends IOException {
        private KeyMismatch() { super("无法验证同步数据，请核对恢复密钥。"); }
    }

    public static String newRecoveryKey() {
        var key = new byte[KEY_BYTES];
        try {
            RANDOM.nextBytes(key);
            return RECOVERY_ENCODER.encodeToString(key);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public static byte[] seal(UUID workspace, String recoveryKey, SyncState state) throws IOException {
        byte[] key = key(recoveryKey);
        byte[] plain = null;
        try {
            plain = state.encode().toString().getBytes(StandardCharsets.UTF_8);
            if (plain.length > MAX_BYTES - OVERHEAD) throw new IOException("同步数据过大。");
            byte[] header = ByteBuffer.allocate(HEADER_BYTES).put(MAGIC)
                    .putLong(workspace.getMostSignificantBits()).putLong(workspace.getLeastSignificantBits()).array();
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, key, nonce, header).doFinal(plain);
            return ByteBuffer.allocate(header.length + nonce.length + encrypted.length).put(header).put(nonce).put(encrypted).array();
        } catch (IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("无法加密同步数据。", failure);
        } finally {
            Arrays.fill(key, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    public static SyncState open(UUID workspace, String recoveryKey, byte[] encoded) throws IOException {
        if (encoded.length <= OVERHEAD || encoded.length > MAX_BYTES) throw new IOException("同步数据大小无效。");
        var header = ByteBuffer.wrap(encoded, MAGIC.length, HEADER_BYTES - MAGIC.length);
        if (!Arrays.equals(MAGIC, Arrays.copyOf(encoded, MAGIC.length))
                || !workspace.equals(new UUID(header.getLong(), header.getLong()))) {
            throw new IOException("同步数据的工作区或格式不匹配。");
        }
        byte[] key = key(recoveryKey);
        byte[] plain = null;
        try {
            int offset = HEADER_BYTES + NONCE_BYTES;
            plain = cipher(Cipher.DECRYPT_MODE, key, Arrays.copyOfRange(encoded, HEADER_BYTES, offset),
                    Arrays.copyOf(encoded, HEADER_BYTES)).doFinal(encoded, offset, encoded.length - offset);
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString();
            return SyncState.decode(new JSONObject(json));
        } catch (AEADBadTagException invalid) {
            throw new KeyMismatch();
        } catch (SyncState.NewerVersion update) {
            throw update;
        } catch (Exception invalid) {
            throw new IOException("同步数据无法读取。", invalid);
        } finally {
            Arrays.fill(key, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, byte[] header) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(header);
        return cipher;
    }

    private static byte[] key(String recoveryKey) throws IOException {
        String text = recoveryKey.strip();
        if (!text.matches("[A-Za-z0-9_-]{43}")) throw new IOException("恢复密钥格式无效。");
        var decoded = Base64.getUrlDecoder().decode(text);
        if (decoded.length != KEY_BYTES || !RECOVERY_ENCODER.encodeToString(decoded).equals(text)) {
            Arrays.fill(decoded, (byte) 0);
            throw new IOException("恢复密钥格式无效。");
        }
        return decoded;
    }
}
