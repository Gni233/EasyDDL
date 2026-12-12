using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;

internal static class ChatClientLaunch
{
    internal static int Open(string client)
    {
        bool qq = client == "QQ";
        string[] names = qq ? new[] { "QQ" } : new[] { "Weixin", "WeChat" };
        IntPtr existing = ChatWindowInteraction.FindWindow(qq ? "QQ" : "微信", names);
        if (existing != IntPtr.Zero && ChatWindowInteraction.Focus(existing).GetAwaiter().GetResult()) return 0;

        var type = Type.GetTypeFromProgID("WScript.Shell");
        if (type == null) return 1;
        object shell = Activator.CreateInstance(type);
        try
        {
            string[] labels = qq ? new[] { "QQ", "腾讯QQ", "腾讯 QQ" } : new[] { "微信", "Weixin", "WeChat" };
            foreach (var shortcut in Shortcuts(labels))
            {
                string target = ReadShortcut(shell, shortcut);
                if (!IsClient(target, names)) continue;
                using (var process = Process.Start(new ProcessStartInfo(target)
                {
                    UseShellExecute = true,
                    WorkingDirectory = Path.GetDirectoryName(target)
                })) { return 0; }
            }
        }
        finally { Marshal.FinalReleaseComObject(shell); }
        return 3;
    }

    private static string[] Shortcuts(string[] labels)
    {
        var programs = new[] { Environment.SpecialFolder.Programs, Environment.SpecialFolder.CommonPrograms };
        return programs.SelectMany(folder =>
        {
            string path = Environment.GetFolderPath(folder);
            if (!Directory.Exists(path)) return new string[0];
            try { return Directory.GetFiles(path, "*.lnk", SearchOption.AllDirectories); }
            catch (IOException) { return new string[0]; }
            catch (UnauthorizedAccessException) { return new string[0]; }
        }).Where(path => labels.Contains(Path.GetFileNameWithoutExtension(path), StringComparer.OrdinalIgnoreCase)).ToArray();
    }

    private static string ReadShortcut(object shell, string path)
    {
        object link = null;
        try
        {
            link = shell.GetType().InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { path });
            return link.GetType().InvokeMember("TargetPath", BindingFlags.GetProperty, null, link, null) as string;
        }
        catch (COMException) { return null; }
        catch (TargetInvocationException) { return null; }
        finally { if (link != null) Marshal.FinalReleaseComObject(link); }
    }

    private static bool IsClient(string path, string[] names)
    {
        if (String.IsNullOrWhiteSpace(path) || !Path.IsPathRooted(path) || path.StartsWith(@"\\")
            || !names.Any(name => String.Equals(name + ".exe", Path.GetFileName(path), StringComparison.OrdinalIgnoreCase))
            || !File.Exists(path)) return false;
        try
        {
            string company = FileVersionInfo.GetVersionInfo(path).CompanyName ?? "";
            return company.IndexOf("Tencent", StringComparison.OrdinalIgnoreCase) >= 0 || company.Contains("腾讯");
        }
        catch (IOException) { return false; }
        catch (Win32Exception) { return false; }
    }
}
