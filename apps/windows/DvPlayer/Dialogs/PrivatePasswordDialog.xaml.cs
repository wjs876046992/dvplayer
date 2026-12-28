using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using DvPlayer.Controls;

namespace DvPlayer.Dialogs;

/// <summary>隐私密码输入框：密码错误留在原窗内联提示并支持重试，关闭返回是否验证通过。</summary>
public partial class PrivatePasswordDialog : Window
{
    private Func<string, Task<bool>>? _verifyAsync;
    private bool _busy;
    private bool _allowClose;
    private bool _closed;

    public PrivatePasswordDialog()
    {
        InitializeComponent();
        Closed += (_, _) => _closed = true;
    }

    /// <summary>模态验证。每次提交由回调读取最新记录并在后台验哈希；通过返回 true，取消返回 false。</summary>
    public static bool Verify(Window? owner, string title, Func<string, Task<bool>> verifyAsync)
    {
        var dialog = new PrivatePasswordDialog
        {
            TitleText = { Text = title },
            _verifyAsync = verifyAsync,
        };
        if (owner is not null && !ReferenceEquals(owner, dialog))
        {
            dialog.Owner = owner;
        }

        dialog.Loaded += (_, _) =>
        {
            dialog.PasswordInput.Focus();
        };
        dialog.Closing += dialog.OnClosingGuard;
        return dialog.ShowDialog() == true;
    }

    private void OnClosingGuard(object? sender, CancelEventArgs e)
    {
        if (_busy && !_allowClose)
        {
            e.Cancel = true;
        }
    }

    private void OnPasswordChanged(object sender, RoutedEventArgs e)
    {
        if (!_busy && SubmitButton is not null)
        {
            SubmitButton.IsEnabled = PasswordInput.Password.Length > 0;
        }
    }

    private async void OnSubmitClick(object sender, RoutedEventArgs e)
    {
        if (_busy || _verifyAsync is null || _closed)
        {
            return;
        }

        var password = PasswordInput.Password;
        _busy = true;
        SubmitButton.IsEnabled = false;
        CancelButton.IsEnabled = false;
        ErrorText.Visibility = Visibility.Collapsed;

        var ok = false;
        try
        {
            ok = await _verifyAsync(password);
        }
        catch (Exception)
        {
            // 哈希或存储读取异常一律按校验失败处理，绝不放行。
            ok = false;
        }

        if (_closed)
        {
            return;
        }
        if (ok)
        {
            PasswordInput.Clear();
            _allowClose = true;
            _busy = false;
            DialogResult = true;
            return;
        }

        _busy = false;
        CancelButton.IsEnabled = true;
        SubmitButton.IsEnabled = false;
        ErrorText.Text = "密码错误，请重试。";
        ErrorText.Visibility = Visibility.Visible;
        PasswordInput.Clear();
        PasswordInput.Focus();
    }

    private void OnCancelClick(object sender, RoutedEventArgs e)
    {
        if (_busy)
        {
            e.Handled = true;
            return;
        }
        DialogResult = false;
    }

    private void OnWindowMouseDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ChangedButton != MouseButton.Left)
        {
            return;
        }

        if (e.OriginalSource is DependencyObject source &&
            (InsideButton(source) || InsideInput(source)))
        {
            return;
        }

        try
        {
            DragMove();
        }
        catch (InvalidOperationException)
        {
            // 快速点击时鼠标已经抬起，忽略。
        }
    }

    private static bool InsideButton(DependencyObject? node)
    {
        while (node is not null)
        {
            if (node is ButtonBase)
            {
                return true;
            }
            node = VisualTreeHelper.GetParent(node);
        }
        return false;
    }

    private static bool InsideInput(DependencyObject? node)
    {
        while (node is not null)
        {
            if (node is TextBoxBase or PasswordBox or SecretBox or ToggleButton)
            {
                return true;
            }
            node = VisualTreeHelper.GetParent(node);
        }
        return false;
    }
}
