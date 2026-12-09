package app.buddy.assistant;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Imports a one-time private migration file into Android Keystore without displaying its contents. */
final class RuntimeCredentialImporter {
    enum Result { IMPORTED, SAVED, NOT_FOUND, INVALID, FAILED }

    private static final String BACKUP_SECRET = "control_plane_api_key_backup";

    private RuntimeCredentialImporter() {}

    /** Saves a user-entered key directly to Android Keystore; no terminal or staging file is involved. */
    static Result saveDirect(Context context, String supplied) {
        if (supplied == null) return Result.INVALID;
        String key = supplied.trim();
        final String prefix = "CONTROL_PLANE_API_KEY=";
        if (key.startsWith(prefix)) key = key.substring(prefix.length()).trim();
        if (key.length() < 20 || key.length() > 8192) return Result.INVALID;
        for (int i = 0; i < key.length(); i++) {
            if (Character.isWhitespace(key.charAt(i)) || Character.isISOControl(key.charAt(i))) return Result.INVALID;
        }
        File pending = new File(context.getFilesDir(), "runtime-import/control-plane-key");
        if (pending.exists() && !erasePendingFile(pending)) return Result.FAILED;
        try {
            String current = Secrets.get(context, RuntimeProcessLauncher.API_KEY_SECRET);
            if (current != null && !current.equals(key)) {
                Secrets.put(context, BACKUP_SECRET, current);
            }
            Secrets.put(context, RuntimeProcessLauncher.API_KEY_SECRET, key);
            return Result.SAVED;
        } catch (Exception ignored) {
            return Result.FAILED;
        } finally {
            key = null;
        }
    }

    static boolean hasPreviousKey(Context context) {
        String previous = Secrets.get(context, BACKUP_SECRET);
        return previous != null && !previous.isEmpty();
    }

    static boolean restorePreviousKey(Context context) {
        String previous = Secrets.get(context, BACKUP_SECRET);
        if (previous == null || previous.isEmpty()) return false;
        try {
            Secrets.put(context, RuntimeProcessLauncher.API_KEY_SECRET, previous);
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            previous = null;
        }
    }

    private static boolean erasePendingFile(File file) {
        if (!file.exists()) return true;
        if (!file.isFile()) return false;
        try {
            long length = file.length();
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                byte[] zeros = new byte[(int) Math.min(Math.max(length, 1), 8192)];
                out.write(zeros); out.flush(); out.getFD().sync(); Arrays.fill(zeros, (byte) 0);
            }
        } catch (Exception ignored) { return false; }
        return !file.exists() || file.delete();
    }
    static Result importPending(Context context) {
        File file = new File(context.getFilesDir(), "runtime-import/control-plane-key");
        if (!file.isFile()) return Result.NOT_FOUND;

        byte[] bytes = null;
        byte[] chunk = new byte[1024];
        String key = null;
        try {
            long initialLength = file.length();
            if (initialLength < 20 || initialLength > 8192) {
                return erasePendingFile(file) ? Result.INVALID : Result.FAILED;
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream((int) initialLength);
            try (FileInputStream in = new FileInputStream(file)) {
                int count;
                while ((count = in.read(chunk)) != -1) {
                    if (buffer.size() + count > 8192) return erasePendingFile(file) ? Result.INVALID : Result.FAILED;
                    buffer.write(chunk, 0, count);
                }
            }
            bytes = buffer.toByteArray();
            key = new String(bytes, StandardCharsets.UTF_8).trim();
            Arrays.fill(bytes, (byte) 0);
            bytes = null;
            if (key.isEmpty()) {
                return erasePendingFile(file) ? Result.NOT_FOUND : Result.FAILED;
            }

            final String prefix = "CONTROL_PLANE_API_KEY=";
            if (key.startsWith(prefix)) key = key.substring(prefix.length()).trim();
            if (key.length() < 20 || key.length() > 8192) return erasePendingFile(file) ? Result.INVALID : Result.FAILED;
            for (int i = 0; i < key.length(); i++) {
                if (Character.isWhitespace(key.charAt(i)) || Character.isISOControl(key.charAt(i))) {
                    return erasePendingFile(file) ? Result.INVALID : Result.FAILED;
                }
            }

            String current = Secrets.get(context, RuntimeProcessLauncher.API_KEY_SECRET);
            if (current != null && !current.equals(key)) {
                Secrets.put(context, BACKUP_SECRET, current);
            }
            Secrets.put(context, RuntimeProcessLauncher.API_KEY_SECRET, key);
            key = null;

            long length = file.length();
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                byte[] zeros = new byte[(int) Math.min(Math.max(length, 1), 8192)];
                out.write(zeros);
                out.flush();
                out.getFD().sync();
                Arrays.fill(zeros, (byte) 0);
            }
            if (!file.delete() && file.exists()) return Result.FAILED;
            return Result.IMPORTED;
        } catch (Exception ignored) {
            return Result.FAILED;
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
            Arrays.fill(chunk, (byte) 0);
            key = null;
        }
    }
}
