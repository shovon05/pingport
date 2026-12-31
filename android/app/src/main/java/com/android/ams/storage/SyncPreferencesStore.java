package com.android.ams.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.android.ams.protocol.ProtocolKeys;
import com.android.ams.protocol.StateMerger;
import java.security.KeyStore;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Persists sync state, counters, peer address, and Android Keystore-encrypted pairing secret.
 */
public final class SyncPreferencesStore {
    private static final String PREFERENCES_NAME = "ams_preferences";
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEYSTORE_ALIAS = "ams_pairing_wrapper_key";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    private static final String KEY_ENCRYPTED_SECRET = "encrypted_secret";
    private static final String KEY_SECRET_IV = "secret_iv";
    private static final String KEY_MAC_HOST = "mac_host";
    private static final String KEY_MAC_PORT = "mac_port";
    private static final String KEY_LISTEN_PORT = "listen_port";
    private static final String KEY_IS_DND_ON = "is_dnd_on";
    private static final String KEY_STATE_VERSION = "state_version";
    private static final String KEY_OUTGOING_COUNTER = "outgoing_counter";
    private static final String KEY_LAST_ACCEPTED_COUNTER = "last_accepted_counter";
    private static final String KEY_LAST_ACCEPTED_ACK_COUNTER = "last_accepted_ack_counter";
    private static final String KEY_COUNTERS_SECRET_HASH = "counters_secret_hash";
    private static final String KEY_IS_APPLY_PENDING = "is_apply_pending";
    private static final String KEY_IS_PAUSED = "is_paused";
    private static final String KEY_LAST_SYNC = "last_sync";

    private final SharedPreferences preferences;

    public SyncPreferencesStore(Context context) {
        this.preferences = context.getApplicationContext()
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    public synchronized void savePairing(byte[] secret, String macHost, int macPort) {
        try {
            SecretKey wrapperKey = getOrCreateWrapperKey();
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, wrapperKey);
            byte[] ciphertext = cipher.doFinal(secret);
            byte[] iv = cipher.getIV();

            // Counters belong to a secret: scanning the same code again must not rewind them.
            String secretHash = Base64.encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(secret), Base64.NO_WRAP);
            SharedPreferences.Editor editor = preferences.edit();
            if (!secretHash.equals(preferences.getString(KEY_COUNTERS_SECRET_HASH, null))) {
                editor.putString(KEY_COUNTERS_SECRET_HASH, secretHash)
                        .putLong(KEY_OUTGOING_COUNTER, 0L)
                        .putLong(KEY_LAST_ACCEPTED_COUNTER, 0L)
                        .putLong(KEY_LAST_ACCEPTED_ACK_COUNTER, 0L);
            }
            editor.putString(KEY_ENCRYPTED_SECRET, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                    .putString(KEY_SECRET_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(KEY_MAC_HOST, macHost)
                    .putInt(KEY_MAC_PORT, macPort)
                    .putString(KEY_LAST_SYNC, "paired, awaiting first sync")
                    .commit();
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to store pairing secret in Android Keystore", exception);
        }
    }

    public synchronized byte[] loadPairingSecret() {
        String encodedCiphertext = preferences.getString(KEY_ENCRYPTED_SECRET, null);
        String encodedIv = preferences.getString(KEY_SECRET_IV, null);
        if (encodedCiphertext == null || encodedIv == null) {
            return null;
        }
        try {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
            keyStore.load(null);
            SecretKey wrapperKey = (SecretKey) keyStore.getKey(KEYSTORE_ALIAS, null);
            if (wrapperKey == null) {
                return null;
            }
            byte[] ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP);
            byte[] iv = Base64.decode(encodedIv, Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, wrapperKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] secret = cipher.doFinal(ciphertext);
            return secret.length == ProtocolKeys.SECRET_LENGTH ? secret : null;
        } catch (Exception exception) {
            return null;
        }
    }

    public synchronized boolean isPaired() {
        return loadPairingSecret() != null;
    }

    /** True once the Mac has answered with the current secret (counters reset for a new secret). */
    public synchronized boolean isPairingConfirmed() {
        return isPaired() && (getLastAcceptedCounter() > 0 || getLastAcceptedAckCounter() > 0);
    }

    public void registerChangeListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregisterChangeListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }

    public synchronized void clearPairing() {
        preferences.edit()
                .remove(KEY_ENCRYPTED_SECRET)
                .remove(KEY_SECRET_IV)
                .remove(KEY_MAC_HOST)
                .remove(KEY_MAC_PORT)
                .putString(KEY_LAST_SYNC, "unpaired")
                .commit();
        try {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
            keyStore.load(null);
            if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
                keyStore.deleteEntry(KEYSTORE_ALIAS);
            }
        } catch (Exception ignored) {
            // Best-effort keystore cleanup.
        }
    }

    public synchronized String getMacHost() {
        return preferences.getString(KEY_MAC_HOST, null);
    }

    public synchronized void updateMacHost(String host) {
        preferences.edit().putString(KEY_MAC_HOST, host).apply();
    }

    public synchronized int getMacPort() {
        return preferences.getInt(KEY_MAC_PORT, ProtocolKeys.DEFAULT_MAC_PORT);
    }

    public synchronized int getListenPort() {
        return preferences.getInt(KEY_LISTEN_PORT, ProtocolKeys.DEFAULT_PHONE_PORT);
    }

    public synchronized StateMerger.SyncState getSyncState() {
        boolean isDndOn = preferences.getBoolean(KEY_IS_DND_ON, false);
        long stateVersion = preferences.getLong(KEY_STATE_VERSION, 0L);
        return new StateMerger.SyncState(isDndOn, stateVersion);
    }

    public synchronized void saveSyncState(StateMerger.SyncState state) {
        preferences.edit()
                .putBoolean(KEY_IS_DND_ON, state.isDndOn())
                .putLong(KEY_STATE_VERSION, state.getStateVersion())
                .commit();
    }

    /**
     * Increments and synchronously commits outgoing messageCounter before any frame is sent.
     */
    public synchronized long allocateAndPersistNextOutgoingCounter() {
        long nextCounter = preferences.getLong(KEY_OUTGOING_COUNTER, 0L) + 1L;
        preferences.edit().putLong(KEY_OUTGOING_COUNTER, nextCounter).commit();
        return nextCounter;
    }

    public synchronized long getLastAcceptedCounter() {
        return preferences.getLong(KEY_LAST_ACCEPTED_COUNTER, 0L);
    }

    public synchronized void saveLastAcceptedCounter(long counter) {
        preferences.edit().putLong(KEY_LAST_ACCEPTED_COUNTER, counter).commit();
    }

    /** Highest accepted counter among "ack" frames; falls back to the shared counter of older builds. */
    public synchronized long getLastAcceptedAckCounter() {
        return preferences.getLong(KEY_LAST_ACCEPTED_ACK_COUNTER, getLastAcceptedCounter());
    }

    public synchronized void saveLastAcceptedAckCounter(long counter) {
        preferences.edit().putLong(KEY_LAST_ACCEPTED_ACK_COUNTER, counter).commit();
    }

    /** True when the stored state came from the Mac but could not be applied to this phone yet. */
    public synchronized boolean isApplyPending() {
        return preferences.getBoolean(KEY_IS_APPLY_PENDING, false);
    }

    public synchronized void setApplyPending(boolean pending) {
        if (pending != isApplyPending()) {
            preferences.edit().putBoolean(KEY_IS_APPLY_PENDING, pending).commit();
        }
    }

    public synchronized boolean isPaused() {
        return preferences.getBoolean(KEY_IS_PAUSED, false);
    }

    public synchronized void setPaused(boolean paused) {
        preferences.edit().putBoolean(KEY_IS_PAUSED, paused).commit();
    }

    public synchronized String getLastSyncText() {
        return preferences.getString(KEY_LAST_SYNC, "never");
    }

    public synchronized void saveLastSyncText(String text) {
        preferences.edit().putString(KEY_LAST_SYNC, text).apply();
    }

    private SecretKey getOrCreateWrapperKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
        keyStore.load(null);
        if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
            SecretKey existing = (SecretKey) keyStore.getKey(KEYSTORE_ALIAS, null);
            if (existing != null) {
                return existing;
            }
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }
}
