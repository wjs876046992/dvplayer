using System.Windows;

namespace DvPlayer.Dialogs;

/// <summary>
/// 弹窗「遮罩化」：原先弹窗是卡片尺寸的小窗，浮在页面上没有遮罩，
/// 页面原样透出来显得脏。现在弹窗窗口撑到与 owner 同尺寸，根 Grid 里
/// 铺一层半透明黑遮罩（XAML 里的 <c>ScrimRoot</c>），卡片居中浮在上面。
///
/// 弹窗本身是 ShowDialog 模态的，owner 已被禁用，遮罩只负责视觉隔离，
/// 不承接点击。owner 为 null 时（合成截图自检路径）隐藏遮罩、窗口保持
/// 卡片尺寸。
/// </summary>
public static class DialogScrim
{
    /// <summary>对话框构造时调用：加载后把窗口撑到 owner 尺寸；owner 缺失则收起遮罩。</summary>
    public static void FitToOwnerOnLoad(Window dialog)
    {
        dialog.Loaded += (_, _) =>
        {
            var owner = dialog.Owner;
            if (owner is null || !owner.IsLoaded)
            {
                if (dialog.FindName("ScrimRoot") is FrameworkElement scrim)
                {
                    scrim.Visibility = Visibility.Collapsed;
                }
                return;
            }
            dialog.SizeToContent = SizeToContent.Manual;
            dialog.WindowStartupLocation = WindowStartupLocation.Manual;
            dialog.Left = owner.Left;
            dialog.Top = owner.Top;
            dialog.Width = owner.Width;
            dialog.Height = owner.Height;
        };
    }
}