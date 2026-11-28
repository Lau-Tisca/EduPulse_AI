package com.edupulse.ingestdynamic.watcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.edupulse.ingestdynamic.config.IngestDynamicProperties;
import com.edupulse.ingestdynamic.dto.DynamicIngestResult;
import com.edupulse.ingestdynamic.exception.ContentParseException;
import com.edupulse.ingestdynamic.service.DynamicIngestService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourceDirectoryWatcherTest {

    @TempDir
    Path tempDir;

    @Test
    void scansSupportedFilesSkipsHiddenAndIsolatesPerFileErrors() throws Exception {
        Path unchanged = Files.writeString(tempDir.resolve("a-existing.pdf"), "%PDF-1.4 dummy");
        Path broken = Files.writeString(tempDir.resolve("b-broken.md"), "broken");
        Path updated = Files.writeString(tempDir.resolve("c-updated.md"), "# New Kubernetes doc");
        Files.writeString(tempDir.resolve(".gitkeep"), "");
        Files.writeString(tempDir.resolve("ignored.png"), "binary");

        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, tempDir.toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);

        when(ingestService.ingestLocalFile(unchanged)).thenReturn(new DynamicIngestResult(
                "a-existing", "a-existing.pdf", "abc", 1, 1, 0, 0, DynamicIngestResult.STATUS_SKIPPED, "skipped"));
        when(ingestService.ingestLocalFile(broken)).thenThrow(new RuntimeException("parse error"));
        when(ingestService.ingestLocalFile(updated)).thenReturn(new DynamicIngestResult(
                "c-updated", "c-updated.md", "def", 2, 1, 1, 3, DynamicIngestResult.STATUS_UPDATED, "updated"));

        ResourceDirectoryWatcher watcher = new ResourceDirectoryWatcher(props, ingestService);
        int changed = watcher.scanNow();

        assertThat(changed).isEqualTo(1);
        verify(ingestService).ingestLocalFile(unchanged);
        verify(ingestService).ingestLocalFile(broken);
        verify(ingestService).ingestLocalFile(updated);
        verify(ingestService, never()).ingestLocalFile(tempDir.resolve(".gitkeep"));
        verify(ingestService, never()).ingestLocalFile(tempDir.resolve("ignored.png"));
    }

    @Test
    void returnsZeroQuietlyWhenDirectoryDoesNotExist() {
        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, tempDir.resolve("missing-dir").toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);
        ResourceDirectoryWatcher watcher = new ResourceDirectoryWatcher(props, ingestService);

        assertThat(watcher.scanNow()).isZero();
        verify(ingestService, never()).ingestLocalFile(any());
    }

    @Test
    void skipsDuplicateSanitizedDocIdsAndAllowsSameStemDifferentExtensions() throws Exception {
        Path spacePdf = Files.writeString(tempDir.resolve("k8s guide.pdf"), "%PDF-1.4 a");
        Path underscorePdf = Files.writeString(tempDir.resolve("k8s_guide.pdf"), "%PDF-1.4 b");
        Path sameStemMd = Files.writeString(tempDir.resolve("k8s_guide.md"), "# Markdown guide");

        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, tempDir.toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);
        when(ingestService.ingestLocalFile(any())).thenReturn(new DynamicIngestResult(
                "doc", "src", "abc", 1, null, 1, 1, DynamicIngestResult.STATUS_INGESTED, "ok"));

        ResourceDirectoryWatcher watcher = new ResourceDirectoryWatcher(props, ingestService);
        int changed = watcher.scanNow();

        assertThat(changed).isEqualTo(2);
        verify(ingestService).ingestLocalFile(spacePdf);
        verify(ingestService, never()).ingestLocalFile(underscorePdf);
        verify(ingestService).ingestLocalFile(sameStemMd);
    }

    @Test
    void skipsSymbolicLinksPointingOutsideWatchedDirectory() throws Exception {
        Path watchedDir = Files.createDirectories(tempDir.resolve("watched"));
        Path outsideSecret = Files.writeString(tempDir.resolve("secret.txt"), "DB_PASSWORD=supersecret");
        Path symlink = watchedDir.resolve("leak.txt");

        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, watchedDir.toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);
        ResourceDirectoryWatcher watcher;
        try {
            Files.createSymbolicLink(symlink, outsideSecret);
            watcher = new ResourceDirectoryWatcher(props, ingestService);
        } catch (UnsupportedOperationException | java.io.IOException ex) {
            // Unprivileged Windows disallows OS symlink creation; still exercise the watcher's
            // exact symlink-rejection branch without skipping the test.
            Files.writeString(symlink, "simulated-symlink-entry");
            watcher = new ResourceDirectoryWatcher(props, ingestService, path -> path.equals(symlink));
        }

        assertThat(watcher.scanNow()).isZero();
        verify(ingestService, never()).ingestLocalFile(any());
    }

    @Test
    void skipsPermanentlyFailedFileUntilModifiedOnDisk() throws Exception {
        Path scannedPdf = Files.writeString(tempDir.resolve("scanned.pdf"), "%PDF-1.4 image-only");
        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, tempDir.toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);
        when(ingestService.ingestLocalFile(scannedPdf))
                .thenThrow(new ContentParseException("No extractable text found in PDF"))
                .thenReturn(new DynamicIngestResult(
                        "scanned", "scanned.pdf", "fixed", 1, null, 1, 2, DynamicIngestResult.STATUS_INGESTED, "ok"));

        ResourceDirectoryWatcher watcher = new ResourceDirectoryWatcher(props, ingestService);

        // First scan hits permanent parse error; second scan skips unchanged file.
        assertThat(watcher.scanNow()).isZero();
        assertThat(watcher.scanNow()).isZero();
        verify(ingestService, times(1)).ingestLocalFile(scannedPdf);

        // Modifying the file invalidates the cached failure stamp and retries immediately.
        Files.writeString(scannedPdf, "%PDF-1.4 now-with-extractable-text-longer");
        assertThat(watcher.scanNow()).isEqualTo(1);
        verify(ingestService, times(2)).ingestLocalFile(scannedPdf);
    }

    @Test
    void backsOffTransientFailuresExponentiallyUntilWindowExpires() throws Exception {
        Path quotaFile = Files.writeString(tempDir.resolve("quota-hit.md"), "# Quota doc");
        IngestDynamicProperties props = new IngestDynamicProperties(
                512,
                64,
                new IngestDynamicProperties.Watcher(30, tempDir.toString()),
                IngestDynamicProperties.Ingest.defaults(),
                new IngestDynamicProperties.Webhook("secret")
        );
        DynamicIngestService ingestService = mock(DynamicIngestService.class);
        when(ingestService.ingestLocalFile(quotaFile))
                .thenThrow(new RuntimeException("429 Quota exceeded"))
                .thenReturn(new DynamicIngestResult(
                        "quota-hit.md", "quota-hit.md", "ok", 1, null, 1, 2, DynamicIngestResult.STATUS_INGESTED, "ok"));

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-28T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        ResourceDirectoryWatcher watcher = new ResourceDirectoryWatcher(props, ingestService, Files::isSymbolicLink, mutableClock);

        // Attempt 1 fails with transient error -> 60s backoff.
        assertThat(watcher.scanNow()).isZero();
        // 30s later -> still inside 60s backoff, skipped.
        now.set(now.get().plusSeconds(30));
        assertThat(watcher.scanNow()).isZero();
        verify(ingestService, times(1)).ingestLocalFile(quotaFile);

        // 61s after failure -> backoff elapsed, retried and succeeds.
        now.set(now.get().plusSeconds(31));
        assertThat(watcher.scanNow()).isEqualTo(1);
        verify(ingestService, times(2)).ingestLocalFile(quotaFile);
    }
}
