using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Animation;

namespace IfboardWin.Theme;

/// <summary>弹簧曲线，参数和安卓版一样（阻尼 0.6、刚度 800）：到位时带一点点回弹</summary>
public sealed class SpringEase : EasingFunctionBase
{
    private const double Damping = 0.6;
    private static readonly double Omega = Math.Sqrt(800);

    /// <summary>偏差小于 0.5% 就算停住，约 0.33 秒</summary>
    public static readonly TimeSpan Duration =
        TimeSpan.FromSeconds(Math.Log(200 / Math.Sqrt(1 - Damping * Damping)) / (Damping * Omega));

    public SpringEase() => EasingMode = EasingMode.EaseIn; // 曲线本身就是完整的，不要再反过来

    protected override double EaseInCore(double p)
    {
        if (p >= 1) return 1;
        var t = p * Duration.TotalSeconds;
        var damped = Omega * Math.Sqrt(1 - Damping * Damping);
        var decay = Damping * Omega;
        return 1 - Math.Exp(-decay * t) * (Math.Cos(damped * t) + decay / damped * Math.Sin(damped * t));
    }

    protected override Freezable CreateInstanceCore() => new SpringEase();
}

public static class Motion
{
    /// <summary>系统里关了动画效果就都不放</summary>
    public static bool Enabled => SystemParameters.ClientAreaAnimation;

    /// <summary>刚选中的小东西弹一下</summary>
    public static void Pop(FrameworkElement view, double from = 0.8)
    {
        if (!Enabled) return;
        var scale = new ScaleTransform(1, 1);
        view.RenderTransformOrigin = new Point(0.5, 0.5);
        view.RenderTransform = scale;
        var anim = new DoubleAnimation(from, 1, SpringEase.Duration) { EasingFunction = new SpringEase() };
        scale.BeginAnimation(ScaleTransform.ScaleXProperty, anim);
        scale.BeginAnimation(ScaleTransform.ScaleYProperty, anim);
    }

    /// <summary>翻页：新页面从右边 40 滑进来并淡入，320 毫秒，和安卓版一样</summary>
    public static void EnterPage(FrameworkElement page)
    {
        if (!Enabled)
        {
            page.BeginAnimation(UIElement.OpacityProperty, null);
            page.RenderTransform = null;
            return;
        }
        var shift = new TranslateTransform();
        page.RenderTransform = shift;
        shift.BeginAnimation(TranslateTransform.XProperty, new DoubleAnimation(40, 0, TimeSpan.FromMilliseconds(320))
        {
            EasingFunction = new QuinticEase { EasingMode = EasingMode.EaseOut }
        });
        page.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(180)));
    }
}
