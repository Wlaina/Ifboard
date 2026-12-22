using System.Windows;
using IfboardWin.Models;
using IfboardWin.Services;
using IfboardWin.Theme;
using MessageBox = System.Windows.MessageBox;

namespace IfboardWin;

/// <summary>「快捷键」页：每一项都能录新的、关掉、恢复默认</summary>
public partial class MainWindow
{
    private List<(SettingRow Row, HotkeyBox Box)>? _hotkeyRows;

    private static App? Host => System.Windows.Application.Current as App;

    private List<(SettingRow Row, HotkeyBox Box)> HotkeyRows
    {
        get
        {
            if (_hotkeyRows != null) return _hotkeyRows;
            _hotkeyRows = [];
            foreach (var row in AllRows(PageShortcuts))
            {
                if (row.Content is not HotkeyBox box) continue;
                box.ChordPicked = SaveHotkey;
                box.RecordingChanged = on => Host?.SuspendHotkeys(on);
                _hotkeyRows.Add((row, box));
            }
            return _hotkeyRows;
        }
    }

    /// <summary>把每一项现在的按键、可不可用显示出来，别处提到按键的说明也跟着换</summary>
    internal void RefreshHotkeyUi()
    {
        var s = AppSettingsService.Load();
        foreach (var (row, box) in HotkeyRows)
        {
            SetRowAvailable(row, Hotkeys.Available(box.ActionId, s));
            var chord = Hotkeys.Get(box.Action, s, _rimePrefs);
            box.Show(chord, chord != null && Host?.IsHotkeyBlocked(box.ActionId) == true ? "被另一个程序占用，换一个才能用" : null);
        }
        HotkeyClipSection.Visibility = Descend(HotkeyClipSection).Any(r => r.Visibility == Visibility.Visible)
            ? Visibility.Visible : Visibility.Collapsed;

        var clip = Hotkeys.Get(Hotkeys.Find(Hotkeys.Clip)!, s);
        ClipPanelRow.Hint = (clip is { } c ? $"按 {c} 在鼠标旁弹出，" : "在鼠标旁弹出，")
                            + "左边是最近复制的，右边一直显示固定的条目。按 Enter 粘贴，直接打字就能搜索。";
        var punct = _rimePrefs.AsciiPunctKey;
        AsciiPunctRow.Hint = "关闭时打出 ，。？；打开后默认打出 , . ?。"
                             + (punct.Length > 0 ? $"随时可按 {punct} 临时切换。" : "");
        var menu = _rimePrefs.MenuKey;
        KeepBothSchemasRow.Hint = (menu.Length > 0 ? $"打开后，按 {menu} 可以临时切换" : "打开后，可以在方案选单里临时切换（要先在「快捷键」里给方案选单设一个键）")
                                  + "：默认是全拼就留小鹤双拼，默认是其他方案就留全拼。";
        UpdateRowSeparators();
    }

    private string? SaveHotkey(HotkeyBox box, Chord? chord)
    {
        var action = box.Action;
        var s = AppSettingsService.Load();
        if (chord == Hotkeys.Get(action, s, _rimePrefs)) return null;
        string? freed = null;
        if (chord is { } c)
        {
            // 功能关着、页面上看不到的那些不该拦住别人，直接让出来
            foreach (var other in Hotkeys.All.Where(a => a.Global && a.Id != action.Id && !Hotkeys.Available(a.Id, s)))
            {
                if (Hotkeys.Get(other, s) != c) continue;
                Hotkeys.SetGlobal(s, other, null);
                freed = other.Name;
            }
            if (Hotkeys.Reject(action, c, s, _rimePrefs) is { } reason) return reason;
            if (action.Global && Host?.CanRegisterHotkey(c) == false) return $"{c} 已经被另一个程序占用，换一个吧";
        }

        if (action.Global)
        {
            Hotkeys.SetGlobal(s, action, chord);
        }
        else
        {
            Hotkeys.SetRime(_rimePrefs, action.Id, chord?.ToString() ?? "");
            RimeControl_Changed(box, new RoutedEventArgs());
        }
        if (action.Global || freed != null)
        {
            AppSettingsService.Save(s);
            _settings.Hotkeys = s.Hotkeys;
            Host?.ApplyHotkeys(s, notify: false);
        }
        RefreshHotkeyUi();
        if (action.Global) ShowToast(chord == null ? "已关掉这个快捷键" : $"已改成 {chord}");
        if (chord is { } saved) box.SetMessage(freed != null ? $"原来给「{freed}」用的，它现在关着，已经让出来" : Caution(action, saved), error: false);
        return null;
    }

    /// <summary>能用，但会影响别的软件时提醒一句</summary>
    private static string? Caution(HotkeyAction action, Chord c)
    {
        if (action.Id == Hotkeys.Forget) return null; // 只在有候选词时生效
        if (HotkeyBox.AltGrChar(c) is { } ch) return $"你的键盘用这组键打「{ch}」，以后会打不出来";
        if (c.Ctrl && !c.Alt && !c.Shift && c.Vk is >= 'A' and <= 'Z' && c != Chord.Parse(action.Default))
            return $"别的软件里原来的 {c} 会用不了";
        return null;
    }

    private void ResetHotkeys_Click(object sender, RoutedEventArgs e)
    {
        if (MessageBox.Show(this, "把这一页的快捷键全部恢复成默认的？", "Ifboard", MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
        var s = AppSettingsService.Load();
        s.Hotkeys = null;
        AppSettingsService.Save(s);
        _settings.Hotkeys = null;
        var changed = false;
        foreach (var a in Hotkeys.All.Where(a => !a.Global && Hotkeys.GetRime(_rimePrefs, a.Id) != a.Default))
        {
            Hotkeys.SetRime(_rimePrefs, a.Id, a.Default);
            changed = true;
        }
        if (changed) RimeControl_Changed(sender, e);
        Host?.ApplyHotkeys(s, notify: false);
        RefreshHotkeyUi();
        ShowToast("已恢复默认快捷键");
    }
}
