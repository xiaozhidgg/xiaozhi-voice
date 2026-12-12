package com.xiaozhi.voice.audio.filter;

import org.lwjgl.system.Library;
import org.lwjgl.system.SharedLibrary;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

import java.util.function.Function;

/** Both microphone backends load only packaged libraries, never a PATH entry. */
final class DspLibrary {
    private DspLibrary() { }

    static String resource(String id, String os, String arch) {
        String cpu = switch (arch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> "unsupported";
        };
        String name = os.toLowerCase(Locale.ROOT);
        if (name.startsWith("windows") && cpu.equals("x64")) return "windows-x64/" + id + ".dll";
        if (name.startsWith("linux") && cpu.equals("x64")) return "linux-x64/lib" + id + ".so";
        if (name.startsWith("mac") && !cpu.equals("unsupported")) return "macos-" + cpu + "/lib" + id + ".dylib";
        return null;
    }

    static long symbol(SharedLibrary lib, String name) {
        long address = lib.getFunctionAddress(name);
        if (address == 0) throw new UnsatisfiedLinkError(name);
        return address;
    }

    // Windows locks a loaded DLL until process exit, so deleteOnExit leaves one copy per run.
    // Publish a complete file once and check its exact contents before every load, even on cache hits.
    static Path windowsLibrary(String id, Path temp, byte[] bundled) throws IOException {
        String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bundled));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        Path dll = temp.toAbsolutePath().resolve("xiaozhi-" + id + "-" + digest + ".dll");
        if (Files.notExists(dll, LinkOption.NOFOLLOW_LINKS)) {
            Path staging = Files.createTempFile(temp, "xiaozhi-" + id + "-", ".tmp");
            try {
                Files.write(staging, bundled);
                Files.move(staging, dll);
            } catch (FileAlreadyExistsException race) {
                // A second game instance published first. Verify its file below.
            } finally {
                Files.deleteIfExists(staging);
            }
        }
        if (!Files.isRegularFile(dll, LinkOption.NOFOLLOW_LINKS) || Files.size(dll) != bundled.length) {
            throw new IOException("Invalid DSP cache entry");
        }
        try (var in = Files.newInputStream(dll, LinkOption.NOFOLLOW_LINKS)) {
            if (!Arrays.equals(bundled, in.readNBytes(bundled.length + 1))) {
                throw new IOException("DSP cache contents differ");
            }
        }
        return dll;
    }

    static <T> T load(String id, Function<SharedLibrary, T> bind) {
        String resource = resource(id, System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
        if (resource == null) return null;
        // Never search PATH or load a file supplied by a server. Extract only our bundled resource.
        try (var source = DspLibrary.class.getResourceAsStream("/xiaozhi/" + id + "/" + resource)) {
            if (source == null) return null;
            Path binary;
            if (resource.endsWith(".dll")) {
                binary = windowsLibrary(id, Path.of(System.getProperty("java.io.tmpdir")), source.readAllBytes());
            } else {
                Path directory = Files.createTempDirectory("xiaozhi-" + id + "-").toAbsolutePath();
                directory.toFile().deleteOnExit();
                binary = directory.resolve(resource.substring(resource.lastIndexOf('/') + 1));
                binary.toFile().deleteOnExit();
                Files.copy(source, binary);
            }
            SharedLibrary lib = Library.loadNative(DspLibrary.class, "xiaozhi-voice", binary.toString());
            try {
                return bind.apply(lib);
            } catch (RuntimeException | LinkageError error) {
                lib.free();
                throw error;
            }
        } catch (IOException | RuntimeException | LinkageError error) {
            System.getLogger(DspLibrary.class.getName()).log(System.Logger.Level.WARNING,
                    id + " unavailable; using fallback: " + error.getClass().getSimpleName());
            return null;
        }
    }
}
