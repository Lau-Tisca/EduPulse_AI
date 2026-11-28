package com.edupulse.ingestdynamic.watcher;

import com.edupulse.ingestdynamic.config.IngestDynamicProperties;
import com.edupulse.ingestdynamic.dto.DynamicIngestResult;
import com.edupulse.ingestdynamic.exception.ContentParseException;
import com.edupulse.ingestdynamic.exception.RemoteFetchException;
import com.edupulse.ingestdynamic.service.DynamicIngestService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled file watcher (Story 2 — Task 3) polling {@code APP_WATCHER_RESOURCES_DIR} every
 * {@code APP_WATCHER_INTERVAL_SEC} seconds (default 30s) for new or modified documents.
 * <p>
 * Synchronizes against {@code vector_store} via {@link DynamicIngestService}: unchanged PDFs
 * previously indexed by {@code ingest-static} are skipped, modified files trigger version
 * {@code N + 1} with {@code is_latest} cutover, and new {@code .pdf/.md/.txt/.html} files are
 * automatically ingested. Symbolic links and paths escaping {@code APP_WATCHER_RESOURCES_DIR}
 * are rejected. Permanently failing files are skipped until modified; transient failures back off
 * exponentially to protect embedding quotas.
 */
@Component
public class ResourceDirectoryWatcher {

    private static final Logger log = LoggerFactory.getLogger(ResourceDirectoryWatcher.class);
    static final long BASE_TRANSIENT_BACKOFF_SEC = 60L;
    static final long MAX_TRANSIENT_BACKOFF_SEC = 1800L;
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(
            ".pdf", ".md", ".markdown", ".txt", ".html", ".htm"
    );

    private record FileStamp(long size, long lastModifiedMillis) {
    }

    private record FailureState(FileStamp stamp, int attempts, Instant nextRetryAt, boolean permanent) {
    }

    private final IngestDynamicProperties properties;
    private final DynamicIngestService dynamicIngestService;
    private final Predicate<Path> symlinkDetector;
    private final Clock clock;
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private final Map<Path, FailureState> failureStates = new ConcurrentHashMap<>();

    @Autowired
    public ResourceDirectoryWatcher(
            IngestDynamicProperties properties,
            DynamicIngestService dynamicIngestService
    ) {
        this(properties, dynamicIngestService, Files::isSymbolicLink, Clock.systemUTC());
    }

    ResourceDirectoryWatcher(
            IngestDynamicProperties properties,
            DynamicIngestService dynamicIngestService,
            Predicate<Path> symlinkDetector
    ) {
        this(properties, dynamicIngestService, symlinkDetector, Clock.systemUTC());
    }

    ResourceDirectoryWatcher(
            IngestDynamicProperties properties,
            DynamicIngestService dynamicIngestService,
            Predicate<Path> symlinkDetector,
            Clock clock
    ) {
        this.properties = properties;
        this.dynamicIngestService = dynamicIngestService;
        this.symlinkDetector = symlinkDetector;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${app.watcher.interval-sec:30}000",
            initialDelayString = "${app.watcher.initial-delay-ms:15000}"
    )
    public void pollDirectory() {
        if (!scanning.compareAndSet(false, true)) {
            log.debug("File watcher scan skipped because previous scan is still running");
            return;
        }
        try {
            scanNow();
        } finally {
            scanning.set(false);
        }
    }

    public int scanNow() {
        Path resourcesDir = Path.of(properties.watcher().resourcesDir()).toAbsolutePath().normalize();
        if (!Files.exists(resourcesDir) || !Files.isDirectory(resourcesDir)) {
            log.debug("Watcher resources directory does not exist yet: {}", resourcesDir);
            return 0;
        }

        Path baseReal;
        try {
            baseReal = resourcesDir.toRealPath();
        } catch (IOException ex) {
            log.warn("File watcher failed to resolve canonical directory {}: {}", resourcesDir, ex.getMessage());
            return 0;
        }

        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> stream = Files.list(resourcesDir)) {
            List<Path> listed = stream
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            for (Path entry : listed) {
                if (symlinkDetector.test(entry)) {
                    log.warn("File watcher skipped symbolic link in resources directory: {}", entry.getFileName());
                    continue;
                }
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) || !isSupportedFile(entry)) {
                    continue;
                }
                try {
                    Path realEntry = entry.toRealPath();
                    if (!realEntry.startsWith(baseReal)) {
                        log.warn("File watcher blocked path escaping resources directory: {}", entry.getFileName());
                        continue;
                    }
                    candidates.add(entry);
                } catch (IOException ex) {
                    log.warn("File watcher could not resolve file {}: {}", entry.getFileName(), ex.getMessage());
                }
            }
        } catch (IOException ex) {
            log.warn("File watcher failed to list directory {}: {}", resourcesDir, ex.getMessage());
            return 0;
        }

        // Drop cached failure entries for files removed from the directory.
        Set<Path> currentFiles = new HashSet<>(candidates);
        failureStates.keySet().retainAll(currentFiles);

        int processed = 0;
        int changed = 0;
        Set<String> seenDocIds = new HashSet<>();
        Instant now = clock.instant();
        for (Path file : candidates) {
            String derivedDocId = DynamicIngestService.deriveFileDocId(file.getFileName().toString());
            if (!seenDocIds.add(derivedDocId)) {
                log.error("File watcher skipped file '{}' because derived doc_id '{}' collides with another file in {}",
                        file.getFileName(), derivedDocId, resourcesDir);
                continue;
            }
            FileStamp stamp = readFileStamp(file);
            if (shouldSkipFailedFile(file, stamp, now)) {
                continue;
            }
            try {
                DynamicIngestResult result = dynamicIngestService.ingestLocalFile(file);
                failureStates.remove(file);
                processed++;
                if (!DynamicIngestResult.STATUS_SKIPPED.equals(result.status())) {
                    changed++;
                    log.info("File watcher indexed file: file={}, docId={}, status={}, version={}, chunks={}",
                            file.getFileName(), result.docId(), result.status(), result.version(), result.chunksCreated());
                }
            } catch (RuntimeException ex) {
                recordFailure(file, stamp, now, ex);
            }
        }

        if (changed > 0) {
            log.info("File watcher scan complete: dir={}, scanned={}, changed={}", resourcesDir, processed, changed);
        } else {
            log.debug("File watcher scan complete (no changes): dir={}, scanned={}", resourcesDir, processed);
        }
        return changed;
    }

    private boolean shouldSkipFailedFile(Path file, FileStamp currentStamp, Instant now) {
        FailureState state = failureStates.get(file);
        if (state == null) {
            return false;
        }
        if (currentStamp != null && !currentStamp.equals(state.stamp())) {
            // File was modified on disk; clear failure/backoff state and retry immediately.
            failureStates.remove(file);
            return false;
        }
        if (state.permanent()) {
            log.debug("File watcher skipping permanently failed unchanged file: {}", file.getFileName());
            return true;
        }
        if (now.isBefore(state.nextRetryAt())) {
            log.debug("File watcher backing off transient failure for file {} until {}",
                    file.getFileName(), state.nextRetryAt());
            return true;
        }
        return false;
    }

    private void recordFailure(Path file, FileStamp stamp, Instant now, RuntimeException ex) {
        if (isPermanentFileFailure(ex)) {
            failureStates.put(file, new FailureState(stamp, 1, Instant.MAX, true));
            log.error("File watcher permanently failed on file {} (will skip until file changes): {}",
                    file.getFileName(), ex.getMessage(), ex);
            return;
        }
        FailureState previous = failureStates.get(file);
        int attempts = (previous != null && stamp != null && stamp.equals(previous.stamp()))
                ? previous.attempts() + 1
                : 1;
        long backoffSec = Math.min(MAX_TRANSIENT_BACKOFF_SEC,
                BASE_TRANSIENT_BACKOFF_SEC * (1L << Math.min(attempts - 1, 5)));
        Instant nextRetryAt = now.plusSeconds(backoffSec);
        failureStates.put(file, new FailureState(stamp, attempts, nextRetryAt, false));
        log.error("File watcher failed to ingest file {} (attempt={}, backing off {}s): {}",
                file.getFileName(), attempts, backoffSec, ex.getMessage(), ex);
    }

    private static boolean isPermanentFileFailure(Throwable ex) {
        if (ex instanceof ContentParseException || ex instanceof IllegalArgumentException) {
            return true;
        }
        return ex instanceof RemoteFetchException fetchEx
                && fetchEx.status() == HttpStatus.CONTENT_TOO_LARGE;
    }

    private static FileStamp readFileStamp(Path file) {
        try {
            return new FileStamp(Files.size(file), Files.getLastModifiedTime(file).toMillis());
        } catch (IOException ex) {
            return null;
        }
    }

    static boolean isSupportedFile(Path path) {
        String name = path.getFileName().toString();
        if (name.startsWith(".")) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : SUPPORTED_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }
}
