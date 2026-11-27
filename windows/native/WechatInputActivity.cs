using System;
using System.Runtime.InteropServices;
using System.Threading;

internal sealed class WechatInputActivity : IDisposable
{
    internal static readonly UIntPtr AutomationTag = new UIntPtr(0x4c756f48);
    private static readonly int KeyboardTagOffset = Marshal.OffsetOf(typeof(KeyboardEvent), "Extra").ToInt32();
    private static readonly int MouseTagOffset = Marshal.OffsetOf(typeof(MouseEvent), "Extra").ToInt32();

    private readonly ManualResetEventSlim ready = new ManualResetEventSlim();
    private readonly Thread thread;
    private uint threadId;
    private volatile bool userActive;
    internal bool Available { get; private set; }
    internal bool UserActive { get { return userActive; } }

    internal WechatInputActivity()
    {
        thread = new Thread(Watch) { IsBackground = true };
        thread.Start();
        ready.Wait();
    }

    private void Watch()
    {
        threadId = GetCurrentThreadId();
        Message message;
        PeekMessage(out message, IntPtr.Zero, 0, 0, 0);
        Hook keyboard = (code, kind, data) => Observe(code, kind, data, KeyboardTagOffset);
        Hook mouse = (code, kind, data) => Observe(code, kind, data, MouseTagOffset);
        IntPtr module = GetModuleHandle(null);
        IntPtr keyboardHook = SetWindowsHookEx(13, keyboard, module, 0);
        IntPtr mouseHook = SetWindowsHookEx(14, mouse, module, 0);
        try
        {
            Available = keyboardHook != IntPtr.Zero && mouseHook != IntPtr.Zero;
            ready.Set();
            if (Available)
                while (GetMessage(out message, IntPtr.Zero, 0, 0) > 0) {}
        }
        finally
        {
            if (keyboardHook != IntPtr.Zero) UnhookWindowsHookEx(keyboardHook);
            if (mouseHook != IntPtr.Zero) UnhookWindowsHookEx(mouseHook);
            GC.KeepAlive(mouse);
            GC.KeepAlive(keyboard);
        }
    }

    private IntPtr Observe(int code, IntPtr kind, IntPtr data, int tagOffset)
    {
        // Observe activity only. Let Windows deliver every event unchanged.
        if (code == 0 && Marshal.ReadIntPtr(data, tagOffset).ToInt64() != (long)AutomationTag.ToUInt64()) userActive = true;
        return CallNextHookEx(IntPtr.Zero, code, kind, data);
    }

    public void Dispose()
    {
        if (Available) PostThreadMessage(threadId, 0x0012, UIntPtr.Zero, IntPtr.Zero);
        thread.Join();
        ready.Dispose();
    }

    [StructLayout(LayoutKind.Sequential)] private struct KeyboardEvent { public uint Key, Scan, Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Sequential)] private struct MouseEvent { public int X, Y; public uint Data, Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Sequential)] private struct Message { public IntPtr Window; public uint Id; public UIntPtr WParam; public IntPtr LParam; public uint Time; public int X, Y; }
    private delegate IntPtr Hook(int code, IntPtr kind, IntPtr data);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr GetModuleHandle(string name);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentThreadId();
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr SetWindowsHookEx(int kind, Hook callback, IntPtr module, uint thread);
    [DllImport("user32.dll")] private static extern bool UnhookWindowsHookEx(IntPtr hook);
    [DllImport("user32.dll")] private static extern IntPtr CallNextHookEx(IntPtr hook, int code, IntPtr kind, IntPtr data);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetMessage(out Message value, IntPtr window, uint min, uint max);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool PeekMessage(out Message value, IntPtr window, uint min, uint max, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool PostThreadMessage(uint thread, uint message, UIntPtr data, IntPtr extra);
}
