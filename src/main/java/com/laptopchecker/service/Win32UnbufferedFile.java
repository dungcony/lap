package com.laptopchecker.service;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.W32APIOptions;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Provides unbuffered Windows file I/O (FILE_FLAG_NO_BUFFERING) so SSD speed benchmarks
 * and fake-capacity verification bypass the Windows standby RAM cache.
 */
public final class Win32UnbufferedFile implements AutoCloseable {
    public static final int SECTOR_ALIGN = 4096;

    private interface RawKernel32 extends Library {
        RawKernel32 INSTANCE = Native.load("kernel32", RawKernel32.class, W32APIOptions.DEFAULT_OPTIONS);

        boolean WriteFile(WinNT.HANDLE hFile, Pointer lpBuffer, int nNumberOfBytesToWrite,
                          IntByReference lpNumberOfBytesWritten, Pointer lpOverlapped);

        boolean ReadFile(WinNT.HANDLE hFile, Pointer lpBuffer, int nNumberOfBytesToRead,
                         IntByReference lpNumberOfBytesRead, Pointer lpOverlapped);
    }

    private final WinNT.HANDLE winHandle;
    private final FileChannel fallbackChannel;

    private Win32UnbufferedFile(WinNT.HANDLE winHandle, FileChannel fallbackChannel) {
        this.winHandle = winHandle;
        this.fallbackChannel = fallbackChannel;
    }

    public static Win32UnbufferedFile openWrite(Path path) throws IOException {
        if (ToolLocator.isWindows()) {
            int flags = WinNT.FILE_FLAG_NO_BUFFERING | WinNT.FILE_FLAG_WRITE_THROUGH;
            WinNT.HANDLE handle = Kernel32.INSTANCE.CreateFile(
                    path.toAbsolutePath().toString(),
                    WinNT.GENERIC_WRITE,
                    0,
                    null,
                    WinNT.CREATE_ALWAYS,
                    flags,
                    null
            );
            if (!WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
                return new Win32UnbufferedFile(handle, null);
            }
        }
        FileChannel ch = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        return new Win32UnbufferedFile(null, ch);
    }

    public static Win32UnbufferedFile openRead(Path path) throws IOException {
        if (ToolLocator.isWindows()) {
            WinNT.HANDLE handle = Kernel32.INSTANCE.CreateFile(
                    path.toAbsolutePath().toString(),
                    WinNT.GENERIC_READ,
                    WinNT.FILE_SHARE_READ,
                    null,
                    WinNT.OPEN_EXISTING,
                    WinNT.FILE_FLAG_NO_BUFFERING,
                    null
            );
            if (!WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
                return new Win32UnbufferedFile(handle, null);
            }
        }
        FileChannel ch = FileChannel.open(path, StandardOpenOption.READ);
        return new Win32UnbufferedFile(null, ch);
    }

    public static final class AlignedBuffer implements AutoCloseable {
        private final Memory backing;
        private final Pointer alignedPointer;
        private final int size;

        public AlignedBuffer(int sizeBytes) {
            if (sizeBytes <= 0 || (sizeBytes % SECTOR_ALIGN) != 0) {
                throw new IllegalArgumentException("Buffer size must be a positive multiple of " + SECTOR_ALIGN);
            }
            this.size = sizeBytes;
            this.backing = new Memory((long) sizeBytes + SECTOR_ALIGN);
            long rawAddr = Pointer.nativeValue(backing);
            long offset = (SECTOR_ALIGN - (rawAddr & (SECTOR_ALIGN - 1L))) & (SECTOR_ALIGN - 1L);
            this.alignedPointer = backing.share(offset, sizeBytes);
        }

        public Pointer pointer() {
            return alignedPointer;
        }

        public int size() {
            return size;
        }

        public void writeBytes(byte[] src, int len) {
            alignedPointer.write(0, src, 0, len);
        }

        public void readBytes(byte[] dst, int len) {
            alignedPointer.read(0, dst, 0, len);
        }

        @Override
        public void close() {
            backing.close();
        }
    }

    public int write(AlignedBuffer buf, int length) throws IOException {
        if (winHandle != null) {
            IntByReference written = new IntByReference();
            if (!RawKernel32.INSTANCE.WriteFile(winHandle, buf.pointer(), length, written, null)) {
                throw new IOException("WriteFile failed with Win32 error " + Kernel32.INSTANCE.GetLastError());
            }
            return written.getValue();
        }
        byte[] tmp = new byte[length];
        buf.readBytes(tmp, length);
        ByteBuffer bb = ByteBuffer.wrap(tmp);
        int total = 0;
        while (bb.hasRemaining()) {
            total += fallbackChannel.write(bb);
        }
        return total;
    }

    public int read(AlignedBuffer buf, int length) throws IOException {
        if (winHandle != null) {
            IntByReference readBytes = new IntByReference();
            if (!RawKernel32.INSTANCE.ReadFile(winHandle, buf.pointer(), length, readBytes, null)) {
                throw new IOException("ReadFile failed with Win32 error " + Kernel32.INSTANCE.GetLastError());
            }
            return readBytes.getValue();
        }
        byte[] tmp = new byte[length];
        ByteBuffer bb = ByteBuffer.wrap(tmp);
        int total = 0;
        while (bb.hasRemaining()) {
            int n = fallbackChannel.read(bb);
            if (n < 0) {
                break;
            }
            total += n;
        }
        if (total > 0) {
            buf.writeBytes(tmp, total);
        }
        return total;
    }

    public void forceToDisk() throws IOException {
        if (winHandle != null) {
            Kernel32.INSTANCE.FlushFileBuffers(winHandle);
        } else if (fallbackChannel != null) {
            fallbackChannel.force(true);
        }
    }

    @Override
    public void close() throws IOException {
        if (winHandle != null) {
            Kernel32.INSTANCE.CloseHandle(winHandle);
        }
        if (fallbackChannel != null) {
            fallbackChannel.close();
        }
    }
}
