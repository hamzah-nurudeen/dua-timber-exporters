package com.duatimber.io;

import com.duatimber.tally.ManifestTally;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * NIO.2 utilities for listing manifest files and opening UTF-8 readers,
 * including a per-instance reader counter for stress verification.
 */
public final class ManifestFiles {

    private ManifestFiles() {}

    public static List<Path> listManifests(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.log")) {
            for (Path p : ds) {
                out.add(p);
            }
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    public static BufferedReader openUtf8Reader(Path file) throws IOException {
        Reader raw = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8);
        return new BufferedReader(raw);
    }

    /**
     * Thread-safe ReaderOpener that counts every reader opened and closed without static state.
     */
    public static final class CountingReaderOpener implements ManifestTally.ReaderOpener {

        private final AtomicInteger opened = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        @Override
        public BufferedReader open(Path file) throws IOException {
            Reader raw = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8);
            opened.incrementAndGet();
            return new TrackedBufferedReader(raw, closed);
        }

        public int opened() {
            return opened.get();
        }

        public int closed() {
            return closed.get();
        }
    }

    private static final class TrackedBufferedReader extends BufferedReader {

        private final AtomicInteger closedCounter;

        private TrackedBufferedReader(Reader in, AtomicInteger closedCounter) {
            super(in);
            this.closedCounter = closedCounter;
        }

        @Override
        public void close() throws IOException {
            closedCounter.incrementAndGet();
            super.close();
        }
    }
}
