using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

internal sealed class WindowsEditorDraftStore
{
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("EasyDDL.Windows.CourseEditor.v1");
    internal static readonly JavaScriptSerializer Json = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
    private readonly string path;
    private readonly string mutexName;

    internal WindowsEditorDraftStore(string directory, string key)
    {
        path = Path.Combine(directory, "assignment-editor-drafts", Digest(key) + ".dpapi");
        mutexName = @"Local\EasyDDL-CourseEditor-" + Digest(Path.GetFullPath(path).ToUpperInvariant());
    }

    internal static string Digest(string value)
    {
        using (var hash = SHA256.Create())
            return Convert.ToBase64String(hash.ComputeHash(Encoding.UTF8.GetBytes(value))).Replace('/', '_').Replace('+', '-').TrimEnd('=');
    }

    internal Dictionary<string, Edit> Read() { return Locked(ReadLocked); }

    internal void Replace(string slot, string expected, Edit edit)
    {
        Locked<object>(delegate
        {
            var stored = ReadLocked();
            Edit found;
            string revision = stored.TryGetValue(slot, out found) ? found.revision : null;
            if (revision != expected) throw new IOException("The on-disk draft changed in another window.");
            if (edit == null && found == null) return null;
            if (edit == null) stored.Remove(slot);
            else stored[slot] = edit;
            WriteLocked(stored);
            return null;
        });
    }

    internal HashSet<string> Retire(Dictionary<string, string> versions)
    {
        return Locked(delegate
        {
            var stored = ReadLocked();
            var retired = new HashSet<string>(StringComparer.Ordinal);
            foreach (var submitted in versions)
            {
                Edit candidate;
                if (!stored.TryGetValue(submitted.Key, out candidate) || candidate.revision != submitted.Value) continue;
                stored.Remove(submitted.Key);
                retired.Add(submitted.Key);
            }
            if (retired.Count != 0) WriteLocked(stored);
            return retired;
        });
    }

    private void WriteLocked(Dictionary<string, Edit> stored)
    {
        if (stored.Count == 0) File.Delete(path);
        else EasyDdlBridge.WriteProtected(path, Entropy, Json.Serialize(stored));
    }

    private Dictionary<string, Edit> ReadLocked()
    {
        try
        {
            var records = Json.Deserialize<Dictionary<string, Edit>>(EasyDdlBridge.ReadProtectedText(path, Entropy));
            if (records == null) throw new IOException("Invalid course editor drafts.");
            foreach (var edit in records.Values)
            {
                if (edit == null || edit.baseline == null || edit.text == null || edit.revision == null || edit.files == null)
                    throw new IOException("Invalid course editor draft.");
            }
            return records;
        }
        catch (FileNotFoundException) { return new Dictionary<string, Edit>(StringComparer.Ordinal); }
        catch (DirectoryNotFoundException) { return new Dictionary<string, Edit>(StringComparer.Ordinal); }
    }

    private T Locked<T>(Func<T> read)
    {
        using (var mutex = new Mutex(false, mutexName))
        {
            try
            {
                if (!mutex.WaitOne(500)) throw new IOException("The on-disk draft is in use.");
            }
            catch (AbandonedMutexException) { }
            try { return read(); }
            finally { mutex.ReleaseMutex(); }
        }
    }

    internal sealed class Edit
    {
        public Edit() { }
        public string revision { get; set; }
        public string baseline { get; set; }
        public string text { get; set; }
        public string[] files { get; set; }
        public string origin { get; set; }
    }
}
