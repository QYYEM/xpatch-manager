package io.xpatch.core;

import java.io.File;
import java.io.RandomAccessFile;

public final class CrashPeek {
    public static final int HEADER_SIZE = 144;
    public static final int FRAME_SIZE = 28;
    public static final int MAP_SIZE = 48;
    public static final int MODULE_SIZE = 85;
    public static final int FOOTER_SIZE = 8;

    public static final int MAX_FRAMES = 64;
    public static final int MAX_MAPS = 128;
    public static final int MAX_MODULES = 16;

    public static final int KIND_HOOK_CORE = 1;
    public static final int KIND_MODULE = 2;
    public static final int KIND_SYSTEM = 3;

    private static final long UNMAPPED = 0xFFFFL;
    private static final int VERSION = 1;

    public static final class Info {
        public final long pid;
        public final long timeMillis;
        public final long signal;
        public final String process;
        public final String threadName;
        public final int topKind;
        public final String topPackage;
        public final String modulePackage;
        public final long moduleOffset;

        Info(long pid, long timeMillis, long signal, String process, String threadName,
             int topKind, String topPackage, String modulePackage, long moduleOffset) {
            this.pid = pid;
            this.timeMillis = timeMillis;
            this.signal = signal;
            this.process = process;
            this.threadName = threadName;
            this.topKind = topKind;
            this.topPackage = topPackage;
            this.modulePackage = modulePackage;
            this.moduleOffset = moduleOffset;
        }
    }

    private CrashPeek() {
    }

    public static Info peek(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "r");
            long fileLength = raf.length();
            if (fileLength < HEADER_SIZE + FOOTER_SIZE) {
                return null;
            }
            byte[] header = new byte[HEADER_SIZE];
            raf.readFully(header);
            if (header[0] != 'X' || header[1] != 'P' || header[2] != 'C' || header[3] != 'R') {
                return null;
            }
            if (u16(header, 4) != VERSION) {
                return null;
            }
            int framesLen = u16(header, 132);
            int mapsLen = u16(header, 134);
            int modulesLen = u16(header, 136);
            long recordSize = u32(header, 140);
            long mapsOffset = HEADER_SIZE + (long) framesLen * FRAME_SIZE;
            long modulesOffset = mapsOffset + (long) mapsLen * MAP_SIZE;
            long expected = modulesOffset + (long) modulesLen * MODULE_SIZE + FOOTER_SIZE;
            if (expected > recordSize || recordSize > fileLength) {
                return null;
            }
            int framesRead = Math.min(framesLen, MAX_FRAMES);
            int mapsRead = Math.min(mapsLen, MAX_MAPS);
            int modulesRead = Math.min(modulesLen, MAX_MODULES);
            byte[] frameBytes = readSection(raf, HEADER_SIZE, framesRead, FRAME_SIZE);
            byte[] mapBytes = readSection(raf, mapsOffset, mapsRead, MAP_SIZE);
            byte[] moduleBytes = readSection(raf, modulesOffset, modulesRead, MODULE_SIZE);
            if (frameBytes == null || mapBytes == null || moduleBytes == null) {
                return null;
            }
            int topKind = 0;
            String topPackage = "";
            for (int i = 0; i < framesRead; i++) {
                int base = i * FRAME_SIZE;
                long mapIndex = u32(frameBytes, base + 24);
                if (mapIndex == UNMAPPED || mapIndex >= mapsLen) {
                    continue;
                }
                int mapBase = (int) mapIndex * MAP_SIZE;
                long start = u64(mapBytes, mapBase);
                long mapOffset = u64(mapBytes, mapBase + 16);
                long moduleId = u32(mapBytes, mapBase + 24);
                String modulePackage = "";
                int moduleKind = 0;
                for (int m = 0; m < modulesRead; m++) {
                    int moduleBase = m * MODULE_SIZE;
                    if (u32(moduleBytes, moduleBase) != moduleId) {
                        continue;
                    }
                    moduleKind = moduleBytes[moduleBase + 4] & 0xFF;
                    modulePackage = stringOf(moduleBytes, moduleBase + 5, 64);
                    break;
                }
                if (topKind == 0) {
                    topKind = moduleKind;
                    topPackage = modulePackage;
                }
                if (moduleKind != KIND_MODULE || modulePackage.length() == 0) {
                    continue;
                }
                long pc = u64(frameBytes, base);
                return new Info(
                        u32(header, 12),
                        u64(header, 28),
                        u32(header, 36),
                        stringOf(header, 52, 64),
                        stringOf(header, 116, 16),
                        topKind,
                        topPackage,
                        modulePackage,
                        mapOffset + (pc - start));
            }
            return new Info(
                    u32(header, 12),
                    u64(header, 28),
                    u32(header, 36),
                    stringOf(header, 52, 64),
                    stringOf(header, 116, 16),
                    topKind,
                    topPackage,
                    "",
                    0L);
        } catch (Throwable th) {
            return null;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readSection(RandomAccessFile raf, long offset, int count, int size)
            throws java.io.IOException {
        byte[] section = new byte[count * size];
        if (section.length == 0) {
            return section;
        }
        raf.seek(offset);
        raf.readFully(section);
        return section;
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFFL)
                | ((bytes[offset + 1] & 0xFFL) << 8)
                | ((bytes[offset + 2] & 0xFFL) << 16)
                | ((bytes[offset + 3] & 0xFFL) << 24);
    }

    private static long u64(byte[] bytes, int offset) {
        return u32(bytes, offset) | (u32(bytes, offset + 4) << 32);
    }

    private static String stringOf(byte[] bytes, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && bytes[end] != 0) {
            end++;
        }
        if (end <= offset) {
            return "";
        }
        try {
            return new String(bytes, offset, end - offset, "UTF-8");
        } catch (Throwable th) {
            return "";
        }
    }
}