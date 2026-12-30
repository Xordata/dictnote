// DictNote — портативный блокнот-диктофон. Полностью локальный и ОДНОПРОЦЕССНЫЙ:
// движок распознавания tinyasr встроен через tinyasr.dll (P/Invoke), никакого сервера
// запускать не нужно. Модели в папке models\ рядом с приложением; русский в комплекте,
// остальные языки докачиваются при выборе (зеркало из mirror.txt, фолбэк — HuggingFace).
// Сборка: csc @build.rsp
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

static class Paths
{
    public static string ExeDir { get { return Path.GetDirectoryName(Application.ExecutablePath); } }
    public static string ModelsDir { get { return Path.Combine(ExeDir, "models"); } }
}

static class Program
{
    [STAThread]
    static void Main(string[] argv)
    {
        string file = null, outfile = null, lang = null;
        bool autostart = false;
        for (int i = 0; i < argv.Length; i++)
        {
            if (argv[i] == "--file" && i + 1 < argv.Length) file = argv[++i];
            else if (argv[i] == "--out" && i + 1 < argv.Length) outfile = argv[++i];
            else if (argv[i] == "--lang" && i + 1 < argv.Length) lang = argv[++i];
            else if (argv[i] == "--autostart") autostart = true;
        }
        if (file != null) { Headless(file, outfile, lang); return; }

        bool created;
        Mutex mux = new Mutex(true, "DictNote.Mux", out created);
        if (!created)
        {
            IntPtr h = FindWindowW(null, MainForm.Title);
            if (h != IntPtr.Zero)
            {
                if (IsIconic(h)) ShowWindow(h, 9);
                keybd_event(0x12, 0, 0, IntPtr.Zero); keybd_event(0x12, 0, 2, IntPtr.Zero);
                SetForegroundWindow(h);
            }
            return;
        }

        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        string logDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DictNote");
        Directory.CreateDirectory(logDir);
        Application.ThreadException += delegate(object s, ThreadExceptionEventArgs e)
        {
            try { File.AppendAllText(Path.Combine(logDir, "error.log"), DateTime.Now + " UI " + e.Exception + "\n"); } catch { }
            MessageBox.Show("Ошибка: " + e.Exception.Message, "DictNote", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        };
        AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e)
        {
            try { File.AppendAllText(Path.Combine(logDir, "error.log"), DateTime.Now + " DOM " + e.ExceptionObject + "\n"); } catch { }
        };
        Application.Run(new MainForm(logDir, autostart));
        GC.KeepAlive(mux);
    }

    static void Headless(string file, string outfile, string lang)
    {
        try
        {
            byte[] pcm = WavUtil.ReadPcm16(file);
            float[] f = new float[pcm.Length / 2];
            for (int i = 0; i < f.Length; i++) f[i] = BitConverter.ToInt16(pcm, i * 2) / 32768f;
            string res = DictEngine.TranscribeFile(f, lang != null ? lang : "ru", null);
            if (outfile != null) File.WriteAllText(outfile, res, new UTF8Encoding(false));
            else
            {
                using (StreamWriter sw = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false)))
                { sw.Write(res); sw.Write("\n"); sw.Flush(); }
            }
        }
        catch (Exception ex) { Console.Error.WriteLine(ex.ToString()); Environment.Exit(1); }
        Environment.Exit(0);
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindowW(string cls, string title);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int n);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] static extern void keybd_event(byte vk, byte scan, uint flags, IntPtr extra);
}

// P/Invoke поверх tinyasr.dll (C API v10: tinyasr.h + tinylid.h)
static class Native
{
    const string DLL = "tinyasr.dll";

    [DllImport(DLL)] public static extern uint tinyasr_version();
    [DllImport(DLL)] public static extern IntPtr tinyasr_load_file(string asr_path, string vad_path, byte[] err, UIntPtr err_len);
    [DllImport(DLL)] public static extern int tinyasr_set_para_file(IntPtr m, string para_path, byte[] err, UIntPtr err_len);
    [DllImport(DLL)] public static extern void tinyasr_set_threads(IntPtr m, uint threads);
    [DllImport(DLL)] public static extern IntPtr tinyasr_session_new(IntPtr m, string lang, IntPtr clock, uint beam, int low_cpu, byte[] err, UIntPtr err_len);
    [DllImport(DLL)] public static extern IntPtr tinyasr_file_new(IntPtr m, string lang, uint beam, byte[] err, UIntPtr err_len);
    [DllImport(DLL)] public static extern void tinyasr_file_push(IntPtr f, float[] pcm, UIntPtr n);
    [DllImport(DLL)] public static extern void tinyasr_file_finish(IntPtr f);
    [DllImport(DLL)] public static extern IntPtr tinyasr_file_next(IntPtr f);
    [DllImport(DLL)] public static extern void tinyasr_file_free(IntPtr f);
    [DllImport(DLL)] public static extern IntPtr tinyasr_session_push(IntPtr s, float[] pcm, UIntPtr n);
    [DllImport(DLL)] public static extern IntPtr tinyasr_session_finish(IntPtr s);
    [DllImport(DLL)] public static extern void tinyasr_session_free(IntPtr s);

    [DllImport(DLL)] public static extern IntPtr tinylid_load(byte[] model, UIntPtr len);
    [DllImport(DLL)] public static extern int tinylid_set_vad(IntPtr m, byte[] vad, UIntPtr len);
    [DllImport(DLL)] public static extern void tinylid_set_threads(IntPtr m, uint threads);
    [DllImport(DLL)] public static extern int tinylid_detect(IntPtr m, float[] audio, UIntPtr n, string candidates, byte[] lang_out, UIntPtr lang_len, float[] p_out);

    public static string PtrToUtf8(IntPtr p)
    {
        if (p == IntPtr.Zero) return null;
        int len = 0;
        while (Marshal.ReadByte(p, len) != 0) len++;
        byte[] b = new byte[len];
        Marshal.Copy(p, b, 0, len);
        return Encoding.UTF8.GetString(b);
    }

    public static string Err(byte[] err)
    {
        int len = 0;
        while (len < err.Length && err[len] != 0) len++;
        return Encoding.UTF8.GetString(err, 0, len);
    }
}

// минимальный парсер JSON (события tinyasr: массив объектов со словами)
class MiniJson
{
    string s; int i;
    public static object Parse(string text) { MiniJson p = new MiniJson(); p.s = text; p.i = 0; return p.Value(); }
    void Ws() { while (i < s.Length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\t' || s[i] == '\r')) i++; }
    public object Value()
    {
        Ws();
        if (i >= s.Length) return null;
        char c = s[i];
        if (c == '{') return Obj();
        if (c == '[') return Arr();
        if (c == '"') return Str();
        if (c == 't') { i += 4; return "true"; }
        if (c == 'f') { i += 5; return "false"; }
        if (c == 'n') { i += 4; return null; }
        int st = i;
        while (i < s.Length && ",]} \n\r\t".IndexOf(s[i]) < 0) i++;
        double d;
        return double.TryParse(s.Substring(st, i - st), NumberStyles.Float, CultureInfo.InvariantCulture, out d) ? (object)d : null;
    }
    Dictionary<string, object> Obj()
    {
        var d = new Dictionary<string, object>();
        i++; Ws();
        if (i < s.Length && s[i] == '}') { i++; return d; }
        while (i < s.Length)
        {
            Ws(); string k = Str(); Ws(); if (i < s.Length && s[i] == ':') i++;
            d[k] = Value(); Ws();
            if (i < s.Length && s[i] == ',') { i++; continue; }
            if (i < s.Length && s[i] == '}') { i++; }
            break;
        }
        return d;
    }
    List<object> Arr()
    {
        var l = new List<object>();
        i++; Ws();
        if (i < s.Length && s[i] == ']') { i++; return l; }
        while (i < s.Length)
        {
            l.Add(Value()); Ws();
            if (i < s.Length && s[i] == ',') { i++; continue; }
            if (i < s.Length && s[i] == ']') { i++; }
            break;
        }
        return l;
    }
    string Str()
    {
        var sb = new StringBuilder();
        if (i < s.Length && s[i] == '"') i++;
        while (i < s.Length)
        {
            char c = s[i++];
            if (c == '"') break;
            if (c == '\\' && i < s.Length)
            {
                char e = s[i++];
                if (e == 'n') sb.Append('\n');
                else if (e == 'r') sb.Append('\r');
                else if (e == 't') sb.Append('\t');
                else if (e == 'u' && i + 4 <= s.Length) { sb.Append((char)int.Parse(s.Substring(i, 4), NumberStyles.HexNumber)); i += 4; }
                else sb.Append(e);
            }
            else sb.Append(c);
        }
        return sb.ToString();
    }
}

public static class Packs
{
    public class PackInfo { public string File; public string[] Langs; }

    public static List<PackInfo> Load()
    {
        List<PackInfo> outp = new List<PackInfo>();
        string pj = Path.Combine(Paths.ExeDir, "packs.json");
        if (!File.Exists(pj)) pj = Path.Combine(Paths.ModelsDir, "packs.json");
        if (!File.Exists(pj)) return outp;
        string s = File.ReadAllText(pj);
        int i = 0;
        while (true)
        {
            int fi = s.IndexOf("\"file\"", i, StringComparison.Ordinal);
            if (fi < 0) break;
            int ci = s.IndexOf(':', fi);
            int q1 = s.IndexOf('"', ci + 1);
            int q2 = s.IndexOf('"', q1 + 1);
            if (q1 < 0 || q2 < 0) break;
            string file = Json.Unesc(s.Substring(q1 + 1, q2 - q1 - 1));
            int li = s.IndexOf("\"langs\"", q2, StringComparison.Ordinal);
            int lb = s.IndexOf('[', li);
            int le = s.IndexOf(']', lb);
            List<string> langs = new List<string>();
            int k = lb + 1;
            while (k < le)
            {
                int a = s.IndexOf('"', k);
                if (a < 0 || a >= le) break;
                int b = s.IndexOf('"', a + 1);
                if (b < 0 || b > le) break;
                langs.Add(Json.Unesc(s.Substring(a + 1, b - a - 1)));
                k = b + 1;
            }
            outp.Add(new PackInfo { File = file, Langs = langs.ToArray() });
            i = le;
        }
        return outp;
    }

    public static string FindPackFile(List<PackInfo> packs, string lang)
    {
        foreach (PackInfo p in packs)
            foreach (string c in p.Langs)
                if (c.Equals(lang, StringComparison.OrdinalIgnoreCase)) return p.File;
        foreach (PackInfo p in packs)
            foreach (string c in p.Langs)
                if (c.Split('-', '_')[0].Equals(lang.Split('-', '_')[0], StringComparison.OrdinalIgnoreCase)) return p.File;
        return null;
    }

    public static string AllCodes(List<PackInfo> packs)
    {
        StringBuilder sb = new StringBuilder();
        foreach (PackInfo p in packs)
            foreach (string c in p.Langs)
            { if (sb.Length > 0) sb.Append(','); sb.Append(c); }
        return sb.Length > 0 ? sb.ToString() : "ru,en,uk";
    }
}

static class LangNames
{
    static Dictionary<string, string> map = new Dictionary<string, string>
    {
        {"ru","русский"},{"en","английский"},{"uk","українська"},{"be","белорусский"},{"pl","польский"},
        {"cs","чешский"},{"sk","словацкий"},{"de","немецкий"},{"fr","французский"},{"es","испанский"},
        {"pt","португальский"},{"it","итальянский"},{"ro","румынский"},{"nl","нидерландский"},{"sv","шведский"},
        {"da","датский"},{"is","исландский"},{"el","греческий"},{"tr","турецкий"},{"az","азербайджанский"},
        {"kk","казахский"},{"ky","кыргызский"},{"tg","таджикский"},{"tk","туркменский"},{"fa","персидский"},
        {"hy","армянский"},{"ka","грузинский"},{"he","иврит"},{"ar","арабский"},{"hi","хинди"},{"ur","урду"},
        {"mr","маратхи"},{"bn","бенгальский"},{"pa","панджаби"},{"gu","гуджарати"},{"or","одия"},{"as","ассамский"},
        {"ta","тамильский"},{"te","телугу"},{"kn","каннада"},{"ml","малаялам"},{"si","сингальский"},
        {"my","бирманский"},{"km","кхмерский"},{"th","тайский"},{"lo","лаосский"},{"vi","вьетнамский"},
        {"id","индонезийский"},{"ms","малайский"},{"zh","китайский"},{"ja","японский"},{"yue","кантонский"},
        {"am","амхарский"},{"bg","болгарский"},{"sr","сербский"},{"hr","хорватский"},{"sl","словенский"},
        {"bs","боснийский"},{"mk","македонский"},{"sq","албанский"},{"hu","венгерский"},{"fi","финский"},
        {"et","эстонский"},{"lt","литовский"},{"lv","латышский"},{"mn","монгольский"},{"tt","татарский"},
        {"ba","башкирский"},{"uz","узбекский"},{"no","норвежский"},{"ku","курдский"},{"ne","непальский"},
        {"ps","пушту"},{"sd","синдхи"},
    };
    public static string Get(string code)
    {
        string baseCode = code.Split('-', '_')[0];
        string name;
        if (map.TryGetValue(code, out name)) return name;
        if (map.TryGetValue(baseCode, out name))
        {
            if (code.Length > baseCode.Length) return name + " (" + code.Substring(baseCode.Length + 1) + ")";
            return name;
        }
        return code;
    }
}

static class Json
{
    public static string Unesc(string s)
    {
        if (s.IndexOf('\\') < 0) return s;
        StringBuilder o = new StringBuilder(s.Length);
        for (int i = 0; i < s.Length; i++)
        {
            if (s[i] == '\\' && i + 1 < s.Length)
            {
                char c = s[++i];
                if (c == 'n') o.Append('\n');
                else if (c == 'r') o.Append('\r');
                else if (c == 't') o.Append('\t');
                else if (c == 'u' && i + 4 < s.Length)
                {
                    o.Append((char)int.Parse(s.Substring(i + 1, 4), NumberStyles.HexNumber));
                    i += 4;
                }
                else o.Append(c);
            }
            else o.Append(s[i]);
        }
        return o.ToString();
    }
}

static class WavUtil
{
    public static byte[] ReadPcm16(string path)
    {
        byte[] b = File.ReadAllBytes(path);
        if (b.Length < 44 || b[0] != (byte)'R' || b[1] != (byte)'I' || b[2] != (byte)'F' || b[3] != (byte)'F')
            return b;
        int fmt = 1, data = -1, dlen = 0; ushort ch = 1, bits = 16; uint rate = 16000;
        int i = 12;
        while (i + 8 <= b.Length)
        {
            int sz = BitConverter.ToInt32(b, i + 4);
            if (b[i] == 'f' && b[i + 1] == 'm' && b[i + 2] == 't' && b[i + 3] == ' ')
            {
                fmt = BitConverter.ToUInt16(b, i + 8); ch = BitConverter.ToUInt16(b, i + 10);
                rate = BitConverter.ToUInt32(b, i + 12); bits = BitConverter.ToUInt16(b, i + 22);
            }
            else if (b[i] == 'd' && b[i + 1] == 'a' && b[i + 2] == 't' && b[i + 3] == 'a')
            { data = i + 8; dlen = Math.Min(sz, b.Length - i - 8); }
            i += 8 + sz + (sz & 1);
        }
        if (data < 0) return new byte[0];
        int n = dlen / (bits / 8) / ch;
        short[] mono = new short[n];
        for (int s = 0; s < n; s++)
        {
            int acc = 0;
            for (int c = 0; c < ch; c++)
            {
                int o = data + (s * ch + c) * (bits / 8);
                if (fmt == 3 && bits == 32) acc += (int)(BitConverter.ToSingle(b, o) * 32767.0);
                else acc += BitConverter.ToInt16(b, o);
            }
            mono[s] = (short)(acc / ch);
        }
        short[] outp;
        if (rate == 16000) outp = mono;
        else
        {
            double ratio = rate / 16000.0;
            outp = new short[(int)(n / ratio)];
            for (int k = 0; k < outp.Length; k++)
            {
                double p = k * ratio; int i0 = (int)p; double f = p - i0;
                outp[k] = i0 + 1 < n ? (short)(mono[i0] + (mono[i0 + 1] - mono[i0]) * f) : mono[n - 1];
            }
        }
        byte[] res = new byte[outp.Length * 2];
        Buffer.BlockCopy(outp, 0, res, 0, res.Length);
        return res;
    }
}

// захват с микрофона через winmm waveIn (без ffmpeg); на сломанном MMDevApi не открывается — вызывающий падает на ffmpeg
class WaveInSource : IDisposable
{
    const int BUF = 3200; // 100 мс 16k mono s16
    const uint WAVE_MAPPER = unchecked((uint)-1);
    const uint CALLBACK_EVENT = 0x00000003;
    const uint WHDR_DONE = 0x00000001;

    [StructLayout(LayoutKind.Sequential)]
    struct WAVEFORMATEX
    {
        public ushort wFormatTag; public ushort nChannels; public uint nSamplesPerSec;
        public uint nAvgBytesPerSec; public ushort nBlockAlign; public ushort wBitsPerSample; public ushort cbSize;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct WAVEHDR
    {
        public IntPtr lpData; public uint dwBufferLength; public uint dwBytesRecorded;
        public IntPtr dwUser; public uint dwFlags; public uint dwLoops; public IntPtr lpNext; public IntPtr reserved;
    }
    [DllImport("winmm.dll")] static extern uint waveInGetNumDevs();
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct WAVEINCAPS
    {
        public ushort wMid; public ushort wPid; public uint vDriverVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string szPname;
        public uint Channels; public uint Formats;
    }
    [DllImport("winmm.dll")] static extern int waveInGetDevCapsW(uint dev, out WAVEINCAPS caps, int sz);
    [DllImport("winmm.dll")] static extern int waveInOpen(out IntPtr h, uint dev, ref WAVEFORMATEX f, IntPtr cb, IntPtr user, uint flags);
    [DllImport("winmm.dll")] static extern int waveInPrepareHeader(IntPtr h, ref WAVEHDR w, int sz);
    [DllImport("winmm.dll")] static extern int waveInUnprepareHeader(IntPtr h, ref WAVEHDR w, int sz);
    [DllImport("winmm.dll")] static extern int waveInAddBuffer(IntPtr h, ref WAVEHDR w, int sz);
    [DllImport("winmm.dll")] static extern int waveInStart(IntPtr h);
    [DllImport("winmm.dll")] static extern int waveInStop(IntPtr h);
    [DllImport("winmm.dll")] static extern int waveInReset(IntPtr h);
    [DllImport("winmm.dll")] static extern int waveInClose(IntPtr h);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] static extern IntPtr CreateEventW(IntPtr sa, bool manual, bool init, string name);
    [DllImport("kernel32.dll")] static extern bool SetEvent(IntPtr h);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
    [DllImport("kernel32.dll")] static extern uint WaitForSingleObject(IntPtr h, uint ms);

    IntPtr hWave = IntPtr.Zero, ev = IntPtr.Zero;
    WAVEHDR[] hdrs = new WAVEHDR[2];
    IntPtr[] data = new IntPtr[2];
    int idx;

    public static List<string> DeviceNames()
    {
        List<string> list = new List<string>();
        try
        {
            uint n = waveInGetNumDevs();
            for (uint d = 0; d < n; d++)
            {
                WAVEINCAPS c;
                if (waveInGetDevCapsW(d, out c, Marshal.SizeOf(typeof(WAVEINCAPS))) == 0
                    && !string.IsNullOrEmpty(c.szPname) && !list.Contains(c.szPname)) list.Add(c.szPname);
            }
        }
        catch { }
        return list;
    }

    static uint FindDev(string devName)
    {
        if (string.IsNullOrEmpty(devName)) return WAVE_MAPPER;
        uint n = waveInGetNumDevs();
        for (uint d = 0; d < n; d++)
        {
            WAVEINCAPS c;
            if (waveInGetDevCapsW(d, out c, Marshal.SizeOf(typeof(WAVEINCAPS))) == 0 && c.szPname == devName) return d;
        }
        return WAVE_MAPPER;
    }

    public static WaveInSource TryOpen(string devName)
    {
        uint dev = WAVE_MAPPER;
        try { dev = FindDev(devName); } catch { }
        WaveInSource w = new WaveInSource();
        try { if (w.Open(dev)) return w; }
        catch { }
        w.Dispose();
        if (dev != WAVE_MAPPER) // выбранное устройство исчезло — пробуем системное по умолчанию
        {
            w = new WaveInSource();
            try { if (w.Open(WAVE_MAPPER)) return w; }
            catch { }
            w.Dispose();
        }
        return null;
    }

    bool Open(uint dev)
    {
        ev = CreateEventW(IntPtr.Zero, false, false, null);
        if (ev == IntPtr.Zero) return false;
        WAVEFORMATEX wf = new WAVEFORMATEX();
        wf.wFormatTag = 1; wf.nChannels = 1; wf.nSamplesPerSec = 16000;
        wf.nAvgBytesPerSec = 32000; wf.nBlockAlign = 2; wf.wBitsPerSample = 16; wf.cbSize = 0;
        int rc = waveInOpen(out hWave, dev, ref wf, ev, IntPtr.Zero, CALLBACK_EVENT);
        if (rc != 0 || hWave == IntPtr.Zero) return false;
        for (int i = 0; i < 2; i++)
        {
            data[i] = Marshal.AllocHGlobal(BUF);
            hdrs[i] = new WAVEHDR();
            hdrs[i].lpData = data[i];
            hdrs[i].dwBufferLength = BUF;
            if (waveInPrepareHeader(hWave, ref hdrs[i], Marshal.SizeOf(typeof(WAVEHDR))) != 0) return false;
            if (waveInAddBuffer(hWave, ref hdrs[i], Marshal.SizeOf(typeof(WAVEHDR))) != 0) return false;
        }
        if (waveInStart(hWave) != 0) return false;
        return true;
    }

    public int Read(byte[] buf)
    {
        for (int guard = 0; guard < 20; guard++) // ~10 с тишины от драйвера = устройство потеряно
        {
            WaitForSingleObject(ev, 500);
            if ((hdrs[idx].dwFlags & WHDR_DONE) != 0) break;
            if (guard == 19) return -1;
        }
        int n = (int)hdrs[idx].dwBytesRecorded;
        if (n > buf.Length) n = buf.Length;
        Marshal.Copy(hdrs[idx].lpData, buf, 0, n);
        hdrs[idx].dwFlags = 0;
        hdrs[idx].dwBytesRecorded = 0;
        waveInAddBuffer(hWave, ref hdrs[idx], Marshal.SizeOf(typeof(WAVEHDR)));
        idx = 1 - idx;
        return n;
    }

    public void Dispose()
    {
        if (hWave != IntPtr.Zero)
        {
            waveInStop(hWave);
            waveInReset(hWave);
            for (int i = 0; i < 2; i++)
            {
                if (hdrs[i].lpData != IntPtr.Zero)
                {
                    waveInUnprepareHeader(hWave, ref hdrs[i], Marshal.SizeOf(typeof(WAVEHDR)));
                    Marshal.FreeHGlobal(hdrs[i].lpData);
                    hdrs[i].lpData = IntPtr.Zero;
                }
            }
            waveInClose(hWave);
            hWave = IntPtr.Zero;
        }
        if (ev != IntPtr.Zero) { SetEvent(ev); CloseHandle(ev); ev = IntPtr.Zero; }
    }
}

public class DictEngine
{
    static readonly string DebugLog = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DictNote", "debug.log");
    public static void Log(string s) { try { File.AppendAllText(DebugLog, DateTime.Now.ToString("HH:mm:ss.fff") + " " + s + "\n"); } catch { } }

    static readonly object gate = new object();
    static Dictionary<string, IntPtr> modelCache = new Dictionary<string, IntPtr>();
    static IntPtr lidHandle = IntPtr.Zero;

    public event Action<string> OnLang;
    public event Action<string> OnPartial;
    public event Action<string> OnCommit;
    public event Action<string> OnReplace;
    public event Action<int> OnLevel;
    public event Action<string> OnDone;
    public bool Running;

    string lang, mic, ffmpeg;
    bool waveFirst;
    public bool Times;
    List<Packs.PackInfo> packs;
    Thread capThread;
    volatile bool stopping;
    Process ffProc;

    public DictEngine(string lang, string mic, string ffmpeg, List<Packs.PackInfo> packs, bool waveFirst)
    {
        this.lang = lang; this.mic = mic; this.ffmpeg = ffmpeg; this.packs = packs; this.waveFirst = waveFirst;
    }

    static IntPtr GetModels(string packFile)
    {
        lock (gate)
        {
            IntPtr cached;
            if (modelCache.TryGetValue(packFile, out cached)) return cached;
            string asr = Path.Combine(Paths.ModelsDir, packFile);
            string vad = Path.Combine(Paths.ModelsDir, "silero_vad.onnx");
            byte[] err = new byte[512];
            IntPtr m = Native.tinyasr_load_file(asr, vad, err, (UIntPtr)err.Length);
            if (m == IntPtr.Zero) throw new Exception("модель: " + Native.Err(err));
            string par = Path.Combine(Paths.ModelsDir, "tinypar.tpar");
            if (File.Exists(par)) Native.tinyasr_set_para_file(m, par, err, (UIntPtr)err.Length);
            Native.tinyasr_set_threads(m, 4);
            modelCache[packFile] = m;
            Log("models: загружен " + packFile);
            return m;
        }
    }

    static IntPtr GetLid()
    {
        lock (gate)
        {
            if (lidHandle != IntPtr.Zero) return lidHandle;
            string bin = Path.Combine(Paths.ModelsDir, "tinylid.bin");
            if (!File.Exists(bin)) return IntPtr.Zero;
            byte[] data = File.ReadAllBytes(bin);
            lidHandle = Native.tinylid_load(data, (UIntPtr)data.Length);
            if (lidHandle != IntPtr.Zero)
            {
                string vad = Path.Combine(Paths.ModelsDir, "silero_vad.onnx");
                if (File.Exists(vad))
                {
                    byte[] vb = File.ReadAllBytes(vad);
                    Native.tinylid_set_vad(lidHandle, vb, (UIntPtr)vb.Length);
                }
                Native.tinylid_set_threads(lidHandle, 2);
            }
            return lidHandle;
        }
    }

    // язык -> файл пака; null если язык не найден в packs.json
    public string ResolvePack(string code)
    {
        string f = Packs.FindPackFile(packs, code);
        if (f == null && code == "ru") f = "en-ru-uk.tzf";
        return f;
    }

    public void Start()
    {
        stopping = false; Running = true;
        capThread = new Thread(CapLoop); capThread.IsBackground = true; capThread.Start();
    }

    public void Stop() { stopping = true; }

    void CapLoop()
    {
        IntPtr session = IntPtr.Zero;
        string err = null;
        Stream st = null;
        WaveInSource wi = null;
        try
        {
            if (waveFirst) wi = WaveInSource.TryOpen(mic);
            if (wi != null) Log("cap: waveIn");
            else
            {
                string micName = mic;
                if (micName.Length == 0)
                {
                    List<string> dd = Ff.DshowMics(ffmpeg);
                    if (dd.Count > 0) micName = dd[0];
                }
                if (micName.Length == 0) { err = Ui.NoMicFound; Running = false; if (OnDone != null) OnDone(err); return; }
                Log("cap: запуск " + ffmpeg + " -i audio=" + micName);
                ProcessStartInfo psi = new ProcessStartInfo(ffmpeg,
                    "-hide_banner -v error -f dshow -rtbufsize 1000000 -i \"audio=" + micName +
                    "\" -ac 1 -ar 16000 -f s16le pipe:1");
                psi.UseShellExecute = false;
                psi.RedirectStandardOutput = true;
                psi.CreateNoWindow = true;
                ffProc = Process.Start(psi);
                st = ffProc.StandardOutput.BaseStream;
            }

            string useLang = lang;
            byte[] buf = new byte[3200];
            float[] pre = null; int preN = 0;

            if (lang == "auto")
            {
                // накопить ~3.5 с речи, определить язык среди доступных паков
                pre = new float[56000];
                while (!stopping && preN < pre.Length)
                {
                    int n = wi != null ? wi.Read(buf) : ReadChunk(st, buf);
                    if (n < 0) { err = Ui.NoMic; break; }
                    if (n == 0) break;
                    ReportLevel(buf, n);
                    for (int k = 0; k + 1 < n && preN < pre.Length; k += 2) { pre[preN++] = BitConverter.ToInt16(buf, k) / 32768f; }
                }
                string detected = DetectLang(pre, preN);
                useLang = detected;
            }

            string packFile = ResolvePack(useLang);
            if (packFile == null) { err = "язык " + useLang + " не найден в packs.json"; }
            else if (!File.Exists(Path.Combine(Paths.ModelsDir, packFile))) { err = "pack-missing:" + packFile; }
            if (err != null) { Running = false; if (OnDone != null) OnDone(err); return; }

            IntPtr models = GetModels(packFile);
            byte[] serr = new byte[512];
            session = Native.tinyasr_session_new(models, useLang, IntPtr.Zero, 0, 0, serr, (UIntPtr)serr.Length);
            if (session == IntPtr.Zero) { Running = false; if (OnDone != null) OnDone("сессия: " + Native.Err(serr)); return; }
            if (OnLang != null) OnLang(useLang);

            if (pre != null && preN > 0) HandleEvents(session, pre, preN);

            while (!stopping)
            {
                int n = wi != null ? wi.Read(buf) : ReadChunk(st, buf);
                if (n < 0) { err = Ui.NoMic; break; }
                if (n == 0) { Log("cap: EOF"); break; }
                ReportLevel(buf, n);
                float[] f = new float[n / 2];
                for (int k = 0; k < f.Length; k++) f[k] = BitConverter.ToInt16(buf, k * 2) / 32768f;
                HandleEvents(session, f, f.Length);
            }
        }
        catch (Exception ex) { err = "захват: " + ex.Message; Log("cap: " + err); }
        finally
        {
            if (wi != null) wi.Dispose();
            try { if (ffProc != null && !ffProc.HasExited) ffProc.Kill(); } catch { }
            if (session != IntPtr.Zero)
            {
                string fin = Native.PtrToUtf8(Native.tinyasr_session_finish(session));
                if (fin != null) HandleRaw(session, fin);
                Native.tinyasr_session_free(session);
            }
            Running = false;
            Log("engine: done err=" + (err ?? "null"));
            if (OnDone != null) OnDone(err);
        }
    }

    int ReadChunk(Stream st, byte[] buf)
    {
        try { return st.Read(buf, 0, buf.Length); }
        catch (Exception ex) { Log("cap: read err " + ex.Message); return 0; }
    }

    string DetectLang(float[] audio, int n)
    {
        IntPtr lid = GetLid();
        if (lid == IntPtr.Zero || n < 16000) return "ru";
        byte[] langOut = new byte[32];
        float[] pOut = new float[1];
        int rc = Native.tinylid_detect(lid, audio, (UIntPtr)n, Packs.AllCodes(packs), langOut, (UIntPtr)langOut.Length, pOut);
        string det = rc == 1 ? Native.Err(langOut) : "";
        float p = pOut[0];
        Log("lid: " + det + " p=" + p.ToString("0.00", CultureInfo.InvariantCulture));
        if (det.Length == 0 || (p < 0.75f && ResolvePack("ru") != null)) return "ru";
        return det;
    }

    void HandleEvents(IntPtr session, float[] f, int n)
    {
        string json = Native.PtrToUtf8(Native.tinyasr_session_push(session, f, (UIntPtr)n));
        if (json != null) HandleRaw(session, json);
    }

    void HandleRaw(IntPtr session, string json)
    {
        object o;
        try { o = MiniJson.Parse(json); } catch { return; }
        List<object> arr = o as List<object>;
        if (arr == null) return;
        foreach (object ev in arr)
        {
            Dictionary<string, object> d = ev as Dictionary<string, object>;
            if (d == null) continue;
            object tv; d.TryGetValue("type", out tv);
            string type = tv as string; if (type == null) continue;
            if (type == "commit")
            {
                string t = Words(d, "words");
                if (t.Length > 0)
                {
                    if (Times) { double st = FirstStart(d, "words"); if (st >= 0) t = "(" + FmtT(st) + ") " + t; }
                    if (OnCommit != null) OnCommit(t);
                }
            }
            else if (type == "replace")
            {
                string t = Times ? ParaWithTimes(d, "words") : Words(d, "words");
                if (OnReplace != null) OnReplace(t);
            }
            else if (type == "partial")
            {
                string t = (Words(d, "open") + " " + Words(d, "tail")).Trim();
                if (OnPartial != null) OnPartial(t);
            }
        }
    }

    static string Words(Dictionary<string, object> d, string key)
    {
        object w; if (!d.TryGetValue(key, out w)) return "";
        List<object> l = w as List<object>; if (l == null) return "";
        StringBuilder sb = new StringBuilder();
        foreach (object x in l)
        {
            Dictionary<string, object> dd = x as Dictionary<string, object>; if (dd == null) continue;
            object t; dd.TryGetValue("text", out t);
            string s = t as string; if (string.IsNullOrEmpty(s)) continue;
            if (sb.Length > 0) sb.Append(' ');
            sb.Append(s);
        }
        return sb.ToString();
    }

    void ReportLevel(byte[] pcm, int n)
    {
        if (OnLevel == null || n < 4) return;
        long acc = 0; int cnt = 0;
        for (int i = 0; i + 1 < n; i += 2) { int s = BitConverter.ToInt16(pcm, i); acc += s * s; cnt++; }
        double rms = Math.Sqrt((double)acc / Math.Max(1, cnt));
        OnLevel(Math.Max(0, Math.Min(100, (int)(rms / 8000.0 * 100.0))));
    }

    // headless: распознать файл целиком (для --file, вкладки «Расшифровка» и скриптов)
    public static volatile bool FileCancel;
    public static string TranscribeFile(float[] audio, string lang, Action<int> progress)
    {
        return TranscribeFile(audio, lang, progress, true, null);
    }
    public static string TranscribeFile(float[] audio, string lang, Action<int> progress, bool withTime)
    {
        return TranscribeFile(audio, lang, progress, withTime, null);
    }
    public static string TranscribeFile(float[] audio, string lang, Action<int> progress, bool withTime, Action<string> live)
    {
        FileCancel = false;
        List<Packs.PackInfo> packs = Packs.Load();
        string useLang = lang;
        if (lang == "auto")
        {
            IntPtr lid = GetLid();
            useLang = "ru";
            if (lid != IntPtr.Zero)
            {
                byte[] langOut = new byte[32]; float[] pOut = new float[1];
                int rc = Native.tinylid_detect(lid, audio, (UIntPtr)audio.Length, Packs.AllCodes(packs), langOut, (UIntPtr)langOut.Length, pOut);
                if (rc == 1) useLang = Native.Err(langOut);
            }
        }
        string packFile = Packs.FindPackFile(packs, useLang);
        if (packFile == null && useLang == "ru") packFile = "en-ru-uk.tzf";
        if (packFile == null) throw new Exception("язык " + useLang + " не найден в packs.json");
        if (!File.Exists(Path.Combine(Paths.ModelsDir, packFile))) throw new Exception("pack-missing:" + packFile);
        IntPtr models = GetModels(packFile);
        byte[] serr = new byte[512];
        // скользящее окно tinyasr_file_* — линейная скорость на длинных записях
        // (обычный session копит контекст и на длинном файле деградирует квадратично)
        IntPtr ff = Native.tinyasr_file_new(models, useLang, 0, serr, (UIntPtr)serr.Length);
        if (ff == IntPtr.Zero) throw new Exception("файл: " + Native.Err(serr));
        StringBuilder res = new StringBuilder();
        int chunk = 16000;
        for (int off = 0; off < audio.Length; off += chunk)
        {
            if (FileCancel) { Native.tinyasr_file_free(ff); throw new Exception("отменено"); }
            int len = Math.Min(chunk, audio.Length - off);
            float[] f = new float[len];
            Array.Copy(audio, off, f, 0, len);
            Native.tinyasr_file_push(ff, f, (UIntPtr)len);
            DrainFilePieces(ff, res, withTime, live);
            if (progress != null) progress((int)(off * 100L / audio.Length));
        }
        if (FileCancel) { Native.tinyasr_file_free(ff); throw new Exception("отменено"); }
        Native.tinyasr_file_finish(ff);
        DrainFilePieces(ff, res, withTime, live);
        Native.tinyasr_file_free(ff);
        return res.ToString().Trim();
    }

    // tinyasr_file_next выдаёт готовые куски [{"text","start","end"}] (слова/фразы);
    // собираем в строки: предложение = строка, таймкод в начале строки
    static void DrainFilePieces(IntPtr ff, StringBuilder res, bool withTime, Action<string> live)
    {
        bool got = false;
        while (true)
        {
            string json = Native.PtrToUtf8(Native.tinyasr_file_next(ff));
            if (json == null || json.Length == 0) break;
            object o; try { o = MiniJson.Parse(json); } catch { break; }
            List<object> arr = o as List<object>; if (arr == null) break;
            foreach (object x in arr)
            {
                Dictionary<string, object> d = x as Dictionary<string, object>; if (d == null) continue;
                object tv; d.TryGetValue("text", out tv);
                string t = (tv as string ?? "").Trim();
                if (t.Length == 0) continue;
                double sd = -1;
                object st; d.TryGetValue("start", out st);
                if (st is double) sd = (double)st;
                else if (st is long) sd = (long)st;
                foreach (string w in t.Split(new char[] { ' ', '\t', '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries))
                {
                    bool atStart = res.Length == 0 || res[res.Length - 1] == '\n';
                    if (atStart) { if (withTime && sd >= 0) res.Append("(" + FmtT(sd) + ") "); }
                    else res.Append(" ");
                    res.Append(w);
                    if (w.EndsWith(".") || w.EndsWith("!") || w.EndsWith("?") || w.EndsWith("…"))
                    { res.Append("\n"); }
                }
                got = true;
            }
        }
        if (got && live != null) live(res.ToString());
    }

    static double FirstStart(Dictionary<string, object> d, string key)
    {
        object w; if (!d.TryGetValue(key, out w)) return -1;
        List<object> l = w as List<object>; if (l == null || l.Count == 0) return -1;
        foreach (object x in l)
        {
            Dictionary<string, object> dd = x as Dictionary<string, object>; if (dd == null) continue;
            object t; if (dd.TryGetValue("start", out t))
            {
                if (t is double) return (double)t;
                if (t is long) return (long)t;
            }
        }
        return -1;
    }

    public static string FmtT(double s)
    {
        int t = (int)(s + 0.5);
        if (t >= 3600) return string.Format("{0}:{1:00}:{2:00}", t / 3600, (t / 60) % 60, t % 60);
        return string.Format("{0}:{1:00}", t / 60, t % 60);
    }

    // текст replace-события с таймкодами: слова разбиты на абзацы маркером \n\n в тексте слова
    static string ParaWithTimes(Dictionary<string, object> d, string key)
    {
        object w; if (!d.TryGetValue(key, out w)) return "";
        List<object> l = w as List<object>; if (l == null) return "";
        StringBuilder para = new StringBuilder();
        double paraStart = -1;
        List<string> paras = new List<string>();
        foreach (object x in l)
        {
            Dictionary<string, object> dd = x as Dictionary<string, object>; if (dd == null) continue;
            object tt; dd.TryGetValue("text", out tt);
            string s = tt as string; if (string.IsNullOrEmpty(s)) continue;
            object st; dd.TryGetValue("start", out st);
            if (paraStart < 0 && st != null) paraStart = st is double ? (double)st : (double)(long)st;
            if (s.Contains("\n\n"))
            {
                para.Append(s.Replace("\n\n", " "));
                string p = para.ToString().Trim();
                if (p.Length > 0) paras.Add((paraStart >= 0 ? "(" + FmtT(paraStart) + ") " : "") + p);
                para.Length = 0; paraStart = -1;
            }
            else
            {
                if (para.Length > 0) para.Append(' ');
                para.Append(s);
            }
        }
        string last = para.ToString().Trim();
        if (last.Length > 0) paras.Add((paraStart >= 0 ? "(" + FmtT(paraStart) + ") " : "") + last);
        return string.Join("\n\n", paras.ToArray());
    }

    static void Collect(string json, StringBuilder res)
    {
        Collect(json, res, false, null);
    }
    static void Collect(string json, StringBuilder res, bool withTime, Action<string> live)
    {
        if (json == null) return;
        object o; try { o = MiniJson.Parse(json); } catch { return; }
        List<object> arr = o as List<object>; if (arr == null) return;
        bool changed = false;
        foreach (object ev in arr)
        {
            Dictionary<string, object> d = ev as Dictionary<string, object>; if (d == null) continue;
            object tv; d.TryGetValue("type", out tv);
            string type = tv as string;
            if (type == "commit")
            {
                string t = Words(d, "words");
                if (t.Length > 0)
                {
                    if (res.Length > 0) res.Append(withTime ? "\n" : " ");
                    if (withTime) { double st = FirstStart(d, "words"); if (st >= 0) res.Append("(" + FmtT(st) + ") "); }
                    res.Append(t);
                    changed = true;
                }
            }
            else if (type == "replace")
            {
                res.Length = 0;
                res.Append(withTime ? ParaWithTimes(d, "words") : Words(d, "words"));
                changed = true;
            }
        }
        if (changed && live != null) live(res.ToString());
    }
}

static class Ui
{
    public const string Title = "Диктовка — DictNote";
    public const string TabDict = "Диктовка";
    public const string TabFile = "Расшифровка";
    public const string TabHelp = "Справка";
    public const string BtnStart = "● Начать";
    public const string BtnStop = "■ Стоп";
    public const string BtnSave = "Сохранить...";
    public const string BtnClear = "Очистить";
    public const string BtnBrowse = "Обзор...";
    public const string BtnRun = "Расшифровать";
    public const string BtnSaveFile = "Сохранить txt...";
    public const string LblLang = " язык:";
    public const string LblFile = "Файл:";
    public const string LblLang2 = "Язык:";
    public const string AutoLang = "авто (определить)";
    public const string Ready = "готов";
    public const string Model = "модель...";
    public const string Restored = "восстановлено из автосохранения";
    public const string SettingsSaved = "настройки сохранены";
    public const string Settings = "Настройки...";
    public const string About = "О программе...";
    public const string Version = "1.0";
    public const string BtnStopFile = "■ Стоп";
    public const string Canceling = "отменяю...";
    public const string Cancelled = "отменено";
    public const string CapTimes = "Таймкоды при диктовке";
    public const string CapAutoLang = "Автоопределение языка (при диктовке)";
    public const string DictatingFmt = "диктуем ({0})";
    public const string StoppedFmt = "остановлено: {0}";
    public const string DownloadingFmt = "нет модели — скачиваю {0} ...";
    public const string DownloadPctFmt = "скачиваю {0}: {1}%";
    public const string Downloaded = "модель скачана — начинаю";
    public const string DownloadFailedFmt = "скачивание не удалось: {0}";
    public const string ChooseFile = "сначала выберите файл";
    public const string Reading = "читаю...";
    public const string TranscribingFmt = "расшифровываю {0}%";
    public const string DoneFmt = "готово: {0} символов";
    public const string NeedFfmpeg = "для форматов кроме wav нужен ffmpeg.exe";
    public const string FfmpegNeededTitle = "DictNote — нужен ffmpeg";
    public const string FfmpegNeededBody =
        "Для форматов кроме wav нужен ffmpeg (он конвертирует аудио). В системе он не найден.\n\n" +
        "Установить бесплатно через winget? Откроется окно установки, это минута-две.";
    public const string InstallingFfmpeg = "устанавливаю ffmpeg через winget...";
    public const string FfmpegInstalled = "ffmpeg установлен — нажми «Расшифровать» снова";
    public const string FfmpegInstallFailed = "не вышло: скачай ffmpeg вручную (github.com/BtbN/FFmpeg-Builds) и положи рядом с приложением";
    public const string NoMic = "нет сигнала с микрофона (устройство отключено?)";
    public const string NoMicFound = "микрофон не найден — выберите его в «Настройках»";
    public const string ClearConfirm = "Очистить текст?";
    public const string DictRunningExit = "Диктовка идёт. Всё равно выйти?";
    public const string ErrStart = "Не удалось начать: ";
    public const string MicDefault = "(системный по умолчанию)";
    public const string SettingsTitle = "Настройки DictNote";
    public const string CapAutosave = "Автосохранять текст в файл";
    public const string CapInterval = "Интервал:";
    public const string CapCapture = "Способ захвата микрофона:";
    public const string CapMic = "Микрофон:";
    public const string CapMirror = "Зеркало моделей:";
    public const string CapMirrorHint = "(URL http-сервера с файлами .tzf; пусто — скачивать с HuggingFace)";
    public const string Ok = "ОК";
    public const string Cancel = "Отмена";
    public const string Copied = "скопировано";
    public const string TipSave = "Сохранить в файл";
    public const string TipCopy = "Скопировать в буфер обмена";
    public const string IconSave = "\uE74E";  // Segoe MDL2 Assets
    public const string IconCopy = "\uE8C8";   // Segoe MDL2 Assets
    public const string FfMissingFor = "для форматов кроме wav нужен ffmpeg.exe (положите рядом с приложением или добавьте в PATH)";
    public const string TabTransl = "Перевод";
    public const string LblFrom = "С:";
    public const string LblTo = "В:";
    public const string BtnTrans = "Перевести";
    public const string TransBusy = "перевод...";
    public const string TransDone = "переведено";
    public const string TransEmpty = "нечего переводить";
    public const string TransErrPrefix = "Ошибка: ";
    public const string NoPython = "Python не найден. Установите Python 3.12 или укажите путь в реестре: HKCU\\Software\\DictNote\\Python";
    public const string NoTranslDir = "файлы перевода не найдены (нужны transl_server.py и папка models)";
    public const string TranslDied = "процесс перевода завершился (проверьте Python и ctranslate2)";
    public const string EngineMissingFmt = "Модель движка «{0}» не скачана — положите её в папку с моделями перевода";
    public const string CapTransEngine = "Движок перевода:";
    public const string NllbAsk = "Модель NLLB (~630 МБ, один раз) ещё не скачана.\nСкачать сейчас? Перевод будет доступен по окончании.";
    public const string NllbDlFmt = "модель NLLB: {0} — {1}%";
    public const string NllbDone = "модель NLLB скачана — можно переводить";
    public const string NllbFail = "скачивание NLLB не удалось: ";
}

static class Dpi
{
    [DllImport("user32.dll")] static extern uint GetDpiForSystem();
    public static readonly float Scale = Normalize();
    static float Normalize()
    {
        uint d = 96;
        try { d = GetDpiForSystem(); } catch { }
        if (d < 96) d = 96;
        return d / 96f;
    }
}

// ---------- Перевод: сайдкар python + CTranslate2 (JSON-lines через stdin/stdout) ----------
class TItem
{
    public string Code; public string Name;
    public TItem(string c, string n) { Code = c; Name = n; }
    public override string ToString() { return Name; }
}

static class TranslLangs
{
    // коды ровно из shared_vocabulary.json данной конверсии NLLB (202 шт.)
    public static readonly string[] Codes = new string[] {
        "rus_Cyrl","eng_Latn","ukr_Cyrl","bel_Cyrl","pol_Latn","deu_Latn","fra_Latn",
        "spa_Latn","ita_Latn","por_Latn","nld_Latn","swe_Latn","fin_Latn","ell_Grek","ces_Latn",
        "slk_Latn","slv_Latn","hrv_Latn","srp_Cyrl","mkd_Cyrl","bul_Cyrl","ron_Latn","hun_Latn",
        "tur_Latn","azj_Latn","kaz_Cyrl","kir_Cyrl","tat_Cyrl","bak_Cyrl","uzn_Latn","uig_Arab",
        "khk_Cyrl","hye_Armn","kat_Geor","heb_Hebr","arb_Arab","pes_Arab","urd_Arab",
        "hin_Deva","ben_Beng","tam_Taml","tha_Thai","lao_Laoo","vie_Latn","ind_Latn","zsm_Latn",
        "zho_Hans","yue_Hant","jpn_Jpan","kor_Hang","swh_Latn","amh_Ethi" };
    public static readonly string[] Names = new string[] {
        "русский","английский","украинский","белорусский","польский","немецкий","французский",
        "испанский","итальянский","португальский","нидерландский","шведский","финский","греческий",
        "чешский","словацкий","словенский","хорватский","сербский","македонский","болгарский",
        "румынский","венгерский","турецкий","азербайджанский","казахский","киргизский","татарский",
        "башкирский","узбекский","уйгурский","монгольский","армянский","грузинский","иврит",
        "арабский","персидский","урду","хинди","бенгальский","тамильский","тайский","лаосский",
        "вьетнамский","индонезийский","малайский","китайский","кантонский","японский","корейский",
        "суахили","амхарский" };
    // язык ASR (ISO) -> код NLLB
    public static string FromAsr(string iso)
    {
        switch ((iso ?? "").ToLowerInvariant())
        {
            case "ru": return "rus_Cyrl";
            case "en": return "eng_Latn";
            case "uk": return "ukr_Cyrl";
            case "de": return "deu_Latn";
            case "fr": return "fra_Latn";
            case "es": return "spa_Latn";
            case "it": return "ita_Latn";
            case "pt": return "por_Latn";
            case "pl": return "pol_Latn";
            case "tr": return "tur_Latn";
            case "ar": return "arb_Arab";
            case "he": return "heb_Hebr";
            case "zh": return "zho_Hans";
            case "ja": return "jpn_Jpan";
            case "ko": return "kor_Hang";
            default: return "rus_Cyrl";
        }
    }
}

// NLLB-модель: проверка наличия и докачка (только десктоп, ~630 МБ один раз)
static class Nllb
{
    public static readonly string[] Files = new string[] {
        "config.json", "generation_config.json", "sentencepiece.bpe.model",
        "shared_vocabulary.json", "special_tokens_map.json", "model.bin" };
    public const string Base = "https://huggingface.co/Younicorn/nllb-200-distilled-600M-CT2/resolve/main/int8_float16/";
    public static string Dir
    {
        get { string d = TranslClient.FindServer(); return d == null ? null : Path.Combine(d, "models", "nllb"); }
    }
    public static bool Present()
    {
        string d = Dir;
        return d != null && File.Exists(Path.Combine(d, "model.bin")) &&
               File.Exists(Path.Combine(d, "sentencepiece.bpe.model"));
    }
}

class TranslClient
{
    public bool Ready;
    public Dictionary<string, bool> Engines = new Dictionary<string, bool>();
    Process proc;
    StreamWriter si;
    object wlock = new object();
    Dictionary<int, Action<bool, string>> pending = new Dictionary<int, Action<bool, string>>();
    int nextId;
    MainForm ui;

    public TranslClient(MainForm owner) { ui = owner; }

    public static string FindPython()
    {
        string p = Reg.Get("Python", "");
        if (p.Length > 0 && File.Exists(p)) return p;
        string def = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            @"Programs\Python\Python312\python.exe");
        if (File.Exists(def)) return def;
        foreach (string dir in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';'))
        {
            try { string cand = Path.Combine(dir.Trim(), "python.exe"); if (dir.Length > 0 && File.Exists(cand)) return cand; }
            catch { }
        }
        return null;
    }

    public static string FindServer()
    {
        string d = Reg.Get("TranslDir", "");
        if (d.Length > 0 && File.Exists(Path.Combine(d, "transl_server.py"))) return d;
        string local = Path.Combine(Paths.ExeDir, "transl");
        if (File.Exists(Path.Combine(local, "transl_server.py"))) return local;
        string dev = @"U:\AISess\transl";
        if (File.Exists(Path.Combine(dev, "transl_server.py"))) return dev;
        return null;
    }

    public bool Running { get { return proc != null && !proc.HasExited; } }

    public bool Start(out string err)
    {
        err = null;
        if (Running) return true;
        Ready = false;
        string py = FindPython();
        string dir = FindServer();
        if (py == null) { err = Ui.NoPython; return false; }
        if (dir == null) { err = Ui.NoTranslDir; return false; }
        ProcessStartInfo psi = new ProcessStartInfo(py,
            "\"" + Path.Combine(dir, "transl_server.py") + "\" --models \"" + Path.Combine(dir, "models") + "\"");
        psi.WorkingDirectory = dir;
        psi.UseShellExecute = false;
        psi.CreateNoWindow = true;
        psi.RedirectStandardInput = true;
        psi.RedirectStandardOutput = true;
        psi.StandardOutputEncoding = new UTF8Encoding(false);
        proc = new Process();
        proc.StartInfo = psi;
        try { proc.Start(); }
        catch (Exception e) { err = e.Message; proc = null; return false; }
        si = new StreamWriter(proc.StandardInput.BaseStream, new UTF8Encoding(false));
        si.AutoFlush = true;
        Thread t = new Thread(Reader);
        t.IsBackground = true;
        t.Start();
        return true;
    }

    public void Stop()
    {
        try { if (proc != null && !proc.HasExited) proc.Kill(); } catch { }
    }

    public void Translate(string engine, string src, string tgt, string text, Action<bool, string> cb)
    {
        int id;
        lock (wlock)
        {
            id = ++nextId;
            lock (pending) pending[id] = cb;
            string req = "{\"id\":" + id + ",\"engine\":\"" + engine + "\",\"src\":\"" + src +
                         "\",\"tgt\":\"" + tgt + "\",\"text\":\"" + Esc(text) + "\"}";
            try { si.WriteLine(req); si.Flush(); }
            catch (Exception e) { lock (pending) pending.Remove(id); cb(false, e.Message); }
        }
    }

    void UiInvoke(MethodInvoker a) { try { if (ui.IsHandleCreated) ui.BeginInvoke(a); } catch { } }

    void Reader()
    {
        try
        {
            string line;
            while ((line = proc.StandardOutput.ReadLine()) != null)
            {
                Dictionary<string, object> d = MiniJson.Parse(line) as Dictionary<string, object>;
                if (d == null) continue;
                if (d.ContainsKey("ready"))
                {
                    Engines = new Dictionary<string, bool>();
                    Dictionary<string, object> eng = d["engines"] as Dictionary<string, object>;
                    if (eng != null)
                        foreach (KeyValuePair<string, object> kv in eng)
                            Engines[kv.Key] = (kv.Value as string) == "true";
                    UiInvoke(delegate { Ready = true; });
                }
                else if (d.ContainsKey("id"))
                {
                    int id = (int)(double)d["id"];
                    bool ok = (d["ok"] as string) == "true";
                    string txt = d.ContainsKey("text") ? (string)d["text"] : (d.ContainsKey("err") ? (string)d["err"] : "");
                    Action<bool, string> cb;
                    lock (pending) { if (pending.TryGetValue(id, out cb)) pending.Remove(id); else cb = null; }
                    if (cb != null) { Action<bool, string> c = cb; string r = txt; UiInvoke(delegate { c(ok, r); }); }
                }
            }
        }
        catch { }
        Ready = false;
        List<Action<bool, string>> lost = new List<Action<bool, string>>();
        lock (pending) { foreach (KeyValuePair<int, Action<bool, string>> kv in pending) lost.Add(kv.Value); pending.Clear(); }
        foreach (Action<bool, string> cb in lost) { Action<bool, string> c = cb; UiInvoke(delegate { c(false, Ui.TranslDied); }); }
    }

    static string Esc(string s)
    {
        StringBuilder sb = new StringBuilder();
        foreach (char c in s)
        {
            if (c == '"') sb.Append("\\\"");
            else if (c == '\\') sb.Append("\\\\");
            else if (c == '\n') sb.Append("\\n");
            else if (c == '\r') sb.Append("\\r");
            else if (c == '\t') sb.Append("\\t");
            else if (c < ' ') sb.Append("\\u").Append(((int)c).ToString("x4"));
            else sb.Append(c);
        }
        return sb.ToString();
    }
}

public class MainForm : Form
{
    public const string Title = Ui.Title;
    TabControl tabs;
    TabPage tabDict, tabFile, tabHelp;
    RichTextBox rtb, rtbFile, rtbHelp, rtbLive;
    Button btnToggle, btnSave, btnClear, btnBrowse, btnRun, btnSaveFile, btnCopy, btnCopyFile;
    ToolTip tips = new ToolTip();
    string lastLang = "auto";
    bool langBusy;
    ComboBox cbLang, cbLang2;
    CheckBox chkShow;
    string fullText = ""; // канонический текст диктовки (всегда с таймкодами, если они генерировались)
    TextBox txtFile;
    ToolStripStatusLabel statusLabel, progLabel, linkSettings, linkAbout;
    ToolStripProgressBar levelBar, fileBar;
    System.Windows.Forms.Timer saveTimer, autosaveTimer;
    DictEngine engine;
    string logDir;
    List<Packs.PackInfo> packs = new List<Packs.PackInfo>();
    Dictionary<string, bool> readyByCode = new Dictionary<string, bool>();
    Dictionary<string, double> werByCode = new Dictionary<string, double>();
    string[] langCodes = new string[] { "auto", "ru" };
    bool fileBusy;
    int renderedLen; // сколько уже дописано в rtbFile живым выводом
    TabPage tabTransl;
    ComboBox cbTSrc, cbTTgt;
    Button btnTrans, btnCopyT;
    RichTextBox rtbTIn, rtbTOut;
    SplitContainer tsplit;
    TranslClient tc;
    bool tbusy, twarmed, nllbBusy;

    int S(int v) { return (int)(v * Dpi.Scale + 0.5f); }

    public MainForm(string logDir, bool autostart)
    {
        this.logDir = logDir;
        AutoScaleMode = AutoScaleMode.None;
        Text = Title;
        try { Icon = System.Drawing.Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
        StartPosition = FormStartPosition.WindowsDefaultLocation;
        ClientSize = new Size(S(820), S(560));
        Font = new Font("Segoe UI", 9.5f);

        tabs = new TabControl();
        tabs.Dock = DockStyle.Fill;
        tabDict = new TabPage(Ui.TabDict);
        tabFile = new TabPage(Ui.TabFile);
        tabTransl = new TabPage(Ui.TabTransl);
        tabHelp = new TabPage(Ui.TabHelp);
        tabs.TabPages.AddRange(new TabPage[] { tabDict, tabFile, tabTransl, tabHelp });

        BuildDictTab();
        BuildFileTab();
        BuildTranslTab();
        BuildHelpTab();
        tc = new TranslClient(this);
        tabs.SelectedIndexChanged += delegate
        {
            if (tabs.SelectedTab == tabTransl) TranslTabEntered();
        };

        StatusStrip ss = new StatusStrip();
        statusLabel = new ToolStripStatusLabel(Ui.Ready);
        levelBar = new ToolStripProgressBar(); levelBar.Width = S(120); levelBar.Visible = false;
        fileBar = new ToolStripProgressBar(); fileBar.Width = S(150); fileBar.Visible = false;
        progLabel = new ToolStripStatusLabel("");
        linkSettings = new ToolStripStatusLabel(Ui.Settings);
        linkSettings.IsLink = true;
        linkSettings.Alignment = ToolStripItemAlignment.Right;
        linkSettings.Click += delegate { OpenSettings(); };
        linkAbout = new ToolStripStatusLabel(Ui.About);
        linkAbout.IsLink = true;
        linkAbout.Alignment = ToolStripItemAlignment.Right;
        linkAbout.Click += delegate { using (AboutForm af = new AboutForm()) af.ShowDialog(this); };
        ss.Items.Add(statusLabel); ss.Items.Add(levelBar); ss.Items.Add(fileBar); ss.Items.Add(progLabel); ss.Items.Add(linkSettings); ss.Items.Add(linkAbout);

        Controls.Add(tabs);
        Controls.Add(ss);

        saveTimer = new System.Windows.Forms.Timer(); saveTimer.Interval = 600;
        saveTimer.Tick += delegate { saveTimer.Stop(); SaveSettings(); };
        LocationChanged += delegate { saveTimer.Start(); };
        ResizeEnd += delegate { saveTimer.Start(); };

        autosaveTimer = new System.Windows.Forms.Timer();
        autosaveTimer.Tick += delegate { TryAutosave(); };
        ApplyAutosave();
        KeyPreview = true;
        KeyDown += delegate(object s, KeyEventArgs e2) { if (e2.KeyCode == Keys.F2) { e2.Handled = true; OpenSettings(); } };

        BuildLangList();
        LoadSettings();
        try
        {
            string last = Path.Combine(logDir, "last.txt");
            if (Reg.Get("Autosave", "1") == "1" && File.Exists(last))
            {
                string t = File.ReadAllText(last);
                if (t.Trim().Length > 0) { fullText = t; ReRenderBig(); statusLabel.Text = Ui.Restored; }
            }
        }
        catch { }

        FormClosing += delegate(object s, FormClosingEventArgs e)
        {
            if (engine != null && engine.Running)
            {
                if (MessageBox.Show(Ui.DictRunningExit, "DictNote", MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes)
                { e.Cancel = true; return; }
                engine.Stop();
            }
            if (Reg.Get("Autosave", "1") == "1") TryAutosave();
            SaveSettings();
            if (tc != null) tc.Stop();
        };
        if (autostart) { tabs.SelectedTab = tabDict; Shown += delegate { StartDict(); }; }
    }

    [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr h, int msg, IntPtr w, IntPtr l);
    static void SetRedraw(Control c, bool on)
    {
        try { SendMessage(c.Handle, 0x000B /*WM_SETREDRAW*/, (IntPtr)(on ? 1 : 0), IntPtr.Zero); } catch { }
    }

    void BuildDictTab()
    {
        Panel top = new Panel(); top.Dock = DockStyle.Top; top.Height = S(44);
        btnToggle = new Button(); btnToggle.Text = Ui.BtnStart; btnToggle.BackColor = Color.FromArgb(220, 245, 220);
        btnToggle.SetBounds(S(8), S(8), S(120), S(28));
        btnToggle.Click += delegate { if (engine != null && engine.Running) StopDict(); else StartDict(); };
        Label lbl = new Label(); lbl.Text = Ui.LblLang; lbl.SetBounds(S(140), S(14), S(44), S(20));
        cbLang = new ComboBox(); cbLang.DropDownStyle = ComboBoxStyle.DropDownList;
        cbLang.SetBounds(S(184), S(10), S(260), S(24)); cbLang.SelectedIndexChanged += LangChanged;
        Font iconFont = new Font("Segoe MDL2 Assets", 13f);
        btnSave = new Button(); btnSave.Text = Ui.IconSave; btnSave.Font = iconFont;
        btnSave.SetBounds(S(456), S(8), S(44), S(28));
        btnSave.Click += delegate { SaveText(); };
        btnCopy = new Button(); btnCopy.Text = Ui.IconCopy; btnCopy.Font = iconFont;
        btnCopy.SetBounds(S(504), S(8), S(44), S(28));
        btnCopy.Click += delegate { CopyText(chkShow.Enabled && !chkShow.Checked ? StripTimes(fullText) : fullText); };
        btnClear = new Button(); btnClear.Text = Ui.BtnClear; btnClear.SetBounds(S(556), S(8), S(90), S(28));
        bool timesOn = Reg.Get("TimesDict", "0") == "1";
        chkShow = new CheckBox(); chkShow.Text = "таймкоды";
        chkShow.SetBounds(S(652), S(14), S(120), S(20));
        chkShow.Checked = timesOn; chkShow.Enabled = timesOn;
        chkShow.CheckedChanged += delegate { ReRenderBig(); };
        btnClear.Click += delegate
        {
            if (rtb.TextLength > 0 && MessageBox.Show(Ui.ClearConfirm, "DictNote", MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
            fullText = ""; rtb.Clear(); rtbLive.Text = "";
        };
        top.Controls.AddRange(new Control[] { btnToggle, lbl, cbLang, btnSave, btnCopy, btnClear, chkShow });
        tips.SetToolTip(btnSave, Ui.TipSave);
        tips.SetToolTip(btnCopy, Ui.TipCopy);

        rtb = new RichTextBox();
        rtb.Dock = DockStyle.Fill;
        rtb.HideSelection = false;
        rtb.Font = new Font("Segoe UI", 12f);
        rtb.TextChanged += delegate { btnSave.Enabled = btnCopy.Enabled = rtb.TextLength > 0; };
        btnSave.Enabled = false; btnCopy.Enabled = false;

        // маленькое «живое» окно: только текущая незавершённая строка — большое не перерисовывается на каждый partial
        rtbLive = new RichTextBox();
        rtbLive.Dock = DockStyle.Bottom;
        rtbLive.Height = S(64);
        rtbLive.ReadOnly = true;
        rtbLive.BorderStyle = BorderStyle.FixedSingle;
        rtbLive.Font = new Font("Segoe UI", 12f);
        rtbLive.HideSelection = false;
        rtbLive.BackColor = Color.White;
        rtbLive.ForeColor = Color.Gray; // весь «живой» текст серый — без игры с SelectionColor

        tabDict.Controls.Add(rtb);
        tabDict.Controls.Add(rtbLive);
        tabDict.Controls.Add(top);
        rtb.BringToFront();
    }

    void BuildFileTab()
    {
        Panel p = new Panel(); p.Dock = DockStyle.Top; p.Height = S(78);
        Label l1 = new Label(); l1.Text = Ui.LblFile; l1.SetBounds(S(8), S(14), S(36), S(20));
        txtFile = new TextBox(); txtFile.SetBounds(S(46), S(10), S(560), S(24)); txtFile.ReadOnly = true;
        btnBrowse = new Button(); btnBrowse.Text = Ui.BtnBrowse; btnBrowse.SetBounds(S(614), S(8), S(100), S(26));
        btnBrowse.Click += delegate { Browse(); };
        Label l2 = new Label(); l2.Text = Ui.LblLang2; l2.SetBounds(S(8), S(48), S(40), S(20));
        cbLang2 = new ComboBox(); cbLang2.DropDownStyle = ComboBoxStyle.DropDownList;
        cbLang2.SetBounds(S(50), S(44), S(280), S(24)); cbLang2.SelectedIndexChanged += LangChanged;
        btnRun = new Button(); btnRun.Text = Ui.BtnRun; btnRun.BackColor = Color.FromArgb(220, 245, 220);
        btnRun.SetBounds(S(342), S(42), S(130), S(28));
        btnRun.Click += delegate
        {
            if (fileBusy) { DictEngine.FileCancel = true; progLabel.Text = Ui.Canceling; }
            else RunFile();
        };
        Font iconFont2 = new Font("Segoe MDL2 Assets", 13f);
        btnSaveFile = new Button(); btnSaveFile.Text = Ui.IconSave; btnSaveFile.Font = iconFont2;
        btnSaveFile.SetBounds(S(480), S(42), S(44), S(28));
        btnSaveFile.Enabled = false; btnSaveFile.Click += delegate { SaveFileText(); };
        btnCopyFile = new Button(); btnCopyFile.Text = Ui.IconCopy; btnCopyFile.Font = iconFont2;
        btnCopyFile.SetBounds(S(528), S(42), S(44), S(28));
        btnCopyFile.Click += delegate { CopyText(rtbFile.Text); };
        rtbFile = new RichTextBox(); rtbFile.Dock = DockStyle.Fill; rtbFile.Font = new Font("Segoe UI", 12f);
        rtbFile.HideSelection = false;
        rtbFile.TextChanged += delegate { btnSaveFile.Enabled = btnCopyFile.Enabled = rtbFile.TextLength > 0; };
        p.Controls.AddRange(new Control[] { l1, txtFile, btnBrowse, l2, cbLang2, btnRun, btnSaveFile, btnCopyFile });
        tips.SetToolTip(btnSaveFile, Ui.TipSave);
        tips.SetToolTip(btnCopyFile, Ui.TipCopy);
        tabFile.Controls.Add(rtbFile);
        tabFile.Controls.Add(p);
        rtbFile.BringToFront();
    }

    void BuildTranslTab()
    {
        Panel top = new Panel(); top.Dock = DockStyle.Top; top.Height = S(44);
        Label l1 = new Label(); l1.Text = Ui.LblFrom; l1.SetBounds(S(8), S(14), S(24), S(20));
        cbTSrc = new ComboBox(); cbTSrc.DropDownStyle = ComboBoxStyle.DropDownList;
        cbTSrc.SetBounds(S(34), S(10), S(200), S(24));
        Label l2 = new Label(); l2.Text = Ui.LblTo; l2.SetBounds(S(246), S(14), S(20), S(20));
        cbTTgt = new ComboBox(); cbTTgt.DropDownStyle = ComboBoxStyle.DropDownList;
        cbTTgt.SetBounds(S(268), S(10), S(200), S(24));
        cbTSrc.SelectedIndexChanged += delegate
        {
            if (cbTSrc.SelectedItem != null) { Reg.Set("TSrc", ((TItem)cbTSrc.SelectedItem).Code); SyncOpusTgt(); }
        };
        cbTTgt.SelectedIndexChanged += delegate
        {
            // код пишем в реестр только когда он из текущего движка: opus-коды ("ru"/"en")
            // не должны отравлять FLORES-список NLLB
            if (cbTTgt.SelectedItem != null && Reg.Get("TransEngine", "opus") == "nllb")
                Reg.Set("TTgt", ((TItem)cbTTgt.SelectedItem).Code);
        };
        btnTrans = new Button(); btnTrans.Text = Ui.BtnTrans; btnTrans.BackColor = Color.FromArgb(220, 245, 220);
        btnTrans.SetBounds(S(480), S(8), S(120), S(28));
        btnTrans.Click += delegate { DoTranslate(); };
        Font iconFont = new Font("Segoe MDL2 Assets", 13f);
        btnCopyT = new Button(); btnCopyT.Text = Ui.IconCopy; btnCopyT.Font = iconFont;
        btnCopyT.SetBounds(S(608), S(8), S(44), S(28)); btnCopyT.Enabled = false;
        btnCopyT.Click += delegate { CopyText(rtbTOut.Text); };
        tips.SetToolTip(btnCopyT, Ui.TipCopy);
        top.Controls.AddRange(new Control[] { l1, cbTSrc, l2, cbTTgt, btnTrans, btnCopyT });

        tsplit = new SplitContainer();
        tsplit.Dock = DockStyle.Fill;
        tsplit.Orientation = Orientation.Horizontal;
        tsplit.Panel1MinSize = S(60); tsplit.Panel2MinSize = S(60);
        rtbTIn = new RichTextBox(); rtbTIn.Dock = DockStyle.Fill;
        rtbTIn.Font = new Font("Segoe UI", 12f); rtbTIn.HideSelection = false;
        rtbTOut = new RichTextBox(); rtbTOut.Dock = DockStyle.Fill;
        rtbTOut.Font = new Font("Segoe UI", 12f); rtbTOut.ReadOnly = true; rtbTOut.HideSelection = false;
        rtbTOut.TextChanged += delegate { btnCopyT.Enabled = rtbTOut.TextLength > 0; };
        tsplit.Panel1.Controls.Add(rtbTIn);
        tsplit.Panel2.Controls.Add(rtbTOut);
        tabTransl.Controls.Add(tsplit);
        tabTransl.Controls.Add(top);
        tsplit.BringToFront();
        BuildTranslLangs();
    }

    void BuildTranslLangs()
    {
        string eng = Reg.Get("TransEngine", "opus");
        string keepS = cbTSrc.SelectedItem != null ? ((TItem)cbTSrc.SelectedItem).Code : null;
        string keepT = cbTTgt.SelectedItem != null ? ((TItem)cbTTgt.SelectedItem).Code : null;
        cbTSrc.Items.Clear(); cbTTgt.Items.Clear();
        if (eng == "opus")
        {
            cbTSrc.Items.Add(new TItem("ru", "русский"));
            cbTSrc.Items.Add(new TItem("en", "английский"));
            cbTTgt.Items.Add(new TItem("ru", "русский"));
            cbTTgt.Items.Add(new TItem("en", "английский"));
            cbTTgt.Enabled = false;
            SelectT(cbTSrc, keepS ?? Reg.Get("TSrc", "ru"), "ru");
            SyncOpusTgt();
        }
        else
        {
            for (int i = 0; i < TranslLangs.Codes.Length; i++)
            {
                cbTSrc.Items.Add(new TItem(TranslLangs.Codes[i], TranslLangs.Names[i]));
                cbTTgt.Items.Add(new TItem(TranslLangs.Codes[i], TranslLangs.Names[i]));
            }
            cbTTgt.Enabled = true;
            SelectT(cbTSrc, keepS ?? Reg.Get("TSrc", "rus_Cyrl"), "rus_Cyrl");
            SelectT(cbTTgt, keepT ?? Reg.Get("TTgt", "eng_Latn"), "eng_Latn");
        }
    }

    void SyncOpusTgt()
    {
        if (Reg.Get("TransEngine", "opus") != "opus") return;
        TItem s = cbTSrc.SelectedItem as TItem;
        if (s == null) return;
        SelectT(cbTTgt, s.Code == "ru" ? "en" : "ru", "en");
    }

    void SelectT(ComboBox cb, string code, string fallback)
    {
        for (int i = 0; i < cb.Items.Count; i++)
            if (((TItem)cb.Items[i]).Code == code) { cb.SelectedIndex = i; return; }
        if (fallback != null)
            for (int i = 0; i < cb.Items.Count; i++)
                if (((TItem)cb.Items[i]).Code == fallback) { cb.SelectedIndex = i; return; }
        if (cb.Items.Count > 0) cb.SelectedIndex = 0;
    }

    void TranslTabEntered()
    {
        BuildTranslLangs();
        try { if (tsplit.Height > S(160)) tsplit.SplitterDistance = tsplit.Height / 2; } catch { }
        if (!twarmed)
        {
            twarmed = true;
            string err;
            tc.Start(out err); // прогрев сайдкара; ошибки всплывут при первом переводе
        }
        if (rtbTIn.TextLength == 0)
        {
            string src = StripTimes(fullText);
            if (src.Trim().Length == 0 && rtbFile != null) src = rtbFile.Text;
            if (src.Trim().Length > 0)
            {
                rtbTIn.Text = src;
                string iso = lastLang == "auto" ? "ru" : lastLang;
                if (Reg.Get("TransEngine", "opus") == "nllb") SelectT(cbTSrc, TranslLangs.FromAsr(iso), "rus_Cyrl");
                else SelectT(cbTSrc, iso == "en" ? "en" : "ru", "ru");
            }
        }
    }

    void DoTranslate()
    {
        if (tbusy) return;
        string text = rtbTIn.Text;
        if (text.Trim().Length == 0) { statusLabel.Text = Ui.TransEmpty; return; }
        TItem s = cbTSrc.SelectedItem as TItem, t = cbTTgt.SelectedItem as TItem;
        if (s == null || t == null) return;
        string eng = Reg.Get("TransEngine", "opus");
        if (eng == "nllb" && !Nllb.Present())
        {
            if (MessageBox.Show(Ui.NllbAsk, "DictNote", MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button1) == DialogResult.Yes)
                StartNllbDownload();
            return;
        }
        string err;
        if (!tc.Start(out err)) { rtbTOut.Text = Ui.TransErrPrefix + err; return; }
        if (tc.Ready && tc.Engines.ContainsKey(eng) && !tc.Engines[eng])
        { rtbTOut.Text = string.Format(Ui.EngineMissingFmt, eng == "opus" ? "OPUS" : "NLLB"); return; }
        tbusy = true;
        btnTrans.Enabled = false; btnTrans.Text = Ui.TransBusy;
        tc.Translate(eng, s.Code, t.Code, text, delegate(bool ok, string res)
        {
            tbusy = false; btnTrans.Enabled = true; btnTrans.Text = Ui.BtnTrans;
            rtbTOut.Text = ok ? res : Ui.TransErrPrefix + res;
            if (ok) statusLabel.Text = Ui.TransDone;
        });
    }

    void StartNllbDownload()
    {
        if (nllbBusy) return;
        string dir = Nllb.Dir;
        if (dir == null) { statusLabel.Text = Ui.NoTranslDir; return; }
        nllbBusy = true;
        levelBar.Visible = true; levelBar.Style = ProgressBarStyle.Continuous; levelBar.Value = 0;
        Thread th = new Thread(delegate()
        {
            try
            {
                Directory.CreateDirectory(dir);
                foreach (string f in Nllb.Files)
                {
                    string to = Path.Combine(dir, f);
                    if (File.Exists(to) && new FileInfo(to).Length > 0) continue;
                    using (WebClient wc = new WebClient())
                    {
                        string fname = f;
                        wc.DownloadProgressChanged += delegate(object s, DownloadProgressChangedEventArgs e2)
                        {
                            SafeUi(delegate { progLabel.Text = string.Format(Ui.NllbDlFmt, fname, e2.ProgressPercentage); levelBar.Value = e2.ProgressPercentage; });
                        };
                        wc.DownloadFile(Nllb.Base + f, to + ".part");
                    }
                    if (File.Exists(to)) File.Delete(to);
                    File.Move(to + ".part", to);
                }
                SafeUi(delegate
                {
                    nllbBusy = false; levelBar.Visible = false; progLabel.Text = "";
                    statusLabel.Text = Ui.NllbDone;
                    if (tc != null && tc.Running) tc.Stop(); // пусть перечитает наличие моделей при следующем переводе
                });
            }
            catch (Exception e)
            {
                SafeUi(delegate { nllbBusy = false; levelBar.Visible = false; progLabel.Text = ""; statusLabel.Text = Ui.NllbFail + e.Message; });
            }
        });
        th.IsBackground = true;
        th.Start();
    }

    void BuildHelpTab()
    {
        rtbHelp = new RichTextBox();
        rtbHelp.Dock = DockStyle.Fill;
        rtbHelp.ReadOnly = true;
        rtbHelp.BorderStyle = BorderStyle.None;
        rtbHelp.Font = new Font("Segoe UI", 10.5f);
        rtbHelp.Text =
"КАК ПОЛЬЗОВАТЬСЯ (кратко: F2 — настройки)\r\n" +
"\r\n" +
"1. ДИКТОВКА (вкладка «Диктовка»)\r\n" +
"   «● Начать» — говорите, текст печатается сразу; серым — незавершённая\r\n" +
"   строка, чёрным — окончательная. Кнопка становится «■ Стоп».\r\n" +
"   Иконки справа от языка:   — сохранить в .txt,   — копировать в буфер\r\n" +
"   (активны, когда в окне есть текст). «Очистить» — начать заново.\r\n" +
"   Текст переживает перезапуск: автосохранение восстанавливает его.\r\n" +
"\r\n" +
"2. ЯЗЫК\r\n" +
"   «авто» — язык определяется сам по первым ~3 секундам.\r\n" +
"   В списке справа зелёным — WER (ошибка распознавания, %): меньше — точнее.\r\n" +
"   Серые с «↓» — модель ещё не скачана. Обычный выбор такого языка\r\n" +
"   докачает её при старте; Ctrl+выбор — скачивает сразу, не меняя язык.\r\n" +
"   Русский, английский, украинский и ещё несколько пакетов уже в комплекте.\r\n" +
"\r\n" +
"3. РАСШИФРОВКА ФАЙЛА (вкладка «Расшифровка»)\r\n" +
"   «Обзор...» → аудио (диктофон, mp3, m4a, ogg, flac, mp4…) → язык →\r\n" +
"   «Расшифровать». wav читается нативно; остальное — через ffmpeg\r\n" +
"   (при отсутствии приложение предложит установить его через winget).\r\n" +
"   Во время работы кнопка превращается в «■ Стоп» (прервать), внизу —\r\n" +
"   полоса прогресса. Результат: таймкоды абзацев (серым), текст;\r\n" +
"   иконки  /  — сохранить / копировать. Скорость ~30× времени записи.\r\n" +
"   Совет: для чужой речи выбирайте язык явно — «авто» слушает только начало.\r\n" +
"\r\n" +
"4. ПЕРЕВОД (вкладка «Перевод»)\r\n" +
"   Вверху — языки: «С:» (исходный, подставляется из диктовки) и «В:» (целевой).\r\n" +
"   Текст берётся из диктовки/расшифровки автоматически, но можно вписать свой.\r\n" +
"   «Перевести» — результат в нижнем окне, иконка — копировать. Движок\r\n" +
"   выбирается в настройках: OPUS (рус↔англ, лёгкий) или NLLB (200 языков).\r\n" +
"\r\n" +
"5. НАСТРОЙКИ (ссылка внизу или F2)\r\n" +
"   • Автосохранение текста: вкл/выкл и интервал (10 с … 5 мин).\r\n" +
"   • Способ захвата: авто (сначала нативный waveIn, фолбэк ffmpeg) или только ffmpeg.\r\n" +
"   • Микрофон: выбор из списка; при отключении устройства во время диктовки\r\n" +
"     она остановится с сообщением — подключите и нажмите «● Начать» снова.\r\n" +
"   • Таймкоды при диктовке — вставлять (мм:сс) перед каждым предложением.\r\n" +
"   • Зеркало моделей — адрес локального http-сервера с .tzf (для сети без HF).\r\n" +
"   • Движок перевода — OPUS (ru↔en) или NLLB (200 языков, модель ~600 МБ).\r\n" +
"\r\n" +
"6. ПРИВАТНОСТЬ\r\n" +
"   Распознавание и перевод полностью локальные; текст никуда не отправляется.\r\n" +
"   Интернет нужен только скачать языковую модель (30–40 МБ, один раз).\r\n" +
"\r\n" +
"7. ОГРАНИЧЕНИЯ\r\n" +
"   Разбиение по голосам (диаризация) не поддерживается: модель распознаёт\r\n" +
"   одну речь за раз. «Авто» определяет язык по началу записи.\r\n" +
"\r\n" +
"ДВИЖОК И ЛИЦЕНЗИЯ\r\n" +
"   tinyasr (GNU GPL v3+) — https://github.com/dkaraush/tinyasr\r\n" +
"   DictNote распространяется под GNU GPL v3 — см. «О программе...» внизу.\r\n";

        tabHelp.Controls.Add(rtbHelp);
    }

    string LangCode { get { int i = cbLang.SelectedIndex; if (i < 0) i = 0; if (i >= langCodes.Length) i = 0; return langCodes[i]; } }
    string Lang2Code
    {
        get
        {
            int i = cbLang2.SelectedIndex;
            if (i < 0) i = 0;
            if (i >= langCodes.Length) i = 0;
            return langCodes[i];
        }
    }

    void BuildLangList()
    {
        string keep = null;
        if (cbLang != null && cbLang.SelectedIndex >= 0 && cbLang.SelectedIndex < langCodes.Length)
            keep = langCodes[cbLang.SelectedIndex];
        packs = Packs.Load();
        if (werByCode.Count == 0)
        {
            try
            {
                string wf = Path.Combine(Paths.ExeDir, "wer.json");
                if (File.Exists(wf))
                {
                    Dictionary<string, object> d = MiniJson.Parse(File.ReadAllText(wf)) as Dictionary<string, object>;
                    if (d != null)
                        foreach (KeyValuePair<string, object> kv in d)
                            try { werByCode[kv.Key.ToLowerInvariant()] = Convert.ToDouble(kv.Value, CultureInfo.InvariantCulture); }
                            catch { }
                }
            }
            catch { }
        }
        readyByCode = new Dictionary<string, bool>();
        foreach (Packs.PackInfo p in packs)
        {
            bool have = File.Exists(Path.Combine(Paths.ModelsDir, p.File));
            foreach (string c in p.Langs)
            {
                string k = c.ToLowerInvariant();
                bool old;
                readyByCode[k] = have || readyByCode.TryGetValue(k, out old) && old;
            }
        }
        List<string> items = new List<string>();
        List<string> codes = new List<string>();
        items.Add(Ui.AutoLang); codes.Add("auto");
        if (packs.Count == 0)
        {
            items.Add("русский (ru)"); codes.Add("ru");
            items.Add("английский (en)"); codes.Add("en");
            items.Add("українська (uk)"); codes.Add("uk");
        }
        else
        {
            List<string[]> all = new List<string[]>();
            foreach (Packs.PackInfo p in packs)
                foreach (string c in p.Langs) all.Add(new string[] { c, LangNames.Get(c) });
            all.Sort(delegate(string[] a, string[] b)
            {
                int r = string.Compare(a[1], b[1], true, CultureInfo.InvariantCulture);
                if (r != 0) return r;
                return a[0].Length - b[0].Length; // базовый код (ar) раньше диалектов (ar-EG)
            });
            HashSet<string> seen = new HashSet<string>();
            foreach (string[] a in all)
            {
                if (!seen.Add(a[1])) continue; // одно имя = одна строка
                // у диалектов имя уже содержит «(EG)» — код второй раз не нужен
                items.Add(a[1].IndexOf('(') >= 0 ? a[1] : a[1] + " (" + a[0] + ")");
                codes.Add(a[0]);
            }
        }
        langCodes = codes.ToArray();
        cbLang.Items.Clear(); cbLang2.Items.Clear();
        foreach (string s in items) { cbLang.Items.Add(s); cbLang2.Items.Add(s); }
        if (cbLang.DrawMode == DrawMode.Normal)
        {
            cbLang.DrawMode = DrawMode.OwnerDrawFixed; cbLang.DrawItem += LangDraw;
            cbLang2.DrawMode = DrawMode.OwnerDrawFixed; cbLang2.DrawItem += LangDraw;
        }
        int idx = keep == null ? 0 : Array.IndexOf(langCodes, keep);
        if (idx < 0) idx = 0;
        cbLang.SelectedIndex = idx;
        cbLang2.SelectedIndex = idx;
    }

    void LangChanged(object sender, EventArgs e)
    {
        if (langBusy) return;
        ComboBox cb = (ComboBox)sender;
        int i = cb.SelectedIndex;
        if (i < 0 || i >= langCodes.Length) return;
        string code = langCodes[i];
        bool ready = code == "auto" || GetOrTrue(readyByCode, code);
        if (!ready && (Control.ModifierKeys & Keys.Control) != 0)
        {
            // Ctrl+клик по нескачанному: скачать молча, выбор не меняя
            string pf = PackFileFor(code);
            if (pf != null)
            {
                langBusy = true;
                int back = Array.IndexOf(langCodes, lastLang);
                cb.SelectedIndex = back >= 0 ? back : 0;
                langBusy = false;
                DownloadPack(pf, delegate { BuildLangList(); statusLabel.Text = Ui.Downloaded; });
                return;
            }
        }
        lastLang = code;
        if (cb == cbLang) Reg.Set("AutoLang", code == "auto" ? "1" : "0");
        saveTimer.Start();
    }

    static bool GetOrTrue(Dictionary<string, bool> d, string code)
    {
        bool r;
        if (d.TryGetValue(code.ToLowerInvariant(), out r)) return r;
        return true;
    }

    string PackFileFor(string code)
    {
        foreach (Packs.PackInfo p in packs)
            foreach (string c in p.Langs)
                if (c.Equals(code, StringComparison.OrdinalIgnoreCase)) return p.File;
        return null;
    }

    void CopyText(string t)
    {
        if (t.Length == 0) return;
        try { Clipboard.SetText(t); statusLabel.Text = Ui.Copied; }
        catch { }
    }

    void LangDraw(object sender, DrawItemEventArgs e)
    {
        if (e.Index < 0) return;
        e.DrawBackground();
        ComboBox cb = sender as ComboBox;
        string code = e.Index < langCodes.Length ? langCodes[e.Index] : "";
        bool ready = code.Length == 0 || code == "auto";
        if (!ready && !readyByCode.TryGetValue(code.ToLowerInvariant(), out ready)) ready = true;
        string txt = cb.GetItemText(cb.Items[e.Index]) + (ready ? "" : "   \u2193");
        TextRenderer.DrawText(e.Graphics, txt, cb.Font,
            new Rectangle(e.Bounds.Left, e.Bounds.Top, e.Bounds.Width - S(110), e.Bounds.Height),
            ready ? SystemColors.WindowText : Color.Gray,
            TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
        double wer = WerFor(code);
        if (wer >= 0)
            TextRenderer.DrawText(e.Graphics, "WER " + wer.ToString("0.0", CultureInfo.InvariantCulture) + "%", cb.Font,
                new Rectangle(e.Bounds.Right - S(106), e.Bounds.Top, S(102), e.Bounds.Height),
                Color.FromArgb(0, 100, 0),
                TextFormatFlags.Right | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
        e.DrawFocusRectangle();
    }

    double WerFor(string code)
    {
        if (code.Length == 0 || code == "auto") return -1;
        double w;
        if (werByCode.TryGetValue(code.ToLowerInvariant(), out w)) return w;
        string b = code.Split('-', '_')[0].ToLowerInvariant();
        if (werByCode.TryGetValue(b, out w)) return w;
        return -1;
    }

    // ---------- файл ----------

    void Browse()
    {
        OpenFileDialog d = new OpenFileDialog();
        d.Filter = "Аудио (*.wav;*.mp3;*.m4a;*.ogg;*.flac;*.opus;*.webm;*.mp4)|*.wav;*.mp3;*.m4a;*.ogg;*.flac;*.opus;*.webm;*.mp4|Все файлы (*.*)|*.*";
        if (d.ShowDialog(this) == DialogResult.OK) txtFile.Text = d.FileName;
    }

    void InstallFfmpeg()
    {
        progLabel.Text = Ui.InstallingFfmpeg;
        Thread th = new Thread(delegate()
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo("winget",
                    "install --id=Gyan.FFmpeg -e --accept-package-agreements --accept-source-agreements");
                psi.UseShellExecute = true;
                Process p = Process.Start(psi);
                if (p != null) p.WaitForExit(600000);
            }
            catch (Exception ex) { DictEngine.Log("winget: " + ex); }
            SafeUi(delegate
            {
                if (Ff.Find() != null) progLabel.Text = Ui.FfmpegInstalled;
                else progLabel.Text = Ui.FfmpegInstallFailed;
            });
        });
        th.IsBackground = true;
        th.Start();
    }

    void RunFile()
    {
        if (fileBusy) return;
        string f = txtFile.Text;
        if (f.Length == 0 || !File.Exists(f)) { progLabel.Text = Ui.ChooseFile; return; }
        if (!f.ToLower().EndsWith(".wav") && Ff.Find() == null)
        {
            if (MessageBox.Show(this, Ui.FfmpegNeededBody, Ui.FfmpegNeededTitle, MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes)
                InstallFfmpeg();
            else progLabel.Text = Ui.NeedFfmpeg;
            return;
        }
        fileBusy = true; btnBrowse.Enabled = false;
        btnRun.Text = Ui.BtnStopFile; btnRun.BackColor = Color.FromArgb(250, 225, 225);
        rtbFile.Clear();
        renderedLen = 0;
        fileBar.Visible = true; fileBar.Value = 0;
        progLabel.Text = Ui.Reading;
        string lang = Lang2Code;
        Thread th = new Thread(delegate()
        {
            try
            {
                byte[] pcm;
                if (f.ToLower().EndsWith(".wav")) pcm = WavUtil.ReadPcm16(f);
                else
                {
                    string ff = Ff.Find();
                    if (ff == null) throw new Exception(Ui.FfMissingFor);
                    string tmp = Path.Combine(Path.GetTempPath(), "dictnote-" + Guid.NewGuid().ToString("N") + ".wav");
                    ProcessStartInfo psi = new ProcessStartInfo(ff, "-hide_banner -v error -y -vn -i \"" + f + "\" -ac 1 -ar 16000 -sample_fmt s16 \"" + tmp + "\"");
                    psi.UseShellExecute = false; psi.CreateNoWindow = true;
                    Process pr = Process.Start(psi);
                    if (!pr.WaitForExit(600000)) { try { pr.Kill(); } catch { } throw new Exception("ffmpeg завис на декодировании"); }
                    if (!File.Exists(tmp) || new FileInfo(tmp).Length < 100) throw new Exception("не удалось прочитать аудио");
                    pcm = WavUtil.ReadPcm16(tmp);
                    try { File.Delete(tmp); } catch { }
                }
                float[] au = new float[pcm.Length / 2];
                for (int i = 0; i < au.Length; i++) au[i] = BitConverter.ToInt16(pcm, i * 2) / 32768f;
                if (au.Length < 1600) throw new Exception("в файле нет звука");
                string text = DictEngine.TranscribeFile(au, lang, delegate(int pct)
                { SafeUi(delegate { fileBar.Value = pct; progLabel.Text = string.Format(Ui.TranscribingFmt, pct); }); },
                true, delegate(string full)
                {
                    SafeUi(delegate
                    {
                        // инкрементально: дописываем только хвост, а не перерисовываем всё
                        if (full.Length < renderedLen)
                        {
                            rtbFile.Text = full;
                            ColorTimes(rtbFile);
                            renderedLen = full.Length;
                        }
                        else if (full.Length > renderedLen)
                        {
                            string tail = full.Substring(renderedLen);
                            rtbFile.Select(rtbFile.TextLength, 0);
                            rtbFile.SelectionColor = Color.Black;
                            rtbFile.SelectedText = tail;
                            ColorTimes(rtbFile, renderedLen, tail.Length);
                            renderedLen = full.Length;
                        }
                        rtbFile.Select(rtbFile.TextLength, 0);
                        rtbFile.ScrollToCaret();
                    });
                });
                SafeUi(delegate
                {
                    rtbFile.Text = text;
                    ColorTimes(rtbFile);
                    progLabel.Text = string.Format(Ui.DoneFmt, text.Length);
                });
            }
            catch (Exception ex)
            {
                DictEngine.Log("file: " + ex);
                string em = ex.Message ?? "";
                if (em.StartsWith("pack-missing:"))
                {
                    string pf = em.Substring("pack-missing:".Length);
                    SafeUi(delegate
                    {
                        statusLabel.Text = string.Format(Ui.DownloadingFmt, pf);
                        DownloadPack(pf, delegate { RunFile(); });
                    });
                }
                else SafeUi(delegate { progLabel.Text = "ошибка: " + ex.Message; });
            }
            finally
            {
                fileBusy = false;
                SafeUi(delegate
                {
                    btnRun.Text = Ui.BtnRun; btnRun.BackColor = Color.FromArgb(220, 245, 220);
                    btnBrowse.Enabled = true; fileBar.Visible = false;
                });
            }
        });
        th.IsBackground = true;
        th.Start();
    }

    void ColorTimes(RichTextBox rtb)
    {
        ColorTimes(rtb, 0, rtb.TextLength);
    }

    void ColorTimes(RichTextBox rtb, int start, int len)
    {
        try
        {
            string seg = rtb.Text.Substring(start, Math.Min(len, rtb.TextLength - start));
            foreach (System.Text.RegularExpressions.Match m in System.Text.RegularExpressions.Regex.Matches(
                seg, @"(\s|^)\(\d{1,2}:\d{2}(:\d{2})?\)", System.Text.RegularExpressions.RegexOptions.Multiline))
            {
                int off = m.Groups[1].Value.Length;
                rtb.Select(start + m.Index + off, m.Length - off);
                rtb.SelectionColor = Color.Gray;
            }
            rtb.Select(rtb.TextLength, 0);
            rtb.SelectionColor = Color.Black; // следующий вставляемый текст — чёрный
        }
        catch { }
    }

    void SaveFileText()
    {
        SaveFileDialog d = new SaveFileDialog();
        d.Filter = "Текст (*.txt)|*.txt";
        d.OverwritePrompt = true;
        d.FileName = Path.GetFileNameWithoutExtension(txtFile.Text.Length > 0 ? Path.GetFileName(txtFile.Text) : "расшифровка") + ".txt";
        if (d.ShowDialog(this) == DialogResult.OK)
            File.WriteAllText(d.FileName, rtbFile.Text, new UTF8Encoding(true));
    }

    // ---------- диктовка ----------

    void StartDict()
    {
        string mic = Reg.Get("Mic", "");
        string ff = Ff.Find() ?? "ffmpeg.exe";
        engine = new DictEngine(LangCode, mic, ff, packs, Reg.Get("Capture", "auto") != "ffmpeg");
        engine.Times = Reg.Get("TimesDict", "0") == "1";
        engine.OnLang += delegate(string l) { SafeUi(delegate { statusLabel.Text = string.Format(Ui.DictatingFmt, l); }); };
        engine.OnPartial += delegate(string p) { SafeUi(delegate { ShowPartial(p); }); };
        engine.OnCommit += delegate(string t) { SafeUi(delegate { AppendCommit(t); }); };
        engine.OnReplace += delegate(string t) { SafeUi(delegate { ReplaceAll(t); }); };
        engine.OnLevel += delegate(int lvl) { SafeUi(delegate { levelBar.Value = Math.Min(100, lvl); }); };
        engine.OnDone += delegate(string e2) { SafeUi(delegate { UiStopped(e2); }); };
        try { engine.Start(); }
        catch (Exception ex) { MessageBox.Show(Ui.ErrStart + ex.Message, "DictNote"); return; }
        btnToggle.Text = Ui.BtnStop; btnToggle.BackColor = Color.FromArgb(250, 225, 225);
        levelBar.Visible = true; statusLabel.Text = Ui.Model;
        rtb.Focus();
    }

    void UiStopped(string err)
    {
        if (err != null && err.StartsWith("pack-missing:"))
        {
            string file = err.Substring("pack-missing:".Length);
            btnToggle.Text = Ui.BtnStart; btnToggle.BackColor = Color.FromArgb(220, 245, 220);
            levelBar.Visible = false;
            DownloadPack(file, delegate { StartDict(); });
            return;
        }
        btnToggle.Text = Ui.BtnStart; btnToggle.BackColor = Color.FromArgb(220, 245, 220);
        levelBar.Visible = false;
        rtbLive.Text = "";
        statusLabel.Text = err == null ? Ui.Ready : string.Format(Ui.StoppedFmt, err);
    }

    void DownloadPack(string file, MethodInvoker after)
    {
        statusLabel.Text = string.Format(Ui.DownloadingFmt, file);
        Thread th = new Thread(delegate()
        {
            try
            {
                ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12 | SecurityProtocolType.Tls11 | SecurityProtocolType.Tls;
                Directory.CreateDirectory(Paths.ModelsDir);
                string outp = Path.Combine(Paths.ModelsDir, file);
                string mfile = Path.Combine(Paths.ExeDir, "mirror.txt");
                string mdef = File.Exists(mfile) ? File.ReadAllText(mfile).Trim() : "";
                string mirror = Reg.Get("Mirror", mdef);
                List<string> errors = new List<string>();
                bool got = false;
                if (mirror.Length > 0)
                {
                    try
                    {
                        string url = mirror.TrimEnd('/') + "/" + file;
                        DictEngine.Log("dl: старт " + url);
                        using (WebClient wc = new WebClient())
                        {
                            wc.DownloadProgressChanged += delegate(object s, DownloadProgressChangedEventArgs e2)
                            { SafeUi(delegate { statusLabel.Text = string.Format(Ui.DownloadPctFmt, file, e2.ProgressPercentage); }); };
                            wc.DownloadFile(url, outp);
                        }
                        got = true;
                    }
                    catch (Exception ex) { errors.Add("зеркало: " + ex.Message); DictEngine.Log("dl: зеркало не вышло: " + ex); }
                }
                if (!got)
                {
                    try
                    {
                        string url = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/" + file + ".gz";
                        string gz = outp + ".gz";
                        DictEngine.Log("dl: старт " + url);
                        using (WebClient wc = new WebClient())
                        {
                            wc.DownloadProgressChanged += delegate(object s, DownloadProgressChangedEventArgs e2)
                            { SafeUi(delegate { statusLabel.Text = string.Format(Ui.DownloadPctFmt, file, e2.ProgressPercentage); }); };
                            wc.DownloadFile(url, gz);
                        }
                        using (FileStream src = File.OpenRead(gz))
                        using (GZipStream gzs = new GZipStream(src, CompressionMode.Decompress))
                        using (FileStream dst = File.Create(outp))
                            gzs.CopyTo(dst);
                        File.Delete(gz);
                        got = true;
                    }
                    catch (Exception ex) { errors.Add("HF: " + ex.Message); DictEngine.Log("dl: HF не вышел: " + ex); }
                }
                if (got)
                {
                    DictEngine.Log("dl: готов " + file);
                    SafeUi(delegate
                    {
                        statusLabel.Text = Ui.Downloaded;
                        BuildLangList();
                        after();
                    });
                }
                else
                {
                    SafeUi(delegate { statusLabel.Text = string.Format(Ui.DownloadFailedFmt, string.Join(" | ", errors.ToArray())); });
                }
            }
            catch (Exception ex)
            {
                DictEngine.Log("dl: ошибка " + ex);
                SafeUi(delegate { statusLabel.Text = string.Format(Ui.DownloadFailedFmt, ex.Message); });
            }
        });
        th.IsBackground = true;
        th.Start();
    }

    void SafeUi(MethodInvoker a) { if (IsHandleCreated) try { BeginInvoke(a); return; } catch { } a(); }

    void StopDict() { if (engine != null) engine.Stop(); }

    string lastPartial = "";
    // большое окно: дописываемая строка (фильтр по галочке «таймкоды») — без полной перерисовки
    void AppendBig(string s)
    {
        try
        {
            // одиночная вставка — SETREDRAW не нужен (он и давал «съеденные» куски без Invalidate)
            rtb.Select(rtb.TextLength, 0);
            rtb.SelectionColor = Color.Black;
            rtb.SelectedText = s;
            rtb.ScrollToCaret();
        }
        catch { }
    }

    void ReRenderBig()
    {
        try
        {
            SetRedraw(rtb, false);
            rtb.Text = chkShow != null && chkShow.Checked ? fullText : StripTimes(fullText);
            SetRedraw(rtb, true);
            rtb.Invalidate();
            rtb.Select(rtb.TextLength, 0);
            rtb.ScrollToCaret();
        }
        catch { SetRedraw(rtb, true); }
    }

    static string StripTimes(string t)
    {
        try
        {
            return System.Text.RegularExpressions.Regex.Replace(
                t, "(\\n|^)\\(\\d{1,2}:\\d{2}(:\\d{2})?\\) ?", "$1");
        }
        catch { return t; }
    }

    void ShowPartial(string p)
    {
        if (p == lastPartial) return;
        lastPartial = p;
        try { rtbLive.Text = p; } catch { }
    }

    void AppendCommit(string t)
    {
        string line = t + (t.StartsWith("(") ? "\n" : " ");
        fullText += line;
        AppendBig(chkShow != null && chkShow.Checked ? line : StripTimes(line));
        lastPartial = "";
        rtbLive.Text = "";
    }

    void ReplaceAll(string t)
    {
        fullText = t;
        lastPartial = "";
        rtbLive.Text = "";
        ReRenderBig();
    }

    void SaveText()
    {
        SaveFileDialog d = new SaveFileDialog();
        d.Filter = "Текст (*.txt)|*.txt";
        d.OverwritePrompt = true;
        d.FileName = "Диктовка " + DateTime.Now.ToString("yyyy-MM-dd HH-mm") + ".txt";
        if (d.ShowDialog(this) == DialogResult.OK)
            File.WriteAllText(d.FileName, (fullText.Length > 0 ? fullText : rtb.Text).TrimEnd() + "\r\n", new UTF8Encoding(true));
    }

    void ApplyAutosave()
    {
        bool on = Reg.Get("Autosave", "1") == "1";
        int sec = 10; int.TryParse(Reg.Get("AutosaveSec", "10"), out sec);
        if (sec < 5) sec = 5;
        autosaveTimer.Interval = sec * 1000;
        autosaveTimer.Enabled = on;
    }

    void TryAutosave()
    {
        try { File.WriteAllText(Path.Combine(logDir, "last.txt"), fullText.Length > 0 ? fullText : rtb.Text, new UTF8Encoding(false)); }
        catch { }
    }

    void OpenSettings()
    {
        using (SettingsForm sf = new SettingsForm())
        {
            sf.ShowDialog(this); // значения уже применены на каждое изменение
            ApplyAutosave();
            BuildTranslLangs(); // движок перевода мог смениться — комбобоксы перестроить сразу
            if (Reg.Get("TransEngine", "opus") == "nllb" && !Nllb.Present() && !nllbBusy)
                if (MessageBox.Show(Ui.NllbAsk, "DictNote", MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button1) == DialogResult.Yes)
                    StartNllbDownload();
            // галочка «автоопределение» синхронизируется с выпадающим списком
            if (Reg.Get("AutoLang", "0") == "1" && Array.IndexOf(langCodes, "auto") >= 0 && LangCode != "auto")
            {
                langBusy = true;
                cbLang.SelectedIndex = Array.IndexOf(langCodes, "auto");
                lastLang = "auto";
                langBusy = false;
            }
            statusLabel.Text = Ui.SettingsSaved;
        }
    }

    void LoadSettings()
    {
        try
        {
            int l = int.Parse(Reg.Get("Left", "-1"));
            if (l >= 0)
            {
                StartPosition = FormStartPosition.Manual;
                Location = new Point(l, int.Parse(Reg.Get("Top", "100")));
                Size = new Size(int.Parse(Reg.Get("Width", "820")), int.Parse(Reg.Get("Height", "560")));
            }
            string code = Reg.Get("LangCode", "");
            if (code.Length == 0) code = "ru";
            int li = Array.IndexOf(langCodes, code);
            if (li >= 0) cbLang.SelectedIndex = li;
        }
        catch { if (cbLang.Items.Count > 0) cbLang.SelectedIndex = 0; }
    }
    void SaveSettings()
    {
        Reg.Set("Left", Location.X); Reg.Set("Top", Location.Y);
        Reg.Set("Width", Size.Width); Reg.Set("Height", Size.Height);
        Reg.Set("LangCode", LangCode);
    }
}

static class Reg
{
    public static string Get(string name, string def)
    {
        try
        {
            using (RegistryKey k = Registry.CurrentUser.OpenSubKey(@"Software\DictNote"))
                if (k != null) { object o = k.GetValue(name); if (o != null) return o.ToString(); }
        }
        catch { }
        return def;
    }
    public static void Set(string name, object val)
    {
        try { using (RegistryKey k = Registry.CurrentUser.CreateSubKey(@"Software\DictNote")) k.SetValue(name, val); }
        catch { }
    }
}

// ffmpeg: поиск и перечисление dshow-микрофонов
static class Ff
{
    public static string Find()
    {
        string ff = Reg.Get("Ffmpeg", "");
        if (ff.Length > 0 && File.Exists(ff)) return ff;
        string local = Path.Combine(Paths.ExeDir, "ffmpeg.exe");
        if (File.Exists(local)) return local;
        string links = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"Microsoft\WinGet\Links\ffmpeg.exe");
        if (File.Exists(links)) return links;
        foreach (string dir in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';'))
        {
            try { string cand = Path.Combine(dir.Trim(), "ffmpeg.exe"); if (dir.Length > 0 && File.Exists(cand)) return cand; }
            catch { }
        }
        return null;
    }

    public static List<string> DshowMics(string ff)
    {
        List<string> res = new List<string>();
        try
        {
            ProcessStartInfo psi = new ProcessStartInfo(ff, "-hide_banner -list_devices true -f dshow -i dummy");
            // ВАЖНО: без -v error — список устройств ffmpeg печатает на уровне info
            psi.UseShellExecute = false; psi.RedirectStandardError = true; psi.CreateNoWindow = true;
            Process p = Process.Start(psi);
            string s;
            using (MemoryStream ms = new MemoryStream())
            {
                p.StandardError.BaseStream.CopyTo(ms); // ffmpeg печатает UTF-8, не надо кодировать через OEM CP
                s = Encoding.UTF8.GetString(ms.ToArray());
            }
            p.WaitForExit(15000);
            int a = s.IndexOf("DirectShow audio devices", StringComparison.Ordinal);
            int v = s.IndexOf("DirectShow video devices", StringComparison.Ordinal);
            // FFmpeg 8+: плоский список  "Имя" (audio)
            foreach (System.Text.RegularExpressions.Match m in System.Text.RegularExpressions.Regex.Matches(s, "\"([^\"]+)\"\\s*\\(audio\\)"))
                if (m.Groups[1].Value.Length > 0 && !res.Contains(m.Groups[1].Value)) res.Add(m.Groups[1].Value);
            if (res.Count > 0) return res;
            // старый формат: секция DirectShow audio devices
            if (a < 0) return res;
            string seg = s.Substring(a, (v > a ? v : s.Length) - a);
            foreach (System.Text.RegularExpressions.Match m in System.Text.RegularExpressions.Regex.Matches(seg, "\"([^\"]+)\""))
            {
                string nm = m.Groups[1].Value;
                if (nm.StartsWith("@") || nm.Length == 0) continue;
                if (!res.Contains(nm)) res.Add(nm);
            }
        }
        catch { }
        return res;
    }
}

class SettingsForm : Form
{
    CheckBox chkAuto;
    ComboBox cbSec, cbCap, cbMic;
    TextBox txtMirror;

    int S(int v) { return (int)(v * Dpi.Scale + 0.5f); }

    public SettingsForm()
    {
        AutoScaleMode = AutoScaleMode.None;
        Text = Ui.SettingsTitle;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        StartPosition = FormStartPosition.CenterParent;
        MaximizeBox = false; MinimizeBox = false;
        Font = new Font("Segoe UI", 9.5f);

        chkAuto = new CheckBox(); chkAuto.Text = Ui.CapAutosave;
        chkAuto.SetBounds(S(16), S(16), S(300), S(24));
        chkAuto.Checked = Reg.Get("Autosave", "1") == "1";

        Label ls = new Label(); ls.Text = Ui.CapInterval; ls.SetBounds(S(16), S(48), S(80), S(20));
        cbSec = new ComboBox(); cbSec.DropDownStyle = ComboBoxStyle.DropDownList; cbSec.SetBounds(S(100), S(44), S(160), S(24));
        cbSec.Items.AddRange(new object[] { "10 секунд", "30 секунд", "1 минута", "5 минут" });
        int sec = 10; int.TryParse(Reg.Get("AutosaveSec", "10"), out sec);
        cbSec.SelectedIndex = sec <= 10 ? 0 : sec <= 30 ? 1 : sec <= 60 ? 2 : 3;

        Label lm = new Label(); lm.Text = Ui.CapCapture; lm.SetBounds(S(16), S(84), S(200), S(20));
        cbCap = new ComboBox(); cbCap.DropDownStyle = ComboBoxStyle.DropDownList; cbCap.SetBounds(S(220), S(80), S(260), S(24));
        cbCap.Items.AddRange(new object[] { "авто (waveIn, фолбэк ffmpeg)", "только ffmpeg (dshow)" });
        cbCap.SelectedIndex = Reg.Get("Capture", "auto") == "ffmpeg" ? 1 : 0;

        Label lmic = new Label(); lmic.Text = Ui.CapMic; lmic.SetBounds(S(16), S(118), S(120), S(20));
        cbMic = new ComboBox(); cbMic.DropDownStyle = ComboBoxStyle.DropDownList; cbMic.SetBounds(S(140), S(114), S(340), S(24));
        FillMics();

        Label lmir = new Label(); lmir.Text = Ui.CapMirror; lmir.SetBounds(S(16), S(152), S(150), S(20));
        txtMirror = new TextBox(); txtMirror.SetBounds(S(170), S(148), S(310), S(24));
        txtMirror.Text = Reg.Get("Mirror", "");
        Label lmir2 = new Label();
        lmir2.Text = Ui.CapMirrorHint;
        lmir2.ForeColor = Color.Gray; lmir2.SetBounds(S(16), S(178), S(460), S(18));
        chkTimes = new CheckBox(); chkTimes.Text = Ui.CapTimes;
        chkTimes.SetBounds(S(16), S(206), S(300), S(24));
        chkTimes.Checked = Reg.Get("TimesDict", "0") == "1";

        chkAutoLang = new CheckBox(); chkAutoLang.Text = Ui.CapAutoLang;
        chkAutoLang.SetBounds(S(16), S(234), S(400), S(24));
        chkAutoLang.Checked = Reg.Get("AutoLang", "0") == "1";

        Label lte = new Label(); lte.Text = Ui.CapTransEngine; lte.SetBounds(S(16), S(266), S(120), S(20));
        cbTE = new ComboBox(); cbTE.DropDownStyle = ComboBoxStyle.DropDownList; cbTE.SetBounds(S(150), S(262), S(330), S(24));
        cbTE.Items.AddRange(new object[] { "OPUS — ru↔en (лёгкий, ~150 МБ)", "NLLB — 200 языков (~600 МБ)" });
        cbTE.SelectedIndex = Reg.Get("TransEngine", "opus") == "nllb" ? 1 : 0;

        Button ok = new Button(); ok.Text = Ui.Ok; ok.SetBounds(S(320), S(300), S(80), S(28)); ok.DialogResult = DialogResult.OK;
        Button cancel = new Button(); cancel.Text = Ui.Cancel; cancel.SetBounds(S(408), S(300), S(80), S(28)); cancel.DialogResult = DialogResult.Cancel;

        ClientSize = new Size(S(500), S(344));
        Controls.AddRange(new Control[] { chkAuto, ls, cbSec, lm, cbCap, lmic, cbMic, lmir, txtMirror, lmir2, chkTimes, chkAutoLang, lte, cbTE, ok, cancel });
        // применяем сразу при изменении — закрытие крестиком не должно «съедать» настройку
        EventHandler save = delegate { SaveValues(); };
        chkAuto.CheckedChanged += save; cbSec.SelectedIndexChanged += save; cbCap.SelectedIndexChanged += save;
        cbMic.SelectedIndexChanged += save; txtMirror.Leave += save; chkTimes.CheckedChanged += save;
        chkAutoLang.CheckedChanged += save; cbTE.SelectedIndexChanged += save;
        AcceptButton = ok; CancelButton = cancel;
    }

    CheckBox chkTimes;
    CheckBox chkAutoLang;
    ComboBox cbTE;

    void FillMics()
    {
        List<string> items = new List<string>();
        items.Add(Ui.MicDefault);
        List<string> names = new List<string>();
        foreach (string n in WaveInSource.DeviceNames()) if (!names.Contains(n)) names.Add(n);
        string ff = Ff.Find();
        if (ff != null)
            foreach (string n in Ff.DshowMics(ff)) if (!names.Contains(n)) names.Add(n);
        names.Sort();
        items.AddRange(names.ToArray());
        cbMic.Items.AddRange(items.ToArray());
        string cur = Reg.Get("Mic", "");
        int idx = cur.Length == 0 ? 0 : items.IndexOf(cur);
        cbMic.SelectedIndex = idx >= 0 ? idx : 0;
    }

    public void SaveValues()
    {
        Reg.Set("Autosave", chkAuto.Checked ? "1" : "0");
        int[] secs = new int[] { 10, 30, 60, 300 };
        Reg.Set("AutosaveSec", secs[Math.Max(0, Math.Min(3, cbSec.SelectedIndex))]);
        Reg.Set("Capture", cbCap.SelectedIndex == 1 ? "ffmpeg" : "auto");
        Reg.Set("Mic", cbMic.SelectedIndex <= 0 ? "" : cbMic.Text);
        Reg.Set("Mirror", txtMirror.Text.Trim());
        Reg.Set("TimesDict", chkTimes.Checked ? "1" : "0");
        Reg.Set("AutoLang", chkAutoLang.Checked ? "1" : "0");
        Reg.Set("TransEngine", cbTE.SelectedIndex == 1 ? "nllb" : "opus");
    }
}

class AboutForm : Form
{
    int S(int v) { return (int)(v * Dpi.Scale + 0.5f); }
    int y = 14;
    const int W = 580;

    public AboutForm()
    {
        Text = "О программе";
        FormBorderStyle = FormBorderStyle.FixedDialog;
        StartPosition = FormStartPosition.CenterParent;
        MaximizeBox = false; MinimizeBox = false;
        Font = new Font("Segoe UI", 9.5f);

        Add("DictNote " + Ui.Version + " — офлайн-диктовка и расшифровка речи", true);
        Add("Автор идеи и постановщик задач: Константин Сергеев (xor.world)");
        Add("Основную часть работы выполнила модель halogen Qwen 3.8");
        Add("(агент Hermes, Nous Research); автор — идеями, постановкой и тестированием.");
        Gap(10);
        Add("Движок распознавания: tinyasr — модель Zapformer (INT4, ~60 млн параметров).");
        Add("Языковой пакет весит 30–40 МБ; в комплекте русский с английским и");
        Add("украинским плюс служебные модели (~45 МБ), ещё ~75 языков докачиваются");
        Add("по одному при выборе. Определение языка — tinylid (~4 МБ).");
        Add("Движок и модели: © dkaraush / Telegram Messenger, лицензия GNU GPL v3+.");
        Gap(10);
        AddLink("Исходники программы: ", "https://github.com/Xordata/dictnote");
        AddLink("Релизы (скачивание): ", "https://github.com/Xordata/dictnote/releases");
        AddLink("Движок tinyasr: ", "https://github.com/dkaraush/tinyasr");
        AddLink("Модели: ", "https://huggingface.co/TelegramMessenger/TinyASR");
        Gap(10);
        Add("Программа распространяется под GNU GPL v3.");

        ClientSize = new Size(S(W), S(y + 46));
        Button ok = new Button(); ok.Text = Ui.Ok;
        ok.SetBounds(S(W - 96), S(y + 6), S(80), S(28));
        ok.DialogResult = DialogResult.OK; Controls.Add(ok);
        AcceptButton = ok;
    }

    void Gap(int g) { y += g; }

    void Add(string text, bool bold)
    {
        Label l = new Label();
        l.AutoSize = true;
        l.Text = text;
        if (bold) l.Font = new Font("Segoe UI", 11.5f, FontStyle.Bold);
        l.SetBounds(S(16), S(y), S(W - 32), S(22));
        Controls.Add(l);
        y += bold ? 28 : 20;
    }
    void Add(string text) { Add(text, false); }

    void AddLink(string caption, string url)
    {
        LinkLabel l = new LinkLabel();
        l.AutoSize = true;
        l.Text = caption + url;
        l.SetBounds(S(16), S(y), S(W - 32), S(22));
        l.Links.Add(caption.Length, url.Length, url);
        l.LinkClicked += delegate(object s, LinkLabelLinkClickedEventArgs e2)
        {
            string u = e2.Link.LinkData as string;
            if (u != null) { try { Process.Start(u); } catch { } }
        };
        Controls.Add(l);
        y += 20;
    }
}
