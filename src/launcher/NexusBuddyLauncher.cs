using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using System.Drawing;

internal sealed class NexusBuddyLauncher : Form {
    TextBox srcGameDir, dstGameDir, endpoint, model, apiKey, serverAddress, botName, javaPath, versionId;
    TextBox tokenBox, uuidBox, accessTokenBox;
    TextBox logBox;
    Button btnPrepare, btnLaunch, btnStop, btnUi, btnSave;
    Process gameProcess;
    string settingsPath;
    JavaScriptSerializer json = new JavaScriptSerializer();

    [STAThread]
    static void Main() {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new NexusBuddyLauncher());
    }

    NexusBuddyLauncher() {
        Text = "Nexus Buddy Launcher";
        Width = 980; Height = 760; StartPosition = FormStartPosition.CenterScreen;
        settingsPath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "NexusBuddy", "launcher.settings.json");
        var root = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 2, Padding = new Padding(10) };
        root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 58));
        root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 42));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        Controls.Add(root);

        var form = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, AutoSize = true };
        form.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 180));
        form.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        root.Controls.Add(form, 0, 0);
        root.SetRowSpan(form, 2);

        int row = 0;
        srcGameDir = AddRow(form, "Исходный .minecraft/game:", DefaultSource(), ref row);
        dstGameDir = AddRow(form, "Изолированный game dir:", Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "NexusBuddy", "second-client", "game"), ref row);
        versionId = AddRow(form, "Версия:", "NeoForge 1.21.1", ref row);
        javaPath = AddRow(form, "Java 21 (javaw.exe):", FindJava21(), ref row);
        endpoint = AddRow(form, "AI endpoint:", "https://api.groq.com/openai/v1/chat/completions", ref row);
        model = AddRow(form, "Модель:", "openrouter/free", ref row);
        apiKey = AddRow(form, "API key (локально):", "", ref row); apiKey.UseSystemPasswordChar = true;
        serverAddress = AddRow(form, "Адрес сервера:", "127.0.0.1:25565", ref row);
        botName = AddRow(form, "Имя второго игрока:", "NexusBuddy", ref row);
        tokenBox = AddRow(form, "Bridge token (auto):", "", ref row);
        uuidBox = AddRow(form, "UUID (offline/opt):", "", ref row);
        accessTokenBox = AddRow(form, "Access token (opt):", "", ref row); accessTokenBox.UseSystemPasswordChar = true;

        var buttons = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = true };
        btnPrepare = new Button { Text = "Подготовить", AutoSize = true }; btnPrepare.Click += delegate { RunAsync(Prepare); };
        btnLaunch = new Button { Text = "Запустить", AutoSize = true }; btnLaunch.Click += delegate { RunAsync(LaunchClient); };
        btnStop = new Button { Text = "Стоп", AutoSize = true }; btnStop.Click += delegate { RunAsync(StopClient); };
        btnUi = new Button { Text = "Открыть панель", AutoSize = true }; btnUi.Click += delegate { try { Process.Start("http://127.0.0.1:18765/ui"); } catch (Exception ex) { Log("UI open error: " + ex.Message); } };
        btnSave = new Button { Text = "Сохранить настройки", AutoSize = true }; btnSave.Click += delegate { SaveSettings(); Log("Настройки сохранены."); };
        buttons.Controls.Add(btnPrepare); buttons.Controls.Add(btnLaunch); buttons.Controls.Add(btnStop); buttons.Controls.Add(btnUi); buttons.Controls.Add(btnSave);
        form.Controls.Add(new Label { Text = "Действия:", AutoSize = true, Padding = new Padding(0, 8, 0, 0) }, 0, row);
        form.Controls.Add(buttons, 1, row); row++;

        var info = new Label { Dock = DockStyle.Fill, AutoSize = true, ForeColor = Color.DarkRed,
            Text = "Онлайн-сервера (online-mode=true) требуют легитимный второй аккаунт Microsoft. Лаунчер не обходит авторизацию. Для LAN/offline используется отдельное имя и локальный UUID. Токен/ключ не выводятся в лог." };
        form.Controls.Add(info, 0, row); form.SetColumnSpan(info, 2);

        var right = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 2, ColumnCount = 1 };
        right.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        right.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        root.Controls.Add(right, 1, 0); root.SetRowSpan(right, 2);
        right.Controls.Add(new Label { Text = "Лог", Dock = DockStyle.Top, AutoSize = true, Font = new Font(Font, FontStyle.Bold) }, 0, 0);
        logBox = new TextBox { Multiline = true, ScrollBars = ScrollBars.Both, Dock = DockStyle.Fill, ReadOnly = true, WordWrap = false };
        right.Controls.Add(logBox, 0, 1);

        LoadSettings();
        Log("Готово. Сначала нажми 'Подготовить', затем 'Запустить'.");
        Log("Исходный TLauncher не изменяется: копия делается в изолированный каталог.");
    }

    TextBox AddRow(TableLayoutPanel panel, string label, string value, ref int row) {
        panel.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        panel.Controls.Add(new Label { Text = label, AutoSize = true, Padding = new Padding(0, 6, 0, 0) }, 0, row);
        var tb = new TextBox { Text = value, Dock = DockStyle.Fill };
        panel.Controls.Add(tb, 1, row);
        row++;
        return tb;
    }

    string DefaultSource() {
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), ".tlauncher", "legacy", "Minecraft", "game");
    }

    void RunAsync(Action action) {
        ThreadPool.QueueUserWorkItem(delegate {
            try { action(); }
            catch (Exception ex) { Log("ОШИБКА: " + ex.Message); Log(ex.ToString()); }
        });
    }

    void Log(string msg) {
        if (IsDisposed) return;
        if (InvokeRequired) { BeginInvoke(new Action(delegate { Log(msg); })); return; }
        string line = DateTime.Now.ToString("HH:mm:ss") + " " + msg + Environment.NewLine;
        logBox.AppendText(line);
    }

    void SaveSettings() {
        try {
            Directory.CreateDirectory(Path.GetDirectoryName(settingsPath));
            var d = new Dictionary<string, object>();
            d["srcGameDir"] = srcGameDir.Text; d["dstGameDir"] = dstGameDir.Text; d["versionId"] = versionId.Text;
            d["javaPath"] = javaPath.Text; d["endpoint"] = endpoint.Text; d["model"] = model.Text;
            d["apiKey"] = apiKey.Text; d["serverAddress"] = serverAddress.Text; d["botName"] = botName.Text;
            d["token"] = tokenBox.Text; d["uuid"] = uuidBox.Text;
            File.WriteAllText(settingsPath, json.Serialize(d), Encoding.UTF8);
        } catch (Exception ex) { Log("Не удалось сохранить настройки: " + ex.Message); }
    }

    void LoadSettings() {
        try {
            if (!File.Exists(settingsPath)) return;
            var d = json.Deserialize<Dictionary<string, object>>(File.ReadAllText(settingsPath, Encoding.UTF8));
            if (d == null) return;
            Set(d, "srcGameDir", srcGameDir); Set(d, "dstGameDir", dstGameDir); Set(d, "versionId", versionId);
            Set(d, "javaPath", javaPath); Set(d, "endpoint", endpoint); Set(d, "model", model);
            Set(d, "apiKey", apiKey); Set(d, "serverAddress", serverAddress); Set(d, "botName", botName);
            Set(d, "token", tokenBox); Set(d, "uuid", uuidBox);
        } catch (Exception ex) { Log("Не удалось загрузить настройки: " + ex.Message); }
    }
    void Set(Dictionary<string, object> d, string k, TextBox tb) { object v; if (d.TryGetValue(k, out v) && v != null) tb.Text = v.ToString(); }

    void Prepare() {
        string src = srcGameDir.Text.Trim();
        string dst = dstGameDir.Text.Trim();
        if (!Directory.Exists(src)) throw new DirectoryNotFoundException("Исходная папка не найдена: " + src);
        Directory.CreateDirectory(dst);
        Log("Подготовка изолированного клиента: " + dst);

        EnsureJunctionOrCopy(Path.Combine(src, "libraries"), Path.Combine(dst, "libraries"), false);
        EnsureJunctionOrCopy(Path.Combine(src, "assets"), Path.Combine(dst, "assets"), false);
        EnsureJunctionOrCopy(Path.Combine(src, "versions"), Path.Combine(dst, "versions"), true); // mutable natives/json
        CopyDirMerge(Path.Combine(src, "mods"), Path.Combine(dst, "mods"));
        CopyDirMerge(Path.Combine(src, "config"), Path.Combine(dst, "config"));
        CopyDirMerge(Path.Combine(src, "defaultconfigs"), Path.Combine(dst, "defaultconfigs"));
        CopyDirMerge(Path.Combine(src, "resourcepacks"), Path.Combine(dst, "resourcepacks"));
        CopyDirMerge(Path.Combine(src, "shaderpacks"), Path.Combine(dst, "shaderpacks"));
        CopyFileIfExists(Path.Combine(src, "options.txt"), Path.Combine(dst, "options.txt"));
        CopyFileIfExists(Path.Combine(src, "servers.dat"), Path.Combine(dst, "servers.dat"));

        string modsDst = Path.Combine(dst, "mods");
        Directory.CreateDirectory(modsDst);
        foreach (string old in Directory.GetFiles(modsDst, "nexusbuddy-*.jar")) { File.Delete(old); Log("Удалён старый мод: " + Path.GetFileName(old)); }
        string jar = FindBuiltJar();
        if (jar == null) throw new FileNotFoundException("Не найден JAR мода. Сначала собери мод или положи nexusbuddy-*.jar рядом с лаунчером.");
        string jarDst = Path.Combine(modsDst, Path.GetFileName(jar));
        File.Copy(jar, jarDst, true);
        Log("Скопирован мод: " + jarDst);

        EnsureConfigFiles(dst);
        SaveSettings();
        Log("Подготовка завершена.");
        Log("Важно: если исходная сборка TFMG падает сама по себе (см. report.txt), второй клиент тоже унаследует этот краш. Для проверки Nexus Buddy используй чистый профиль NeoForge+NexusBuddy или отключи конфликтный мод.");
    }

    string FindBuiltJar() {
        string exeDir = AppDomain.CurrentDomain.BaseDirectory;
        string[] candidates = new string[] { Path.Combine(exeDir, "nexusbuddy-0.1.0.jar"), Path.Combine(exeDir, "nexusbuddy.jar") };
        foreach (string c in candidates) if (File.Exists(c)) return c;
        foreach (string f in Directory.GetFiles(exeDir, "nexusbuddy-*.jar")) return f;
        string[] dirs = new string[] { Path.Combine(exeDir, "..", "build", "libs"), Path.Combine(Directory.GetCurrentDirectory(), "dist"), Path.Combine(Directory.GetCurrentDirectory(), "build", "libs") };
        foreach (string d in dirs) if (Directory.Exists(d)) foreach (string f in Directory.GetFiles(d, "nexusbuddy-*.jar")) return f;
        return null;
    }

    void EnsureConfigFiles(string dstGameDirPath) {
        string cfgDir = Path.Combine(dstGameDirPath, "config");
        Directory.CreateDirectory(cfgDir);
        string ai = Path.Combine(cfgDir, "nexusbuddy.properties");
        string client = Path.Combine(cfgDir, "nexusbuddy-client.properties");
        Dictionary<string,string> aiMap = ReadProps(ai);
        // Preserve existing config values (user may have edited file manually). Only fill missing/empty.
        SetDefault(aiMap, "endpoint", endpoint.Text.Trim());
        SetDefault(aiMap, "model", model.Text.Trim());
        SetDefault(aiMap, "api_key", "");
        bool fileHadEndpoint = aiMap.ContainsKey("endpoint") && !string.IsNullOrWhiteSpace(aiMap["endpoint"]);
        bool fileHadModel = aiMap.ContainsKey("model") && !string.IsNullOrWhiteSpace(aiMap["model"]);
        bool fileHadKey = aiMap.ContainsKey("api_key") && !string.IsNullOrWhiteSpace(aiMap["api_key"]);
        string uiEndpoint = endpoint.Text.Trim();
        string uiModel = model.Text.Trim();
        string uiKey = apiKey.Text.Trim();
        bool endpointIsDefault = uiEndpoint == "" || uiEndpoint == "https://openrouter.ai/api/v1/chat/completions" || uiEndpoint == "https://api.groq.com/openai/v1/chat/completions";
        bool modelIsDefault = uiModel == "" || uiModel == "openrouter/free" || uiModel == "openai/gpt-oss-20b" || uiModel == "llama-3.1-8b-instant";
        if (uiEndpoint.Length > 0 && (!fileHadEndpoint || !endpointIsDefault)) aiMap["endpoint"] = uiEndpoint;
        if (uiModel.Length > 0 && (!fileHadModel || !modelIsDefault)) aiMap["model"] = uiModel;
        if (uiKey.Length > 0) aiMap["api_key"] = uiKey;
        SetDefault(aiMap, "temperature", "0.15");
        SetDefault(aiMap, "max_tokens", "1200");
        SetDefault(aiMap, "request_timeout_ms", "45000");
        SetDefault(aiMap, "connect_timeout_ms", "12000");
        SetDefault(aiMap, "retries", "2");
        SetDefault(aiMap, "rate_limit_ms", "1200");
        SetDefault(aiMap, "max_steps", "120");
        SetDefault(aiMap, "max_action_ticks", "100");
        SetDefault(aiMap, "allow_mining", "true");
        SetDefault(aiMap, "allow_building", "true");
        SetDefault(aiMap, "allow_containers", "true");
        SetDefault(aiMap, "allow_crafting", "true");
        SetDefault(aiMap, "allow_combat", "false");
        SetDefault(aiMap, "allow_chat", "true");
        SetDefault(aiMap, "legacy_mob_enabled", "false");
        aiMap["server_address"] = serverAddress.Text.Trim();
        aiMap["bot_name"] = botName.Text.Trim();
        WriteProps(ai, aiMap, "Nexus Buddy AI provider settings. Keep api_key private.");

        Dictionary<string,string> cMap = ReadProps(client);
        string token = tokenBox.Text.Trim();
        if (token.Length == 0) { token = cMap.ContainsKey("pairing_token") ? cMap["pairing_token"] : (Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N")); }
        tokenBox.Text = token;
        cMap["pairing_token"] = token;
        SetDefault(cMap, "bridge_port", "18765");
        SetDefault(cMap, "bridge_bind", "0.0.0.0");
        SetDefault(cMap, "auto_start_bridge", "true");
        WriteProps(client, cMap, "Local Nexus Buddy client bridge secret. Do not share.");
        Log("Конфиг записан: " + ai);
        Log("Bridge token обновлён локально (не логируется).");
    }

    void SetDefault(Dictionary<string,string> map, string key, string value) { if (!map.ContainsKey(key) || map[key] == null || map[key] == "") map[key] = value; }

    Dictionary<string,string> ReadProps(string path) {
        var map = new Dictionary<string,string>();
        if (!File.Exists(path)) return map;
        foreach (string line in File.ReadAllLines(path, Encoding.UTF8)) {
            string t = line.Trim();
            if (t.Length == 0 || t.StartsWith("#") || t.StartsWith("!")) continue;
            int eq = t.IndexOf('=');
            if (eq < 0) eq = t.IndexOf(':');
            if (eq < 0) continue;
            map[t.Substring(0, eq).Trim()] = t.Substring(eq + 1).Trim();
        }
        return map;
    }
    void WriteProps(string path, Dictionary<string,string> map, string comment) {
        var sb = new StringBuilder();
        sb.AppendLine("# " + comment);
        sb.AppendLine("# " + DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss"));
        foreach (var kv in map) sb.AppendLine(kv.Key + "=" + (kv.Value == null ? "" : kv.Value));
        File.WriteAllText(path, sb.ToString(), new UTF8Encoding(false));
    }

    void EnsureJunctionOrCopy(string src, string dst, bool copyInstead) {
        if (Directory.Exists(dst)) { Log("Уже существует: " + dst); return; }
        if (!Directory.Exists(src)) { Log("Пропуск (нет источника): " + src); return; }
        if (!copyInstead) {
            try {
                ProcessStartInfo psi = new ProcessStartInfo("cmd.exe", "/c mklink /J " + Q(dst) + " " + Q(src));
                psi.UseShellExecute = false; psi.RedirectStandardOutput = true; psi.RedirectStandardError = true; psi.CreateNoWindow = true;
                Process p = Process.Start(psi);
                string o = p.StandardOutput.ReadToEnd(); string e = p.StandardError.ReadToEnd(); p.WaitForExit();
                if (p.ExitCode == 0) { Log("Junction: " + dst + " -> " + src); return; }
                Log("Junction не удался, fallback copy: " + e + " " + o);
            } catch (Exception ex) { Log("Junction ошибка, fallback copy: " + ex.Message); }
        }
        Log("Копирование: " + src);
        CopyDirMerge(src, dst);
    }

    void CopyDirMerge(string src, string dst) {
        if (!Directory.Exists(src)) { Log("Пропуск (нет): " + src); return; }
        Directory.CreateDirectory(dst);
        foreach (string dir in Directory.GetDirectories(src, "*", SearchOption.AllDirectories)) {
            string rel = dir.Substring(src.Length).TrimStart(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            Directory.CreateDirectory(Path.Combine(dst, rel));
        }
        foreach (string file in Directory.GetFiles(src, "*", SearchOption.AllDirectories)) {
            string rel = file.Substring(src.Length).TrimStart(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            string target = Path.Combine(dst, rel);
            Directory.CreateDirectory(Path.GetDirectoryName(target));
            bool copy = true;
            if (File.Exists(target)) {
                FileInfo a = new FileInfo(file); FileInfo b = new FileInfo(target);
                if (a.Length == b.Length && Math.Abs((a.LastWriteTimeUtc - b.LastWriteTimeUtc).TotalSeconds) < 2) copy = false;
            }
            if (copy) File.Copy(file, target, true);
        }
        Log("Скопировано: " + src + " -> " + dst);
    }

    void CopyFileIfExists(string src, string dst) {
        if (!File.Exists(src)) return;
        Directory.CreateDirectory(Path.GetDirectoryName(dst));
        File.Copy(src, dst, true);
        Log("Файл: " + Path.GetFileName(src));
    }

    void LaunchClient() {
        SaveSettings();
        string dst = dstGameDir.Text.Trim();
        string ver = versionId.Text.Trim();
        string src = srcGameDir.Text.Trim();
        if (!Directory.Exists(dst)) throw new DirectoryNotFoundException("Сначала нажми Подготовить. Не найдена папка: " + dst);

        // Launch via original TLauncher (most compatible) but with isolated game dir/settings.
        string srcTl = Directory.GetParent(src) == null ? null : Directory.GetParent(src).FullName; // ...\Minecraft
        if (srcTl == null || !File.Exists(Path.Combine(srcTl, "TL.exe"))) {
            srcTl = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), ".tlauncher", "legacy", "Minecraft");
        }
        string tlExe = Path.Combine(srcTl, "TL.exe");
        if (!File.Exists(tlExe)) throw new FileNotFoundException("Не найден TL.exe: " + tlExe);

        string localTl = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "NexusBuddy", "tlauncher");
        Directory.CreateDirectory(localTl);
        string name = botName.Text.Trim(); if (name.Length == 0) name = "NexusBuddy";

        // Most reliable one-click path: install NexusBuddy into the original TLauncher game dir and launch original TLauncher normally.
        // This avoids broken TL custom-dir launch and avoids incompatible direct Java bootstrap.
        try {
            string modsSrc = Path.Combine(src, "mods");
            Directory.CreateDirectory(modsSrc);
            foreach (string old in Directory.GetFiles(modsSrc, "nexusbuddy-*.jar")) File.Delete(old);
            string jar = FindBuiltJar();
            if (jar != null) { File.Copy(jar, Path.Combine(modsSrc, Path.GetFileName(jar)), true); Log("Мод установлен в основной профиль: " + modsSrc); }
            EnsureConfigFiles(src);
        } catch (Exception ex) {
            Log("Не удалось обновить основной профиль (продолжаю запуск): " + ex.Message);
        }

        Log("Запуск оригинального TLauncher.");
        Log("В TLauncher выбери/запусти версию " + ver + " обычной кнопкой Играть.");
        Log("NexusBuddy установлен в mods/config основного профиля.");
        Log("ЛЁГКИЙ РЕЖИМ (рекомендуется): запускай ОДИН Minecraft и тестируй команды в своём мире (автопилот управляет твоим персонажем).");
        Log("Режим второго клиента (тяжёлый) пока не использовать на этом ПК.");

        ProcessStartInfo psi = new ProcessStartInfo();
        psi.FileName = tlExe;
        psi.WorkingDirectory = srcTl;
        psi.UseShellExecute = false;
        psi.CreateNoWindow = false;
        gameProcess = Process.Start(psi);
        Log("TLauncher запущен PID=" + gameProcess.Id);
    }

    string UpsertProp(string props, string key, string value) {
        if (props == null) props = "";
        string pattern = "(?m)^" + System.Text.RegularExpressions.Regex.Escape(key) + "=.*$";
        if (System.Text.RegularExpressions.Regex.IsMatch(props, pattern)) return System.Text.RegularExpressions.Regex.Replace(props, pattern, key + "=" + value);
        if (props.Length > 0 && !props.EndsWith("\n")) props += Environment.NewLine;
        return props + key + "=" + value + Environment.NewLine;
    }

    void AddDefaultJvm(List<string> args, string natives, string classpath) {
        args.Add("-Xmx4G");
        args.Add("-XX:+UseG1GC");
        args.Add("-Djava.library.path=" + natives);
        args.Add("-cp");
        args.Add(classpath);
    }

    void EnsureArg(List<string> args, string value) { if (!args.Contains(value)) args.Insert(0, value); }
    bool ContainsArg(List<string> args, string value) { foreach (string a in args) if (string.Equals(a, value, StringComparison.OrdinalIgnoreCase)) return true; return false; }

    void AppendModernArgs(List<string> args, object gameObj, string name, string uuid, string token, string userType, string gameDir, string assetsDir, string assetIndex, string ver, string librariesDir, string classpath, string natives) {
        object[] arr = gameObj as object[];
        if (arr == null) return;
        foreach (object item in arr) {
            if (item is string) {
                args.Add(ReplaceTokens((string)item, name, uuid, token, userType, gameDir, assetsDir, assetIndex, ver, librariesDir, classpath, natives));
            } else if (item is Dictionary<string, object>) {
                var dict = (Dictionary<string, object>)item;
                if (!RulesAllow(dict)) continue;
                if (!dict.ContainsKey("value")) continue;
                object val = dict["value"];
                if (val is string) args.Add(ReplaceTokens((string)val, name, uuid, token, userType, gameDir, assetsDir, assetIndex, ver, librariesDir, classpath, natives));
                else {
                    object[] vals = val as object[];
                    if (vals != null) foreach (object v in vals) if (v is string) args.Add(ReplaceTokens((string)v, name, uuid, token, userType, gameDir, assetsDir, assetIndex, ver, librariesDir, classpath, natives));
                }
            }
        }
    }

    bool RulesAllow(Dictionary<string, object> dict) {
        if (!dict.ContainsKey("rules")) return true;
        object[] rules = dict["rules"] as object[];
        if (rules == null) return true;
        bool allow = false;
        foreach (object r in rules) {
            var rule = r as Dictionary<string, object>;
            if (rule == null) continue;
            string action = rule.ContainsKey("action") ? rule["action"].ToString() : "";
            bool match = true;
            if (rule.ContainsKey("os")) {
                var os = rule["os"] as Dictionary<string, object>;
                if (os != null && os.ContainsKey("name") && os["name"].ToString().ToLowerInvariant() != "windows") match = false;
                if (os != null && os.ContainsKey("arch") && os["arch"].ToString().ToLowerInvariant().IndexOf("64") < 0 && os["arch"].ToString().ToLowerInvariant() == "x86") match = false;
            }
            if (rule.ContainsKey("features")) {
                match = false; // demo/custom resolution/quick play features not enabled by default
            }
            if (match) allow = action == "allow";
        }
        return allow;
    }

    string ReplaceTokens(string s, string name, string uuid, string token, string userType, string gameDir, string assetsDir, string assetIndex, string ver, string librariesDir, string classpath, string natives) {
        return s.Replace("${auth_player_name}", name)
            .Replace("${version_name}", ver)
            .Replace("${game_directory}", gameDir)
            .Replace("${assets_root}", assetsDir)
            .Replace("${assets_index_name}", assetIndex)
            .Replace("${auth_uuid}", uuid)
            .Replace("${auth_access_token}", token)
            .Replace("${user_type}", userType)
            .Replace("${version_type}", "release")
            .Replace("${clientid}", "")
            .Replace("${auth_xuid}", "")
            .Replace("${user_properties}", "{}")
            .Replace("${library_directory}", librariesDir)
            .Replace("${classpath_separator}", ";")
            .Replace("${natives_directory}", natives)
            .Replace("${launcher_name}", "NexusBuddy")
            .Replace("${launcher_version}", "1.0")
            .Replace("${classpath}", classpath);
    }

    IEnumerable<string> SplitArgs(string s) {
        var list = new List<string>();
        if (s == null) return list;
        bool q = false; var cur = new StringBuilder();
        foreach (char c in s) {
            if (c == '"') { q = !q; continue; }
            if (!q && char.IsWhiteSpace(c)) { if (cur.Length > 0) { list.Add(cur.ToString()); cur.Length = 0; } continue; }
            cur.Append(c);
        }
        if (cur.Length > 0) list.Add(cur.ToString());
        return list;
    }

    string BuildClasspath(Dictionary<string, object> root, string librariesDir, string versionJar) {
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var parts = new List<string>();
        if (root.ContainsKey("libraries")) {
            object[] libs = root["libraries"] as object[];
            if (libs != null) {
                foreach (object libObj in libs) {
                    var lib = libObj as Dictionary<string, object>;
                    if (lib == null) continue;
                    if (!RulesAllow(lib)) continue;
                    string path = null;
                    if (lib.ContainsKey("downloads")) {
                        var downloads = lib["downloads"] as Dictionary<string, object>;
                        if (downloads != null && downloads.ContainsKey("artifact")) {
                            var art = downloads["artifact"] as Dictionary<string, object>;
                            if (art != null && art.ContainsKey("path")) path = art["path"].ToString();
                        }
                    }
                    if (path == null && lib.ContainsKey("name")) path = MavenToPath(lib["name"].ToString());
                    if (path == null) continue;
                    string full = Path.Combine(librariesDir, path.Replace('/', Path.DirectorySeparatorChar));
                    if (File.Exists(full) && seen.Add(full)) parts.Add(full);
                }
            }
        }
        if (File.Exists(versionJar) && seen.Add(versionJar)) parts.Add(versionJar);
        return string.Join(";", parts.ToArray());
    }

    string MavenToPath(string name) {
        string[] p = name.Split(':');
        if (p.Length < 3) return null;
        string group = p[0].Replace('.', '/');
        string art = p[1];
        string ver = p[2];
        string cls = p.Length > 3 ? "-" + p[3] : "";
        return group + "/" + art + "/" + ver + "/" + art + "-" + ver + cls + ".jar";
    }

    string ResolveJava() {
        string p = javaPath.Text.Trim();
        if (p.Length > 0 && File.Exists(p)) return p;
        return FindJava21();
    }

    string FindJava21() {
        string[] candidates = new string[] {
            @"C:\Program Files\Eclipse Adoptium\jdk-21.0.13.1+2-hotspot\bin\javaw.exe",
            @"C:\Program Files\Eclipse Adoptium\jdk-21\bin\javaw.exe",
            @"C:\Program Files\Java\jdk-21\bin\javaw.exe",
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "Eclipse Adoptium", "jdk-21", "bin", "javaw.exe")
        };
        foreach (string c in candidates) if (File.Exists(c)) return c;
        string jh = Environment.GetEnvironmentVariable("JAVA_HOME");
        if (!string.IsNullOrEmpty(jh)) { string jw = Path.Combine(jh, "bin", "javaw.exe"); if (File.Exists(jw)) return jw; }
        return "javaw.exe";
    }

    string OfflineUuid(string name) {
        using (var md5 = System.Security.Cryptography.MD5.Create()) {
            byte[] data = md5.ComputeHash(Encoding.UTF8.GetBytes("OfflinePlayer:" + name));
            data[6] = (byte)((data[6] & 0x0f) | 0x30);
            data[8] = (byte)((data[8] & 0x3f) | 0x80);
            var sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.Append(data[i].ToString("x2"));
            string h = sb.ToString();
            return h.Substring(0,8)+"-"+h.Substring(8,4)+"-"+h.Substring(12,4)+"-"+h.Substring(16,4)+"-"+h.Substring(20,12);
        }
    }

    string JoinArgs(List<string> args) {
        var sb = new StringBuilder();
        foreach (string a in args) { if (sb.Length > 0) sb.Append(' '); sb.Append(Q(a)); }
        return sb.ToString();
    }
    string Q(string a) {
        if (a == null) return "\"\"";
        if (a.IndexOf(' ') < 0 && a.IndexOf('"') < 0 && a.IndexOf('\t') < 0) return a;
        return "\"" + a.Replace("\\", "\\\\").Replace("\"", "\\\"") + "\"";
    }

    void StopClient() {
        try {
            string token = tokenBox.Text.Trim();
            if (token.Length == 0) {
                string cfg = Path.Combine(dstGameDir.Text.Trim(), "config", "nexusbuddy-client.properties");
                var map = ReadProps(cfg);
                if (map.ContainsKey("pairing_token")) token = map["pairing_token"];
            }
            if (token.Length > 0) {
                var req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:18765/agent/stop");
                req.Method = "POST"; req.Timeout = 2000; req.Headers["Authorization"] = "Bearer " + token;
                byte[] body = Encoding.UTF8.GetBytes("{}");
                req.ContentType = "application/json"; req.ContentLength = body.Length;
                using (var s = req.GetRequestStream()) s.Write(body, 0, body.Length);
                using (var resp = req.GetResponse()) { }
                Log("Отправлен /agent/stop.");
                Thread.Sleep(800);
            }
        } catch (Exception ex) { Log("Мягкая остановка не удалась: " + ex.Message); }

        try {
            if (gameProcess != null && !gameProcess.HasExited) { gameProcess.Kill(); Log("Процесс Minecraft завершён."); }
            else { Log("Процесс Minecraft не запущен этим лаунчером."); }
        } catch (Exception ex) { Log("Ошибка остановки процесса: " + ex.Message); }
    }
}
