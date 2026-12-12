using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Automation;
using System.Windows.Forms;

internal abstract class ChatWindowInteraction
{
    private readonly bool automatic;
    private readonly bool focused;
    private ChatInputActivity activity;
    private Func<IntPtr, bool> trackedWindows;

    protected ChatWindowInteraction(bool automatic, bool focused)
    {
        this.automatic = automatic;
        this.focused = focused;
    }

    protected static void SetScreenCoordinates()
    {
        // Match Windows UI Automation and the screenshot to physical pixels on all monitors.
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch (EntryPointNotFoundException) { }
    }

    protected async Task<int> InSession(string protocol, Func<IntPtr, bool> ownsWindow, Func<Task<int>> scan)
    {
        IntPtr previousWindow = GetForegroundWindow();
        if (focused && (previousWindow == IntPtr.Zero || !ownsWindow(previousWindow)))
            { Console.WriteLine(protocol + "_STATE\tFOCUS"); return 0; }
        uint inputTick = 0;
        if (automatic && (!LastInput(out inputTick) || unchecked((uint)Environment.TickCount - inputTick) < 60000U))
            { Console.WriteLine(protocol + "_STATE\tBUSY"); return 0; }
        Point pointer = Point.Empty;
        bool restorePointer = automatic && GetCursorPos(out pointer);
        using (activity = automatic ? new ChatInputActivity() : null)
        {
            uint currentInputTick;
            if (automatic && (!activity.Available || !LastInput(out currentInputTick) || currentInputTick != inputTick))
                { Console.WriteLine(protocol + "_STATE\tBUSY"); return 0; }
            if (focused && GetForegroundWindow() != previousWindow)
                { Console.WriteLine(protocol + "_STATE\tFOCUS"); return 0; }
            trackedWindows = ownsWindow;
            try { return await scan(); }
            finally
            {
                IntPtr active = GetForegroundWindow();
                if (CanContinue() && active != IntPtr.Zero && ownsWindow(active))
                {
                    if (restorePointer) Send(new[] { PointerMove(pointer) });
                    if (previousWindow != IntPtr.Zero && previousWindow != active) SetForegroundWindow(previousWindow);
                }
            }
        }
    }

    internal static IntPtr FindWindow(string title, params string[] names)
    {
        IntPtr found = IntPtr.Zero;
        EnumWindows(delegate(IntPtr window, IntPtr ignored)
        {
            if (!IsWindowVisible(window)) return true;
            var caption = new StringBuilder(64);
            GetWindowText(window, caption, caption.Capacity);
            if (caption.ToString() != title) return true;
            uint id;
            GetWindowThreadProcessId(window, out id);
            try
            {
                using (var process = Process.GetProcessById((int)id))
                {
                    if (!names.Contains(process.ProcessName, StringComparer.OrdinalIgnoreCase)) return true;
                }
            }
            catch (ArgumentException) { return true; }
            found = window;
            return false;
        }, IntPtr.Zero);
        return found;
    }

    protected static bool SignInVisible(IntPtr window, params string[] signInLabels)
    {
        if (window == IntPtr.Zero) return false;
        try
        {
            var root = AutomationElement.FromHandle(window);
            return root != null
                && !NamedControl(root, "会话列表", "聊天列表", "联系人列表", "聊天记录列表")
                && NamedControl(root, signInLabels);
        }
        catch (ElementNotAvailableException) { return false; }
        catch (InvalidOperationException) { return false; }
    }

    private static bool NamedControl(AutomationElement root, params string[] names)
    {
        var conditions = names.Select(name => (Condition)new PropertyCondition(AutomationElement.NameProperty, name)).ToArray();
        return root.FindFirst(TreeScope.Descendants, new AndCondition(
            new OrCondition(conditions), new PropertyCondition(AutomationElement.IsOffscreenProperty, false))) != null;
    }

    protected static Rectangle Bounds(IntPtr window)
    {
        NativeRect rect;
        if (DwmGetWindowAttribute(window, 9, out rect, Marshal.SizeOf(typeof(NativeRect))) != 0 && !GetWindowRect(window, out rect))
            return Rectangle.Empty;
        var result = Rectangle.FromLTRB(rect.Left, rect.Top, rect.Right, rect.Bottom);
        return Rectangle.Intersect(result, SystemInformation.VirtualScreen);
    }

    internal static async Task<bool> Focus(IntPtr window)
    {
        if (IsActive(window)) return true;
        if (IsIconic(window)) ShowWindow(window, 9);
        SetForegroundWindow(window);
        for (int attempt = 0; attempt < 12; attempt++)
        {
            if (IsActive(window)) return true;
            await Task.Delay(50);
        }
        return false;
    }

    protected Task<bool> FocusForScan(IntPtr window)
    {
        if (!CanContinue()) return Task.FromResult(false);
        if (focused)
        {
            var active = GetForegroundWindow();
            if (active == IntPtr.Zero || !trackedWindows(active)) return Task.FromResult(false);
        }
        return Focus(window);
    }

    protected static bool IsActive(IntPtr window) { return window != IntPtr.Zero && GetForegroundWindow() == window; }

    protected bool CanContinue()
    {
        return !automatic || !activity.UserActive;
    }

    private static bool LastInput(out uint tick)
    {
        var info = new LastInputInfo { Size = (uint)Marshal.SizeOf(typeof(LastInputInfo)) };
        bool success = GetLastInputInfo(ref info);
        tick = info.Time;
        return success;
    }

    protected bool Click(IntPtr window, Point point, bool right = false)
    {
        if (!IsActive(window) || !CanContinue() || !Bounds(window).Contains(point)) return false;
        return Send(new[] { PointerMove(point), MouseInput(right ? 0x0008U : 0x0002U, 0), MouseInput(right ? 0x0010U : 0x0004U, 0) });
    }

    protected bool Type(IntPtr window, string value)
    {
        var inputs = new List<Input>(value.Length * 2);
        foreach (char character in value)
        {
            inputs.Add(KeyboardInput(0, character, 4));
            inputs.Add(KeyboardInput(0, character, 6));
        }
        return IsActive(window) && CanContinue() && Send(inputs.ToArray());
    }

    protected bool Scroll(IntPtr window, Point point, int delta = -360)
    {
        if (!IsActive(window) || !CanContinue() || !Bounds(window).Contains(point)) return false;
        return Send(new[] { PointerMove(point), MouseInput(0x0800, unchecked((uint)delta)) });
    }

    protected bool Shortcut(IntPtr window, ushort key)
    {
        return IsActive(window) && CanContinue() && Send(new[] {
            KeyboardInput(0x11, 0, 0), KeyboardInput(key, 0, 0), KeyboardInput(key, 0, 2), KeyboardInput(0x11, 0, 2) });
    }

    protected bool Escape(IntPtr window)
    {
        return IsActive(window) && CanContinue() && Send(new[] { KeyboardInput(0x1B, 0, 0), KeyboardInput(0x1B, 0, 2) });
    }

    private Input KeyboardInput(ushort key, ushort scan, uint flags)
    {
        return new Input { Type = 1, Data = new InputData { Keyboard = new Key { VirtualKey = key, Scan = scan, Flags = flags, Extra = ChatInputActivity.AutomationTag } } };
    }

    private Input MouseInput(uint flags, uint data, int x = 0, int y = 0)
    {
        return new Input { Data = new InputData { Mouse = new Mouse { X = x, Y = y, Flags = flags, Data = data, Extra = ChatInputActivity.AutomationTag } } };
    }

    private Input PointerMove(Point point)
    {
        Rectangle desktop = SystemInformation.VirtualScreen;
        int x = (int)(((long)(point.X - desktop.Left) * 65536 + desktop.Width / 2) / desktop.Width);
        int y = (int)(((long)(point.Y - desktop.Top) * 65536 + desktop.Height / 2) / desktop.Height);
        return MouseInput(0xC001, 0, x, y);
    }

    private static bool Send(Input[] inputs)
    {
        return SendInput((uint)inputs.Length, inputs, Marshal.SizeOf(typeof(Input))) == inputs.Length;
    }

    private delegate bool EnumWindow(IntPtr window, IntPtr extra);
    [StructLayout(LayoutKind.Sequential)] private struct NativeRect { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] private struct LastInputInfo { public uint Size, Time; }
    [StructLayout(LayoutKind.Sequential)] private struct Key { public ushort VirtualKey, Scan; public uint Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Sequential)] private struct Mouse { public int X, Y; public uint Data, Flags, Time; public UIntPtr Extra; }
    [StructLayout(LayoutKind.Explicit, Size = 32)] private struct InputData { [FieldOffset(0)] public Key Keyboard; [FieldOffset(0)] public Mouse Mouse; }
    [StructLayout(LayoutKind.Sequential)] private struct Input { public uint Type; public InputData Data; }
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindow callback, IntPtr extra);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr window, StringBuilder value, int size);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint id);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr window);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr window, int command);
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr window, out NativeRect rect);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr window, uint attribute, out NativeRect rect, int size);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out Point point);
    [DllImport("user32.dll")] private static extern bool GetLastInputInfo(ref LastInputInfo info);
    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")] private static extern uint SendInput(uint count, Input[] data, int size);
}
