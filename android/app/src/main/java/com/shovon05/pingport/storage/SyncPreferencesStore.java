package com.shovon05.pingport.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.shovon05.pingport.protocol.ProtocolKeys;
import com.shovon05.pingport.protocol.StateMerger;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Persists sync state, counters, peer address, and Android Keystore-encrypted pairing secret.
 */
public final class SyncPreferencesStore {
    private static final String PREFERENCES_NAME = "pingport_preferences";
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEYSTORE_ALIAS = "pingport_pairing_wrapper_key";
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
    private static final String KEY_DEVICE_NAME = "device_name";
    private static final String KEY_PEER_NAME = "peer_name";
    private static final String KEY_NOTIFICATIONS_ENABLED = "notifications_enabled";
    private static final String KEY_DND_SYNC_ENABLED = "dnd_sync_enabled";

    private final SharedPreferences preferences;
    private static volatile byte[] cachedSecret;
    private static volatile boolean secretCacheLoaded;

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
            clearCachedSecret();
            cachedSecret = Arrays.copyOf(secret, secret.length);
            secretCacheLoaded = true;
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to store pairing secret in Android Keystore", exception);
        }
    }

    public synchronized byte[] loadPairingSecret() {
        if (secretCacheLoaded) {
            return cachedSecret == null ? null : Arrays.copyOf(cachedSecret, cachedSecret.length);
        }
        String encodedCiphertext = preferences.getString(KEY_ENCRYPTED_SECRET, null);
        String encodedIv = preferences.getString(KEY_SECRET_IV, null);
        if (encodedCiphertext == null || encodedIv == null) {
            cachedSecret = null;
            secretCacheLoaded = true;
            return null;
        }
        try {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
            keyStore.load(null);
            SecretKey wrapperKey = (SecretKey) keyStore.getKey(KEYSTORE_ALIAS, null);
            if (wrapperKey == null) {
                cachedSecret = null;
                secretCacheLoaded = true;
                return null;
            }
            byte[] ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP);
            byte[] iv = Base64.decode(encodedIv, Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, wrapperKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] secret = cipher.doFinal(ciphertext);
            if (secret.length == ProtocolKeys.SECRET_LENGTH) {
                cachedSecret = secret;
                secretCacheLoaded = true;
                return Arrays.copyOf(secret, secret.length);
            }
            cachedSecret = null;
            secretCacheLoaded = true;
            return null;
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
                .remove(KEY_PEER_NAME)
                .putString(KEY_LAST_SYNC, "unpaired")
                .commit();
        clearCachedSecret();
        secretCacheLoaded = true;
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

    private static void clearCachedSecret() {
        if (cachedSecret != null) {
            Arrays.fill(cachedSecret, (byte) 0);
            cachedSecret = null;
        }
    }

    public synchronized String getMacHost() {
        return preferences.getString(KEY_MAC_HOST, null);
    }

    public synchronized void updateMacHost(String host) {
        if (host == null || host.equals(preferences.getString(KEY_MAC_HOST, null))) {
            return;
        }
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

    public synchronized boolean isNotificationsEnabled() {
        return preferences.getBoolean(KEY_NOTIFICATIONS_ENABLED, true);
    }

    public synchronized void setNotificationsEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).commit();
    }

    public synchronized boolean isDndSyncEnabled() {
        return preferences.getBoolean(KEY_DND_SYNC_ENABLED, true);
    }

    public synchronized void setDndSyncEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_DND_SYNC_ENABLED, enabled).commit();
    }

    public synchronized String getLastSyncText() {
        return preferences.getString(KEY_LAST_SYNC, "never");
    }

    public synchronized void saveLastSyncText(String text) {
        preferences.edit().putString(KEY_LAST_SYNC, text).apply();
    }

    public synchronized String getDeviceName() {
        String stored = preferences.getString(KEY_DEVICE_NAME, null);
        if (stored != null && !stored.trim().isEmpty()) {
            return stored.trim();
        }
        String model = android.os.Build.MODEL;
        return (model != null && !model.trim().isEmpty()) ? model.trim() : "Android Phone";
    }

    public synchronized void saveDeviceName(String name) {
        if (name == null) return;
        String safe = name.replace("\0", "").trim();
        if (safe.isEmpty()) return;
        if (safe.length() > 64) {
            safe = safe.substring(0, 64);
        }
        preferences.edit().putString(KEY_DEVICE_NAME, safe).apply();
    }

    public synchronized String getPeerName() {
        return preferences.getString(KEY_PEER_NAME, null);
    }

    public synchronized void savePeerName(String name) {
        if (name == null || name.trim().isEmpty()) return;
        String safe = name.replace("\0", "").trim();
        if (safe.equals(preferences.getString(KEY_PEER_NAME, null))) {
            return;
        }
        preferences.edit().putString(KEY_PEER_NAME, safe).apply();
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
