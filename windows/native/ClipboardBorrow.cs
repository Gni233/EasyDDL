using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading;

internal sealed class ClipboardBorrow : IDisposable
{
    private const uint UnicodeText = 13;
    private readonly List<Format> saved = new List<Format>();
    private uint sequence;
    private bool copied;

    internal static ClipboardBorrow Capture()
    {
        if (!OpenClipboard(IntPtr.Zero)) return null;
        var snapshot = new ClipboardBorrow();
        bool complete = false;
        try
        {
            long bytes = 0;
            for (uint previous = 0; ; )
            {
                SetLastError(0);
                uint format = EnumClipboardFormats(previous);
                if (format == 0)
                {
                    if (Marshal.GetLastWin32Error() != 0) return null;
                    break;
                }
                previous = format;
                if (snapshot.saved.Count >= 64 || format == 3 || format == 14 || (format >= 0x80 && format < 0xC000)) return null;
                IntPtr data = GetClipboardData(format);
                if (data == IntPtr.Zero) return null;
                if (format != 2 && format != 9)
                {
                    ulong size = GlobalSize(data).ToUInt64();
                    if (size == 0 || size > 40000000 || (bytes += (long)size) > 40000000) return null;
                }
                IntPtr duplicate = OleDuplicateData(data, (ushort)format, 0);
                if (duplicate == IntPtr.Zero) return null;
                snapshot.saved.Add(new Format { Id = format, Handle = duplicate });
            }
            snapshot.sequence = GetClipboardSequenceNumber();
            complete = true;
            return snapshot;
        }
        finally
        {
            CloseClipboard();
            if (!complete) snapshot.Dispose();
        }
    }

    internal bool Available { get { return GetClipboardSequenceNumber() == sequence; } }

    internal string ReadCopiedText(IntPtr wechatWindow)
    {
        if (Available || !OpenClipboard(IntPtr.Zero)) return null;
        try
        {
            uint expected;
            uint owner;
            GetWindowThreadProcessId(wechatWindow, out expected);
            GetWindowThreadProcessId(GetClipboardOwner(), out owner);
            if (owner == 0 || owner != expected) return null;
            IntPtr handle = GetClipboardData(UnicodeText);
            sequence = GetClipboardSequenceNumber();
            copied = true;
            if (handle == IntPtr.Zero) return "";
            IntPtr text = GlobalLock(handle);
            if (text == IntPtr.Zero) return "";
            try
            {
                int length = (int)Math.Min(GlobalSize(handle).ToUInt64() / 2, 12001);
                string body = Marshal.PtrToStringUni(text, length);
                int end = body.IndexOf('\0');
                if (end < 0 && length >= 12001) return "";
                return (end < 0 ? body : body.Substring(0, end)).Trim();
            }
            finally { GlobalUnlock(handle); }
        }
        finally { CloseClipboard(); }
    }

    public void Dispose()
    {
        if (copied && Available)
        {
            IntPtr window = CreateWindowEx(0, "STATIC", "", 0, 0, 0, 0, 0, new IntPtr(-3), IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
            if (window != IntPtr.Zero)
            {
                try
                {
                    bool opened = false;
                    for (int attempt = 0; attempt < 5 && Available; attempt++)
                    {
                        if (OpenClipboard(window)) { opened = true; break; }
                        Thread.Sleep(25);
                    }
                    if (opened)
                    {
                        try
                        {
                            if (Available && EmptyClipboard()) foreach (var format in saved)
                                if (SetClipboardData(format.Id, format.Handle) != IntPtr.Zero) format.Handle = IntPtr.Zero;
                        }
                        finally { CloseClipboard(); }
                    }
                }
                finally { DestroyWindow(window); }
            }
        }
        foreach (var format in saved)
        {
            if (format.Handle == IntPtr.Zero) continue;
            if (format.Id == 2 || format.Id == 9) DeleteObject(format.Handle);
            else GlobalFree(format.Handle);
        }
        saved.Clear();
    }

    private sealed class Format { internal uint Id; internal IntPtr Handle; }

    [DllImport("user32.dll")] private static extern bool OpenClipboard(IntPtr window);
    [DllImport("user32.dll")] private static extern bool CloseClipboard();
    [DllImport("user32.dll", SetLastError = true)] private static extern uint EnumClipboardFormats(uint previous);
    [DllImport("user32.dll")] private static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll")] private static extern IntPtr GetClipboardOwner();
    [DllImport("user32.dll")] private static extern IntPtr GetClipboardData(uint format);
    [DllImport("user32.dll")] private static extern IntPtr SetClipboardData(uint format, IntPtr data);
    [DllImport("user32.dll")] private static extern bool EmptyClipboard();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr CreateWindowEx(uint style, string className, string name,
        uint windowStyle, int x, int y, int width, int height, IntPtr parent, IntPtr menu, IntPtr instance, IntPtr parameter);
    [DllImport("user32.dll")] private static extern bool DestroyWindow(IntPtr window);
    [DllImport("ole32.dll")] private static extern IntPtr OleDuplicateData(IntPtr handle, ushort format, uint flags);
    [DllImport("kernel32.dll")] private static extern IntPtr GlobalLock(IntPtr handle);
    [DllImport("kernel32.dll")] private static extern bool GlobalUnlock(IntPtr handle);
    [DllImport("kernel32.dll")] private static extern UIntPtr GlobalSize(IntPtr handle);
    [DllImport("kernel32.dll")] private static extern IntPtr GlobalFree(IntPtr handle);
    [DllImport("kernel32.dll")] private static extern void SetLastError(uint error);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(IntPtr handle);
}
