using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using DvPlayer.Controls;
using DvPlayer.Services;
using DvPlayer.Views;

namespace DvPlayer.Dialogs;

/// <summary>长按标题呼出的隐藏服务器列表与单源隐私管理窗口。</summary>
public partial class PrivateServersDialog : Window
{
    private string? _manageSourceId;
    private bool _flowBusy;
    private bool _closed;
    private bool _unlockedClose;

    /// <summary>解锁并挂载成功、等待主窗口打开库页的源 id；未解锁则为 null。</summary>
    public string? UnlockedSourceId { get; private set; }

    public PrivateServersDialog()
    {
        InitializeComponent();
        DialogScrim.FitToOwnerOnLoad(this);
        // 列表封顶随 owner 窗口高度自适应：窗口高就多露行，矮窗口保底 240、
        // 最高 560，超出进滚动。思路与 macOS 隐私卡一致，但常数各按本端布局取：
        // 这里窗口高减 240（标题行加按钮区留得多），macOS 侧减 200。
        Loaded += (_, _) =>
        {
            if (Owner is { } owner && owner.IsLoaded)
            {
                ListScroll.MaxHeight = Math.Clamp(owner.ActualHeight - 240, 240, 560);
            }
        };
        Activated += OnActivated;
        Closed += (_, _) => _closed = true;
        Closing += OnClosingGuard;
    }

    /// <summary>打开隐藏服务器列表；没有存活隐藏源时静默不弹窗。返回解锁后要打开的源 id。</summary>
    public static string? PickToOpen(Window? owner)
    {
        var settings = AppServices.Instance.Settings;
        if (PrivacySourceRules.LiveHiddenConfigs(settings.Sources, settings.PrivacySources).Count == 0)
        {
            return null;
        }

        var dialog = new PrivateServersDialog();
        if (owner is not null && !ReferenceEquals(owner, dialog))
        {
            dialog.Owner = owner;
        }

        dialog.RenderListRows();
        dialog.ShowDialog();
        return dialog.UnlockedSourceId;
    }

    /// <summary>截图巡检用：非模态打开隐藏列表（PickToOpen 走 ShowDialog 会卡住
    /// 截图流程），这里只 Show 给合成截图用。没有存活隐藏源时返回 null。</summary>
    public static PrivateServersDialog? ShowForShot(Window? owner)
    {
        var settings = AppServices.Instance.Settings;
        if (PrivacySourceRules.LiveHiddenConfigs(settings.Sources, settings.PrivacySources).Count == 0)
        {
            return null;
        }

        var dialog = new PrivateServersDialog();
        if (owner is not null && !ReferenceEquals(owner, dialog))
        {
            dialog.Owner = owner;
        }
        dialog.RenderListRows();
        dialog.Show();
        return dialog;
    }

    private void OnClosingGuard(object? sender, CancelEventArgs e)
    {
        if (_flowBusy && !_unlockedClose)
        {
            e.Cancel = true;
        }
    }

    private void OnActivated(object? sender, EventArgs e)
    {
        if (_flowBusy || _closed) return;
        var settings = AppServices.Instance.Settings;
        var hidden = PrivacySourceRules.LiveHiddenConfigs(settings.Sources, settings.PrivacySources);
        if (hidden.Count == 0)
        {
            Close();
            return;
        }

        if (_manageSourceId is null)
        {
            RenderListRows();
        }
        else if (hidden.All(s => s.Id != _manageSourceId))
        {
            ShowListView();
        }
    }

    private void RenderListRows()
    {
        var services = AppServices.Instance;
        var settings = services.Settings;
        var hidden = PrivacySourceRules.LiveHiddenConfigs(settings.Sources, settings.PrivacySources);
        RowsPanel.Children.Clear();
        for (var i = 0; i < hidden.Count; i++)
        {
            var source = hidden[i];
            var hasPassword = !(settings.PrivacySources.TryGetValue(source.Id, out var record) &&
                                PrivacyPasswordHasher.IsPasswordless(record));

            // 行外框对齐 macOS PrivateHiddenListCard.row()：SurfaceHover 底、
            // 控件圆角、内边距；行间用 Margin 分隔（不再是通栏分隔线）。
            var outer = new Border
            {
                Background = (Brush)FindResource("SurfaceHoverBrush"),
                CornerRadius = (CornerRadius)FindResource("TokenRadiusControl"),
                Padding = new Thickness(12, 9, 8, 9),
                Margin = new Thickness(0, i == 0 ? 0 : 8, 0, 0),
            };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            // 第 0 列：整行「进入」按钮（对齐 macOS 行主按钮），内容 = 源图标 + 名称 + 锁标。
            var enter = new Button
            {
                Style = (Style)FindResource("PopupRowButton"),
                Padding = new Thickness(0),
                Tag = source.Id,
            };
            var enterContent = new Grid();
            enterContent.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            enterContent.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            enterContent.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var icon = new Image
            {
                Source = SourceIcons.PackImage(source.Kind),
                Width = 24,
                Height = 24,
                VerticalAlignment = VerticalAlignment.Center,
            };
            Grid.SetColumn(icon, 0);
            enterContent.Children.Add(icon);

            var name = new TextBlock
            {
                Text = source.Name,
                FontSize = 14,
                FontWeight = FontWeights.SemiBold,
                Foreground = (Brush)FindResource("TextBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(10, 0, 0, 0),
            };
            Grid.SetColumn(name, 1);
            enterContent.Children.Add(name);

            // 锁标对应 macOS lock.fill / lock.open：颜色深浅区分有无密码，
            // 悬停提示口径与 macOS 一致。
            var lockGlyph = new TextBlock
            {
                Text = CloudCatalog.LockGlyph,
                FontFamily = (FontFamily)FindResource("IconFont"),
                FontSize = 11.5,
                Foreground = (Brush)FindResource(hasPassword ? "MutedBrush" : "FaintBrush"),
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(8, 0, 2, 0),
                ToolTip = hasPassword ? "需要隐私密码" : "免密直进",
            };
            Grid.SetColumn(lockGlyph, 2);
            enterContent.Children.Add(lockGlyph);

            enter.Content = enterContent;
            enter.Click += OnEnterRowClick;
            Grid.SetColumn(enter, 0);
            grid.Children.Add(enter);

            var manage = new Button
            {
                Content = "管理",
                Style = (Style)FindResource("GhostButton"),
                Tag = source.Id,
                Margin = new Thickness(8, 0, 0, 0),
                VerticalAlignment = VerticalAlignment.Center,
            };
            manage.Click += OnManageRowClick;
            Grid.SetColumn(manage, 1);
            grid.Children.Add(manage);

            outer.Child = grid;
            RowsPanel.Children.Add(outer);
        }
        SetStatus(string.Empty, error: false);
    }

    private void SetStatus(string text, bool error)
    {
        StatusText.Text = text;
        StatusText.Foreground = (Brush)FindResource(error ? "DangerBrush" : "MutedBrush");
        StatusText.Visibility = text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SetManageMessage(string text, bool error)
    {
        ManageMessageText.Text = text;
        ManageMessageText.Foreground = (Brush)FindResource(error ? "DangerBrush" : "FaintBrush");
        ManageMessageText.Visibility = text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SetListButtonsEnabled(bool enabled)
    {
        foreach (var button in RowsPanel.Children.OfType<Border>()
                     .Select(b => b.Child).OfType<Grid>()
                     .SelectMany(g => g.Children.OfType<Button>()))
        {
            button.IsEnabled = enabled;
        }
    }

    private static PrivacySourceRecord? LatestRecord(string id)
    {
        var map = AppServices.Instance.Settings.PrivacySources;
        return map.TryGetValue(id, out var record) ? record : null;
    }

    private Task<bool> VerifySourcePasswordAsync(string sourceId, string title)
    {
        // ShowDialog 在 UI 线程模态运行（自带消息循环）；每次提交的 PBKDF2 哈希经 Task.Run 放到后台线程。
        return Task.FromResult(PrivatePasswordDialog.Verify(
            this, title,
            password => Task.Run(() =>
            {
                var latest = LatestRecord(sourceId);
                return PrivacyPasswordHasher.Verify(latest, password);
            })));
    }

    private async void OnEnterRowClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy || sender is not Button { Tag: string id }) return;

        var services = AppServices.Instance;
        if (!services.IsPrivateSource(id) || services.Settings.Sources.All(s => s.Id != id))
        {
            services.NotifyPrivacyVisibilityChanged();
            RenderListRows();
            if (PrivacySourceRules.LiveHiddenConfigs(services.Settings.Sources, services.Settings.PrivacySources).Count == 0)
            {
                Close();
            }
            return;
        }

        _flowBusy = true;
        SetListButtonsEnabled(false);
        try
        {
            var record = LatestRecord(id);
            if (record is null)
            {
                services.NotifyPrivacyVisibilityChanged();
                RenderListRows();
                return;
            }

            // 每次进入都按最新记录决定是否弹密码框；只有显式合法的免密记录才跳过。
            if (!PrivacyPasswordHasher.IsPasswordless(record))
            {
                var passed = await VerifySourcePasswordAsync(id, "输入隐私密码");
                if (!passed) return;
            }

            SetStatus("正在连接，请稍候…", error: false);
            var mount = await services.MountSingleSourceAsync(id);
            if (mount.Enterable)
            {
                UnlockedSourceId = id;
                _unlockedClose = true;
                Close();
                return;
            }

            // 挂载失败且无可用离线索引：留在隐藏列表显示不含敏感信息的错误，可重试。
            SetStatus(mount.Error ?? "无法连接该服务器，请稍后重试。", error: true);
        }
        finally
        {
            _flowBusy = false;
            if (!_closed && UnlockedSourceId is null)
            {
                SetListButtonsEnabled(true);
            }
        }
    }

    private async void OnManageRowClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy || sender is not Button { Tag: string id }) return;
        var services = AppServices.Instance;
        if (!services.IsPrivateSource(id)) return;

        _flowBusy = true;
        SetListButtonsEnabled(false);
        try
        {
            var record = LatestRecord(id);
            if (record is null || !PrivacyPasswordHasher.IsPasswordless(record))
            {
                var passed = await VerifySourcePasswordAsync(id, "管理隐私设置需验证当前密码");
                if (!passed) return;
            }

            _manageSourceId = id;
            ManageTitleText.Text = services.Settings.Sources.FirstOrDefault(s => s.Id == id)?.Name
                                   ?? "管理隐私设置";
            RefreshManageStatus();
            NewPasswordBox.Clear();
            SetManageMessage(string.Empty, error: false);
            ListViewPanel.Visibility = Visibility.Collapsed;
            ManageViewPanel.Visibility = Visibility.Visible;
        }
        finally
        {
            _flowBusy = false;
            if (!_closed) SetListButtonsEnabled(true);
        }
    }

    private void RefreshManageStatus()
    {
        var record = _manageSourceId is null ? null : LatestRecord(_manageSourceId);
        var hasPassword = record is null || !PrivacyPasswordHasher.IsPasswordless(record);
        ManageStatusText.Text = hasPassword ? "当前状态：已设置隐私密码" : "当前状态：无隐私密码（选中免密直进）";
        ManageStatusText.Tag = hasPassword;
        SavePasswordButton.IsEnabled = NewPasswordBox.Password.Length > 0 && !_flowBusy;
    }

    private void OnNewPasswordChanged(object sender, RoutedEventArgs e)
    {
        if (SavePasswordButton is null) return;
        SavePasswordButton.IsEnabled = !_flowBusy && NewPasswordBox.Password.Length > 0;
    }

    private void ShowListView()
    {
        _manageSourceId = null;
        ManageViewPanel.Visibility = Visibility.Collapsed;
        ListViewPanel.Visibility = Visibility.Visible;
        var settings = AppServices.Instance.Settings;
        if (PrivacySourceRules.LiveHiddenConfigs(settings.Sources, settings.PrivacySources).Count == 0)
        {
            Close();
            return;
        }
        RenderListRows();
    }

    private bool TrySavePrivacyMap(Dictionary<string, PrivacySourceRecord> next, out string? error)
    {
        var settings = AppServices.Instance.Settings;
        var previous = settings.PrivacySources;
        settings.PrivacySources = next;
        try
        {
            if (settings.Save())
            {
                error = null;
                return true;
            }
            error = settings.LastSaveError ?? "保存设置失败";
        }
        catch (Exception ex)
        {
            error = ex.Message;
        }
        settings.PrivacySources = previous;
        return false;
    }

    private async void OnSavePasswordClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy || _manageSourceId is null) return;
        var id = _manageSourceId;
        var password = NewPasswordBox.Password;
        if (password.Length == 0) return; // 留空永不改原密码
        if (password.Length > PrivacyPasswordHasher.MaxPasswordLength)
        {
            SetManageMessage("隐私密码最长 256 个字符。", error: true);
            return;
        }

        _flowBusy = true;
        SetManageButtonsEnabled(false);
        SetManageMessage("正在保存…", error: false);
        try
        {
            var record = await Task.Run(() => PrivacyPasswordHasher.Create(password));
            var next = new Dictionary<string, PrivacySourceRecord>(AppServices.Instance.Settings.PrivacySources, StringComparer.Ordinal)
            {
                [id] = record,
            };
            if (!TrySavePrivacyMap(next, out var error))
            {
                SetManageMessage("保存失败：" + error, error: true);
                return;
            }

            NewPasswordBox.Clear();
            RefreshManageStatus();
            SetManageMessage("已保存新隐私密码。", error: false);
        }
        finally
        {
            _flowBusy = false;
            if (!_closed) SetManageButtonsEnabled(true);
        }
    }

    private async void OnClearPasswordClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy || _manageSourceId is null) return;
        var id = _manageSourceId;
        // ConfirmDialog 默认聚焦「取消」，回车不会误清密码。
        if (!ConfirmDialog.Ask(this, "清除隐私密码",
                "清除后这台服务器仍保持隐藏，但下次从隐私入口选中时将无需密码直接进入。确定清除吗？",
                "清除"))
        {
            return;
        }

        _flowBusy = true;
        SetManageButtonsEnabled(false);
        try
        {
            var next = new Dictionary<string, PrivacySourceRecord>(AppServices.Instance.Settings.PrivacySources, StringComparer.Ordinal)
            {
                [id] = PrivacyPasswordHasher.Passwordless(),
            };
            if (!TrySavePrivacyMap(next, out var error))
            {
                SetManageMessage("保存失败：" + error, error: true);
                return;
            }

            RefreshManageStatus();
            SetManageMessage("已清除隐私密码，下次选中免密直接进入。", error: false);
        }
        finally
        {
            _flowBusy = false;
            if (!_closed) SetManageButtonsEnabled(true);
        }
    }

    private async void OnUnhideClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy || _manageSourceId is null) return;
        var id = _manageSourceId;
        var services = AppServices.Instance;
        _flowBusy = true;
        SetManageButtonsEnabled(false);
        SetManageMessage("正在取消隐藏…", error: false);
        try
        {
            var next = new Dictionary<string, PrivacySourceRecord>(services.Settings.PrivacySources, StringComparer.Ordinal);
            next.Remove(id);
            if (!TrySavePrivacyMap(next, out var error))
            {
                SetManageMessage("保存失败：" + error, error: true);
                return;
            }

            services.RemoveUnlockedPrivate(id);
            // 删除隐私记录后增量挂载进当前主 hub，不触发全量 hub 重建、不建隐私会话。
            await services.MountSingleSourceAsync(id);
            services.NotifyPrivacyVisibilityChanged();
            (Owner as MainWindow)?.RefreshSourceStatus();

            _manageSourceId = null;
            ManageViewPanel.Visibility = Visibility.Collapsed;
            ListViewPanel.Visibility = Visibility.Visible;
            var remaining = PrivacySourceRules.LiveHiddenConfigs(services.Settings.Sources, services.Settings.PrivacySources);
            if (remaining.Count == 0)
            {
                Close(); // 取消最后一台隐藏源后自动关闭空列表
                return;
            }
            RenderListRows();
        }
        finally
        {
            _flowBusy = false;
            if (!_closed)
            {
                SetListButtonsEnabled(true);
                SetManageButtonsEnabled(true);
            }
        }
    }

    private void SetManageButtonsEnabled(bool enabled)
    {
        SavePasswordButton.IsEnabled = enabled && NewPasswordBox.Password.Length > 0;
        ClearPasswordButton.IsEnabled = enabled;
        UnhideButton.IsEnabled = enabled;
    }

    private void OnManageBackClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy) return;
        ShowListView();
    }

    private void OnCloseClick(object sender, RoutedEventArgs e)
    {
        if (_flowBusy)
        {
            e.Handled = true;
            return;
        }
        Close();
    }
}
