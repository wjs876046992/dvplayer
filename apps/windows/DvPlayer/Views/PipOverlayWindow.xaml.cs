using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using DvPlayer.Services;

namespace DvPlayer.Views;

/// <summary>
/// 画中画悬浮窗的浮层（见 <c>PipOverlayWindow.xaml</c>）：跟着视频层的矩形走，
/// 右上角置顶 / 恢复到大窗 / 关闭按钮，其余地方按下拖动。
///
/// 拖动交给窗口服务器：往视频层的 HWND 发「按下标题栏」消息（HTCAPTION），
/// 系统原生移动拖拽接管——和拖标题栏同一条路径，鼠标多快都不掉队；视频层
/// 是本体，浮层跟着它的位置走（反过来浮层领跑会让视频慢半拍）。
/// </summary>
public partial class PipOverlayWindow : Window
{
    /// <summary>跟踪的视频层窗口：拖动消息发给它的 HWND。</summary>
    public Window? Surface { get; set; }

    /// <summary>置顶按钮被点：播放窗切视频层的置顶状态。</summary>
    public event EventHandler? PinToggled;

    /// <summary>恢复到大窗按钮被点：播放窗收画中画，主窗回前台，播放继续。</summary>
    public event EventHandler? RestoreRequested;

    /// <summary>关闭按钮被点：播放窗真正停止播放（和主窗关闭同一会话出口）。</summary>
    public event EventHandler? StopRequested;

    /// <summary>上一集 / 下一集被点：播放窗走选集跳转（和主窗同通道）。</summary>
    public event EventHandler? PrevEpisodeRequested;
    public event EventHandler? NextEpisodeRequested;

    /// <summary>播放 / 暂停被点：播放窗 TogglePause（和主窗同通道）。</summary>
    public event EventHandler? TogglePauseRequested;

    /// <summary>快进 / 快退被点：±10 秒，和主窗键盘 ←/→ 同口径。</summary>
    public event Action<double>? SeekDeltaRequested;

    public PipOverlayWindow()
    {
        InitializeComponent();
        SetPinned(true);
    }

    // —— 悬停控件行（切集 + 中央三钮）——

    private const string PlayGlyphData =
        "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z";
    private const string PauseGlyphData = "M5 3h5v18h-5z M14 3h5v18h-5z";

    /// <summary>剧集态（选集 > 1）才显左右切集钮；电影 / 单片隐藏。</summary>
    public void SetEpisodeControls(bool available)
    {
        var vis = available ? Visibility.Visible : Visibility.Collapsed;
        PrevEpisodeButton.Visibility = vis;
        NextEpisodeButton.Visibility = vis;
    }

    /// <summary>左上角标题：当前集标题（空 = 隐藏）。信息类常显。</summary>
    public void SetTitle(string? title)
    {
        var t = title?.Trim() ?? "";
        TitleText.Text = t;
        TitleBadge.Visibility = t.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>播放 / 暂停字形随状态切换（和主窗 PlayPauseGlyph 同语义）。</summary>
    public void SetPaused(bool paused)
    {
        PlayPausePipGlyph.Data = Geometry.Parse(paused ? PlayGlyphData : PauseGlyphData);
    }

    private void OnPrevEpisodeClick(object sender, RoutedEventArgs e) =>
        PrevEpisodeRequested?.Invoke(this, EventArgs.Empty);

    private void OnNextEpisodeClick(object sender, RoutedEventArgs e) =>
        NextEpisodeRequested?.Invoke(this, EventArgs.Empty);

    private void OnPlayPausePipClick(object sender, RoutedEventArgs e) =>
        TogglePauseRequested?.Invoke(this, EventArgs.Empty);

    private void OnRewindClick(object sender, RoutedEventArgs e) => SeekDeltaRequested?.Invoke(-10);

    private void OnForwardClick(object sender, RoutedEventArgs e) => SeekDeltaRequested?.Invoke(10);

    /// <summary>自检缝：合成输入到不了 WPF 点击链时，直接走按钮 Click 同一条入口
    /// 验证通道接线（和 ShowHoverForShot 同一思路）。</summary>
    internal void TapForShot(string which)
    {
        switch (which)
        {
            case "prev":
                OnPrevEpisodeClick(this, new RoutedEventArgs());
                break;
            case "next":
                OnNextEpisodeClick(this, new RoutedEventArgs());
                break;
            case "play":
                OnPlayPausePipClick(this, new RoutedEventArgs());
                break;
            case "rewind":
                OnRewindClick(this, new RoutedEventArgs());
                break;
            case "forward":
                OnForwardClick(this, new RoutedEventArgs());
                break;
            case "restore":
                OnRestoreClick(this, new RoutedEventArgs());
                break;
            case "stop":
                OnCloseClick(this, new RoutedEventArgs());
                break;
        }
    }

    private const int WM_NCLBUTTONDOWN = 0x00A1;
    private const int HTCAPTION = 2;

    /// <summary>置顶态的按钮外观：置顶 = 主色，取消 = 白色（和主窗图钉同一口径）。</summary>
    public void SetPinned(bool pinned)
    {
        PinGlyph.Foreground = pinned
            ? (Brush)(TryFindResource("AccentBrush") ?? new SolidColorBrush(Color.FromArgb(0xF2, 0xFF, 0xFF, 0xFF)))
            : new SolidColorBrush(Color.FromArgb(0xF2, 0xFF, 0xFF, 0xFF));
        PinButton.ToolTip = pinned ? "取消置顶" : "置顶";
    }

    private void OnDragBegin(object sender, MouseButtonEventArgs e)
    {
        // DragMove 那套要求按钮在按下状态；这里直接发原生消息，
        // 按钮自己的点击不冒泡到这（ButtonBase 把 MouseLeftButtonDown 吃掉）。
        if (e.ButtonState != MouseButtonState.Pressed)
        {
            return;
        }

        var surface = Surface;
        if (surface is null)
        {
            return;
        }

        var hwnd = new WindowInteropHelper(surface).Handle;
        if (hwnd == IntPtr.Zero)
        {
            return;
        }

        PostMessage(hwnd, WM_NCLBUTTONDOWN, new IntPtr(HTCAPTION), IntPtr.Zero);
        e.Handled = true;
    }

    private void OnPinClick(object sender, RoutedEventArgs e) => PinToggled?.Invoke(this, EventArgs.Empty);

    private void OnRestoreClick(object sender, RoutedEventArgs e) => RestoreRequested?.Invoke(this, EventArgs.Empty);

    private void OnCloseClick(object sender, RoutedEventArgs e) => StopRequested?.Invoke(this, EventArgs.Empty);

    // —— 悬停淡入 / 淡出 ——

    /// 按钮组 + 进度条淡入淡出时长：悬停 affordance，要快得跟手
    /// （和 macOS 悬浮窗同节奏）。
    private static readonly Duration ButtonFadeDuration = TimeSpan.FromMilliseconds(160);

    private void OnOverlayMouseEnter(object sender, MouseEventArgs e)
    {
        Trace.Write("pip overlay enter");
        SetHoverShown(true);
    }

    private void OnOverlayMouseLeave(object sender, MouseEventArgs e)
    {
        Trace.Write("pip overlay leave");
        SetHoverShown(false);
    }

    /// <summary>自检兜底入口：直接走 MouseEnter 同一条路径显示悬停态。</summary>
    internal void ShowHoverForShot() => SetHoverShown(true);

    /// <summary>自检兜底入口：直接走 MouseLeave 同一条路径收起悬停态。</summary>
    internal void HideHoverForShot() => SetHoverShown(false);

    /// <summary>自检缝：把浮层 WPF 树渲染成 PNG（锁屏下也能用，与
    /// ShowHoverForShot 同一思路）。视频区是原生子窗口拍不到，垫黑底——
    /// 悬停控件行形态取证用。</summary>
    internal void CaptureForShot(string path) => UiCapture.Save(this, path, flattenOnBlack: true);

    /// <summary>悬停显示 / 隐藏按钮组和进度条：悬浮窗常态是纯画面，控件
    /// 只在需要时出现。隐藏时连命中一起关，否则看不见的控件还会吃点击
    /// （macOS 那边用 isHidden 同一个口径）。</summary>
    private void SetHoverShown(bool shown)
    {
        Trace.Write($"pip hover shown={shown}");
        foreach (var panel in new UIElement[] { ButtonPanel, ControlPanel, ProgressPanel })
        {
            panel.IsHitTestVisible = shown;
            var fade = new DoubleAnimation(shown ? 1.0 : 0.0, ButtonFadeDuration)
            {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
            };
            panel.BeginAnimation(Panel.OpacityProperty, fade);
        }
    }

    // —— 进度条（iina 口径）——

    /// <summary>点 / 拖进度条跳转：ratio 0...1。</summary>
    public event Action<double>? SeekRequested;

    /// <summary>主窗收到 time-pos 时同步进度（主窗收起后进度只看浮层）。</summary>
    public void SetProgress(double position, double duration)
    {
        var ratio = duration > 0 ? Math.Clamp(position / duration, 0, 1) : 0;
        ProgressTime.Text = Clock(position);
        ProgressRemaining.Text = "-" + Clock(Math.Max(duration - position, 0));
        ProgressFill.Width = Math.Max(0, ProgressTrack.ActualWidth * ratio);
    }

    private static string Clock(double seconds)
    {
        var total = (int)Math.Round(seconds);
        return $"{total / 60}:{total % 60:00}";
    }

    private void OnProgressSeek(object sender, MouseButtonEventArgs e)
    {
        if (e.ButtonState != MouseButtonState.Pressed)
        {
            return;
        }
        SeekFrom(e);
    }

    private void OnProgressSeekDrag(object sender, MouseEventArgs e)
    {
        if (e.LeftButton != MouseButtonState.Pressed)
        {
            return;
        }
        SeekFrom(e);
    }

    private void SeekFrom(MouseEventArgs e)
    {
        var width = ProgressTrack.ActualWidth;
        if (width <= 0)
        {
            return;
        }
        var ratio = Math.Clamp(e.GetPosition(ProgressTrack).X / width, 0, 1);
        // 吃掉事件：别冒泡到根 Grid 的拖动逻辑（点进度条不是拖窗）。
        e.Handled = true;
        SeekRequested?.Invoke(ratio);
    }

    [DllImport("user32.dll")]
    private static extern bool PostMessage(IntPtr hWnd, int msg, IntPtr wParam, IntPtr lParam);
}
