namespace DvPlayer.Services;

/// <summary>测试工程不链接 WPF / 播放器外壳，给 AppSettings 提供无副作用的日志桩。</summary>
internal static class Trace
{
    public static void Write(string line)
    {
    }
}
