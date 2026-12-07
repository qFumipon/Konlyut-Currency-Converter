using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

internal static class KonlyutLauncher
{
    [STAThread]
    private static int Main()
    {
        string root = AppDomain.CurrentDomain.BaseDirectory;
        string java = Path.Combine(root, "bin", "javaw.exe");
        string appDirectory = Path.Combine(root, "app");
#if KONLYUT_RELEASE
        string app = Path.Combine(appDirectory, "Konlyut.jar");
#else
        string pointer = Path.Combine(appDirectory, "current-jar.txt");
        string selected = File.Exists(pointer) ? File.ReadAllText(pointer).Trim() : "";
        string current = selected.StartsWith("Konlyut-stage-", StringComparison.Ordinal) &&
            selected.EndsWith(".jar", StringComparison.Ordinal) &&
            Path.GetFileName(selected) == selected ? Path.Combine(appDirectory, selected) : "";
        string[] builds = Directory.Exists(appDirectory)
            ? Directory.GetFiles(appDirectory, "Konlyut-stage-*.jar") : new string[0];
        Array.Sort(builds, (left, right) =>
            File.GetLastWriteTimeUtc(right).CompareTo(File.GetLastWriteTimeUtc(left)));
        string app = File.Exists(current) ? current :
            builds.Length > 0 ? builds[0] : Path.Combine(appDirectory, "Konlyut.jar");
#endif
        if (!File.Exists(java) || !File.Exists(app))
        {
            MessageBox.Show("Konlyut runtime or application archive is missing.", "Konlyut");
            return 1;
        }
        try
        {
            string options = "";
#if KONLYUT_PORTABLE
            string data = Path.Combine(root, "data");
            if (!EnsureWritableData(data)) return 1;
            options = "-Dkonlyut.distribution=portable \"-Duser.home=" + data + "\" ";
#elif KONLYUT_RELEASE
            options = "-Dkonlyut.distribution=installer ";
#elif KONLYUT_INTEGRATED_TEST
            options = "-Dkonlyut.integratedTest=true ";
#endif
            var process = new ProcessStartInfo(java, options + "-jar \"" + app + "\"")
            {
                WorkingDirectory = root,
                UseShellExecute = false
            };
#if KONLYUT_PORTABLE
            // Keep persistent native rendering caches in the same folder as the portable profile.
            process.EnvironmentVariables["LOCALAPPDATA"] = data;
#endif
            Process.Start(process);
            return 0;
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, "Konlyut");
            return 1;
        }
    }

#if KONLYUT_PORTABLE
    private static bool EnsureWritableData(string directory)
    {
        try
        {
            Directory.CreateDirectory(directory);
            if ((File.GetAttributes(directory) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("The portable data directory is a link.");
            string probe = Path.Combine(directory, "write-check-" + Guid.NewGuid().ToString("N"));
            using (var stream = new FileStream(probe, FileMode.CreateNew, FileAccess.Write,
                       FileShare.None, 4096, FileOptions.DeleteOnClose))
            {
                stream.WriteByte(0);
            }
            return true;
        }
        catch (Exception)
        {
            bool russian = System.Globalization.CultureInfo.CurrentUICulture.TwoLetterISOLanguageName == "ru";
            MessageBox.Show(russian
                ? "Не удалось записать данные рядом с Konlyut.exe. Распакуйте приложение в папку, доступную для записи, и запустите снова."
                : "Konlyut cannot write its data next to Konlyut.exe. Extract the application to a writable folder and try again.",
                "Konlyut", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return false;
        }
    }
#endif
}
