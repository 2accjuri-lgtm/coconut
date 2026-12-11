package coconut.modules.macros;

import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class AncientFarmerTrace {
    private static final DateTimeFormatter FILE_TIME =
        DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss").withZone(ZoneOffset.UTC);
    /** Eine Datei hoechstens so gross - dann geht es in der naechsten weiter ({@code -p2}, {@code -p3} ...). */
    private static final long FILE_LIMIT = 32L * 1024 * 1024;
    /** Hoechstens so viele Dateien je Sitzung (~16 x 32 MiB), damit die Platte nicht volllaeuft. */
    private static final int MAX_PARTS = 16;
    private static final int BUFFER_ROWS = 2048;

    private record Row(long elapsedMs, String event, Map<String, ?> fields) {}

    private final long fileLimit;

    AncientFarmerTrace() {
        this(FILE_LIMIT);
    }

    /** Nur fuer Tests: kleinere Dateigrenze. */
    AncientFarmerTrace(long fileLimit) {
        this.fileLimit = fileLimit;
    }

    private final Map<String, Integer> activityTicks = new LinkedHashMap<>();
    /** Nur fuer Tests (Simulator): sieht jedes Ereignis, auch ohne Datei. */
    private java.util.function.BiConsumer<String, Map<String, ?>> tap;
    private volatile LogFile file;
    private volatile LogFile closingFile;
    private boolean coordinates;
    private String activity;
    private String phase;
    private int tickCount;
    private long tickTotalUs;
    private long tickMaxUs;
    private long lastSnapshotAt;

    Path start(Path directory, boolean includeCoordinates, Map<String, ?> context, Consumer<IOException> onError) {
        coordinates = includeCoordinates;
        activityTicks.clear();
        phase = null;
        activity = null;
        tickCount = 0;
        tickTotalUs = 0;
        tickMaxUs = 0;
        lastSnapshotAt = System.nanoTime();
        String id = UUID.randomUUID().toString().substring(0, 8);
        Instant started = Instant.now();
        Path path = directory.resolve("ancient-farmer-" + FILE_TIME.format(started) + "-" + id + ".jsonl");
        LogFile writer = new LogFile(path, id, fileLimit, onError);
        file = writer;
        Map<String, Object> metadata = new LinkedHashMap<>(context);
        metadata.put("schema", 1);
        metadata.put("started_utc", started.toString());
        metadata.put("coordinates", includeCoordinates);
        event("session_start", metadata);
        writer.thread.start();
        return path;
    }

    /** Nur fuer Tests: jedes Ereignis zusaetzlich hierhin (Koordinaten an); zaehlt als Aufzeichnung. */
    void tap(java.util.function.BiConsumer<String, Map<String, ?>> listener) {
        tap = listener;
        coordinates = true;
        lastSnapshotAt = System.nanoTime();
    }

    boolean recording() {
        if (tap != null) return true;
        LogFile writer = file;
        return writer != null && !writer.finished;
    }

    boolean started() {
        return file != null;
    }

    void coordinates(boolean value) {
        if (coordinates != value) {
            coordinates = value;
            event("coordinates_setting", Map.of("enabled", value));
        }
    }

    long beginTick() {
        activity = null;
        return recording() ? System.nanoTime() : 0;
    }

    void work(String value) {
        activity = value;
    }

    String activityOr(String fallback) {
        return activity == null ? fallback : activity;
    }

    void finishTick(long startedAt, String currentPhase, Supplier<Map<String, Object>> snapshot) {
        if (!recording() || startedAt == 0) return;
        long now = System.nanoTime();
        long micros = TimeUnit.NANOSECONDS.toMicros(now - startedAt);
        if (!currentPhase.equals(phase)) {
            event("phase_changed", Map.of("from", phase == null ? "" : phase, "to", currentPhase));
            phase = currentPhase;
        }
        activityTicks.merge(activityOr(currentPhase), 1, Integer::sum);
        tickCount++;
        tickTotalUs += micros;
        tickMaxUs = Math.max(tickMaxUs, micros);
        if (now - lastSnapshotAt >= 1_000_000_000L) recordWindow(now, snapshot.get());
    }

    void event(String name, Map<String, ?> fields) {
        if (tap != null) tap.accept(name, fields);
        LogFile writer = file;
        if (writer != null && !writer.finished && !writer.closeRequested) {
            writer.offer(new Row(writer.elapsedMillis(), name, Map.copyOf(fields)));
        }
    }

    void position(Map<String, Object> fields, String name, BlockPos pos) {
        if (coordinates && pos != null) fields.put(name, List.of(pos.getX(), pos.getY(), pos.getZ()));
    }

    void failure(RuntimeException error) {
        List<String> frames = new ArrayList<>();
        for (StackTraceElement frame : error.getStackTrace()) {
            if (frames.size() >= 10) break;
            frames.add(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
        }
        event("exception", Map.of("type", error.getClass().getName(), "frames", frames));
    }

    void stop(String reason, Map<String, Object> snapshot) {
        LogFile writer = file;
        if (writer == null) return;
        if (tickCount > 0) recordWindow(System.nanoTime(), snapshot);
        event("session_end", Map.of("reason", reason));
        closingFile = writer;
        writer.closeRequested = true;
        file = null;
    }

    void shutdown() {
        LogFile writer = file;
        if (writer != null) {
            event("session_end", Map.of("reason", "client_shutdown"));
            writer.closeRequested = true;
        }
        await(writer);
        if (closingFile != writer) await(closingFile);
    }

    private void recordWindow(long now, Map<String, Object> snapshot) {
        Map<String, Object> fields = new LinkedHashMap<>(snapshot);
        fields.put("window_ms", TimeUnit.NANOSECONDS.toMillis(now - lastSnapshotAt));
        fields.put("ticks", tickCount);
        fields.put("tick_total_us", tickTotalUs);
        fields.put("tick_max_us", tickMaxUs);
        fields.put("activity", Map.copyOf(activityTicks));
        event("sample", fields);
        activityTicks.clear();
        tickCount = 0;
        tickTotalUs = 0;
        tickMaxUs = 0;
        lastSnapshotAt = now;
    }

    private static void await(LogFile writer) {
        if (writer == null) return;
        try {
            writer.thread.join(1500);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class LogFile {
        private final ArrayBlockingQueue<Row> queue = new ArrayBlockingQueue<>(BUFFER_ROWS);
        private final AtomicLong dropped = new AtomicLong();
        private final Thread thread;
        private final String id;
        private final long limit;
        private final long startedNanos = System.nanoTime();
        private volatile boolean closeRequested;
        private volatile boolean finished;

        LogFile(Path path, String id, long limit, Consumer<IOException> onError) {
            this.id = id;
            this.limit = limit;
            thread = Thread.ofPlatform().daemon().name("Coconut-Ancient-Diagnostics")
                .unstarted(() -> write(path, onError));
        }

        void offer(Row row) {
            if (!queue.offer(row)) dropped.incrementAndGet();
        }

        long elapsedMillis() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        }

        /** Datei {@code n} (ab 2) einer Sitzung: gleicher Name mit {@code -pN} vor der Endung. */
        static Path part(Path first, int n) {
            if (n <= 1) return first;
            String name = first.getFileName().toString();
            return first.resolveSibling(name.substring(0, name.length() - ".jsonl".length()) + "-p" + n + ".jsonl");
        }

        private void write(Path path, Consumer<IOException> onError) {
            Gson gson = new Gson();
            boolean limitReached = false;
            try {
                Files.createDirectories(path.getParent());
                Row carry = null;
                for (int n = 1; n <= MAX_PARTS && (carry != null || !closeRequested || !queue.isEmpty()); n++) {
                    try (var writer = Files.newBufferedWriter(part(path, n), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
                        long bytes = 0;
                        long flushAt = System.nanoTime();
                        if (n > 1) bytes += line(writer, json(gson, new Row(elapsedMillis(), "file_part", Map.of("part", n))));
                        boolean full = false;
                        while (carry != null || !closeRequested || !queue.isEmpty()) {
                            Row row = carry != null ? carry : queue.poll(200, TimeUnit.MILLISECONDS);
                            carry = null;
                            if (row != null) {
                                String text = json(gson, row);
                                // Platz fuer die Abschlusszeile lassen; passt es nicht mehr, in der naechsten Datei weiter
                                if (bytes + text.getBytes(StandardCharsets.UTF_8).length + 1 > limit - 512 && bytes > 0) {
                                    carry = row;
                                    full = true;
                                    break;
                                }
                                bytes += line(writer, text);
                            }
                            long now = System.nanoTime();
                            if (now - flushAt >= 1_000_000_000L) {
                                writer.flush();
                                flushAt = now;
                            }
                        }
                        if (full && n == MAX_PARTS) limitReached = true;
                        if (!full || n == MAX_PARTS) {
                            line(writer, json(gson, new Row(elapsedMillis(), "writer_end", Map.of(
                                "lost_rows", dropped.get(), "file_limit_reached", limitReached, "parts", n))));
                            break;
                        }
                        line(writer, json(gson, new Row(elapsedMillis(), "file_continues", Map.of("next_part", n + 1))));
                    }
                }
            } catch (IOException error) {
                onError.accept(error);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                finished = true;
            }
        }

        private static long line(java.io.Writer writer, String text) throws IOException {
            writer.write(text);
            writer.write('\n');
            return text.getBytes(StandardCharsets.UTF_8).length + 1;
        }

        private String json(Gson gson, Row row) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("session", id);
            data.put("t_ms", row.elapsedMs());
            data.put("event", row.event());
            data.putAll(row.fields());
            return gson.toJson(data);
        }
    }
}
