package dev.buninsil.nexusbuddy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Small dependency-free diagnostic logger. Files are stored beside the mod jar
 * in the instance's mods/nexusbuddy folder.
 */
public final class BuddyLog {
    private static final Object LOCK = new Object();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final Path DIR = Path.of("mods", "nexusbuddy");
    private static final Path MAIN = DIR.resolve("nexusbuddy.log");
    private static final Path ERRORS = DIR.resolve("errors.log");
    private static final Path SESSION = DIR.resolve("session.log");

    private BuddyLog() {}

    public static void info(String message) { write("INFO", message, null); }
    public static void warn(String message) { write("WARN", message, null); }
    public static void error(String message, Throwable error) { write("ERROR", message, error); }
    public static void error(String message) { write("ERROR", message, null); }

    private static void write(String level, String message, Throwable error) {
        StringBuilder line = new StringBuilder()
                .append('[').append(LocalDateTime.now().format(TIME)).append("] [")
                .append(level).append("] [").append(Thread.currentThread().getName()).append("] ")
                .append(message == null ? "(no message)" : message);
        if (error != null) {
            StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            line.append(System.lineSeparator()).append(trace);
        }
        line.append(System.lineSeparator());

        synchronized (LOCK) {
            try {
                Files.createDirectories(DIR);
                Files.writeString(MAIN, line, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                if ("WARN".equals(level) || "ERROR".equals(level)) {
                    Files.writeString(ERRORS, line, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                if (line.toString().contains("SESSION_START")) {
                    Files.writeString(SESSION, line, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
            } catch (IOException io) {
                // Keep the game alive if the filesystem refuses log writes.
                System.err.println("[Nexus Buddy] Cannot write diagnostic log: " + io);
                if (error != null) error.printStackTrace(System.err);
            }
        }
    }

    public static void startSession(String version) {
        info("SESSION_START Nexus Buddy " + version + " | Java " + System.getProperty("java.version")
                + " | OS " + System.getProperty("os.name"));
        info("Log directory: " + DIR.toAbsolutePath().normalize());
    }
}
