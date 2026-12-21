package org.example.platform.crypto;

import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Re-encrypts stored values whose data encryption key (DEK) version has been retired.
 * <p>
 * A regular rotation needs no re-encryption: new values are encrypted with the newest DEK and old values remain
 * readable because each ciphertext names the DEK version it was encrypted with. After a suspected compromise,
 * however, the affected DEK versions must no longer protect any data. This job then reads the values in batches,
 * decrypts each with its old key, encrypts it under the same key reference with the newest DEK and writes it back.
 * <p>
 * Progress is stored per table, so an interrupted run - for instance by a deployment - resumes after the last
 * processed id instead of starting over. Once {@link #remaining()} reports zero for every table, the retired
 * versions can be destroyed in the key management service.
 */
public class KeyRotationJob {

    private static final Logger log = LoggerFactory.getLogger(KeyRotationJob.class);

    private final EnvelopeCrypto crypto;
    private final List<EncryptedColumn> columns;
    private final ReEncryptionProgress progress;
    private final TransactionTemplate transactions;
    private final Set<Integer> retiredDekVersions;
    private final int batchSize;

    public KeyRotationJob(EnvelopeCrypto crypto, List<EncryptedColumn> columns, ReEncryptionProgress progress,
                          TransactionTemplate transactions, ReEncryptionProperties properties) {
        this.crypto = crypto;
        this.columns = columns;
        this.progress = progress;
        this.transactions = transactions;
        this.retiredDekVersions = Set.copyOf(properties.retireDekVersions());
        this.batchSize = properties.batchSize();
    }

    /**
     * Processes one batch per encrypted column. Scheduled by the platform under a cluster lock, so that only one
     * replica re-encrypts at a time.
     */
    public void run() {
        if (retiredDekVersions.isEmpty()) {
            return;
        }
        for (EncryptedColumn column : columns) {
            int updated = transactions.execute(status -> reEncryptBatch(column));
            if (updated > 0) {
                log.info("Re-encrypted {} values in {}.{}", updated, column.table(), column.name());
            }
        }
    }

    private int reEncryptBatch(EncryptedColumn column) {
        long afterId = progress.lastProcessedId(column);
        List<EncryptedRow> rows = column.readBatch(afterId, batchSize);
        int updated = 0;
        for (EncryptedRow row : rows) {
            EncryptedValue current = EncryptedValue.parse(row.ciphertext());
            if (retiredDekVersions.contains(current.dekVersion())) {
                byte[] plain = crypto.decrypt(current);
                try {
                    EncryptedValue renewed = crypto.encrypt(current.keyReference(), plain);
                    column.update(row.id(), renewed.serialize());
                    updated++;
                } finally {
                    // Do not keep the plain value on the heap longer than necessary.
                    java.util.Arrays.fill(plain, (byte) 0);
                }
            }
        }
        if (!rows.isEmpty()) {
            progress.recordLastProcessedId(column, rows.getLast().id());
        }
        return updated;
    }

    /**
     * Counts the values in all columns that are still encrypted with a retired DEK version.
     */
    public long remaining() {
        return columns.stream()
                .mapToLong(column -> column.countWithDekVersions(retiredDekVersions))
                .sum();
    }
}
