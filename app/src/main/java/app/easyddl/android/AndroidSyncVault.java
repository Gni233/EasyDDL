package app.easyddl.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import app.easyddl.core.GitHubSyncSession;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

/** The cloud credentials and recovery key stay in device-encrypted app storage. */
final class AndroidSyncVault implements GitHubSyncSession.Vault {
    private static final String ALIAS = "easyddl-github-sync-v1";
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final byte[] DOMAIN = ALIAS.getBytes(StandardCharsets.US_ASCII);
    private static final int IV_BYTES = 12, TAG_BITS = 128, MAX_BYTES = 4096;

    private final AtomicFile file;

    AndroidSyncVault(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "github-sync.enc"));
    }

    @Override public String read() throws IOException {
        try (var input = file.openRead()) {
            long length = input.getChannel().size();
            if (length <= IV_BYTES + TAG_BITS / Byte.SIZE || length > MAX_BYTES) throw new IOException();
            byte[] packed = new byte[(int) length];
            new java.io.DataInputStream(input).readFully(packed);
            var cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES));
            cipher.updateAAD(DOMAIN);
            byte[] clear = cipher.doFinal(packed, IV_BYTES, packed.length - IV_BYTES);
            try { return new String(clear, StandardCharsets.UTF_8); }
            finally { Arrays.fill(clear, (byte) 0); }
        } catch (FileNotFoundException absent) {
            if (!file.getBaseFile().exists()) return "";
            throw new IOException("Android 暂时无法读取同步设置。");
        } catch (Exception unavailable) {
            throw new IOException("Android 暂时无法读取同步设置。", unavailable);
        }
    }

    @Override public void write(String value) throws IOException {
        byte[] clear = value.getBytes(StandardCharsets.UTF_8);
        FileOutputStream output = null;
        try {
            if (clear.length + IV_BYTES + TAG_BITS / Byte.SIZE > MAX_BYTES) throw new IOException();
            var cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(DOMAIN);
            byte[] iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new IOException();
            byte[] encrypted = cipher.doFinal(clear);
            byte[] packed = Arrays.copyOf(iv, iv.length + encrypted.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            output = file.startWrite();
            output.write(packed);
            output.getFD().sync();
            file.finishWrite(output);
            output = null;
            if (!Arrays.equals(file.readFully(), packed)) throw new IOException();
        } catch (Exception unavailable) {
            if (output != null) file.failWrite(output);
            throw new IOException("Android 暂时无法保存同步设置。", unavailable);
        } finally { Arrays.fill(clear, (byte) 0); }
    }

    private static SecretKey key(boolean create) throws Exception {
        var keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(ALIAS)) return (SecretKey) keyStore.getKey(ALIAS, null);
        if (!create) throw new IOException();
        var generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }
}
