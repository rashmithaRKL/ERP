package lk.dexlanka.erp.backup;

/**
 * A backup, restore or verification step that cannot continue. The message is written for the administrator running the
 * script (it never contains key material or passwords).
 */
public class BackupException extends RuntimeException {
    public BackupException(String message) {
        super(message);
    }

    public BackupException(String message, Throwable cause) {
        super(message, cause);
    }
}
