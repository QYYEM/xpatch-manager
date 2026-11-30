package io.xpatch.core.module;

import dalvik.system.PathClassLoader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public class ModuleClassLoader extends PathClassLoader {

    private static final String ZIP_SEP = "!/";

    private final String apkPath;
    private final List<String> nativeDirs;
    private volatile String resolvedAbi;

    public ModuleClassLoader(String dexPath, String librarySearchPath, ClassLoader parent, String apkPath) {
        super(dexPath, librarySearchPath, parent);
        this.apkPath = apkPath;
        this.nativeDirs = splitLibraryPath(librarySearchPath);
    }

    private static List<String> splitLibraryPath(String path) {
        if (path == null || path.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (String part : path.split(File.pathSeparator)) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    private String currentAbi() {
        String cached = resolvedAbi;
        if (cached != null) {
            return cached;
        }
        String abi = "arm64-v8a";
        String[] supported = android.os.Build.SUPPORTED_ABIS;
        if (supported != null && supported.length > 0) {
            abi = supported[0];
        }
        resolvedAbi = abi;
        return abi;
    }

    @Override
    public String findLibrary(String libraryName) {
        String fileName = System.mapLibraryName(libraryName);
        for (String dir : nativeDirs) {
            if (dir.contains(ZIP_SEP)) {
                String[] parts = dir.split(ZIP_SEP, 2);
                if (parts.length != 2) {
                    continue;
                }
                String inner = parts[1] + "/" + fileName;
                if (isStoredEntry(parts[0], inner)) {
                    return parts[0] + ZIP_SEP + inner;
                }
                continue;
            }
            File candidate = new File(dir, fileName);
            if (candidate.isFile()) {
                return candidate.getAbsolutePath();
            }
        }
        if (apkPath != null && isStoredEntry(apkPath, "lib/" + currentAbi() + "/" + fileName)) {
            return apkPath + ZIP_SEP + "lib/" + currentAbi() + "/" + fileName;
        }
        return null;
    }

    private static boolean isStoredEntry(String zipPath, String entryName) {
        try (ZipFile zip = new ZipFile(zipPath)) {
            ZipEntry entry = zip.getEntry(entryName);
            return entry != null && entry.getMethod() == ZipEntry.STORED && entry.getSize() > 0;
        } catch (IOException ignored) {
            return false;
        }
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        InputStream fromParent = super.getResourceAsStream(name);
        if (fromParent != null) {
            return fromParent;
        }
        if (apkPath == null) {
            return null;
        }
        try {
            ZipFile zip = new ZipFile(apkPath);
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                zip.close();
                return null;
            }
            return new ZipEntryStream(zip, zip.getInputStream(entry));
        } catch (IOException ignored) {
            return null;
        }
    }

    @Override
    protected Enumeration<java.net.URL> findResources(String name) {
        List<java.net.URL> out = new ArrayList<>();
        if (apkPath != null) {
            try (ZipFile zip = new ZipFile(apkPath)) {
                if (zip.getEntry(name) != null) {
                    out.add(new java.net.URL("jar:" + new File(apkPath).toURI().toURL() + "!/" + name));
                }
            } catch (IOException ignored) {
            }
        }
        return Collections.enumeration(out);
    }

    private static final class ZipEntryStream extends InputStream {

        private final ZipFile zip;
        private final InputStream inner;

        ZipEntryStream(ZipFile zip, InputStream inner) {
            this.zip = zip;
            this.inner = inner;
        }

        @Override
        public int read() throws IOException {
            return inner.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return inner.read(b, off, len);
        }

        @Override
        public long skip(long n) throws IOException {
            return inner.skip(n);
        }

        @Override
        public int available() throws IOException {
            return inner.available();
        }

        @Override
        public void close() throws IOException {
            try {
                inner.close();
            } finally {
                zip.close();
            }
        }
    }
}
