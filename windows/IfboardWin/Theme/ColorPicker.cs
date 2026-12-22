using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Shapes;

namespace IfboardWin.Theme;

/// <summary>「自己调」：左边一块选鲜艳和明暗，下面一条选颜色，也能直接填色号</summary>
public sealed class ColorPicker : StackPanel
{
    private const double BoxWidth = 300, BoxHeight = 130, BarHeight = 16;

    private readonly SolidColorBrush _hueFill = new();
    private readonly Ellipse _boxThumb = Thumb();
    private readonly Ellipse _hueThumb = Thumb();
    private readonly TextBox _hex;
    private double _h, _s, _v;
    private bool _syncing;

    public event Action<Color>? ColorChanged;
    /// <summary>松手或填完色号，可以保存了</summary>
    public event Action? Committed;

    public ColorPicker(Color start)
    {
        HorizontalAlignment = HorizontalAlignment.Left;
        (_h, _s, _v) = ToHsv(start);

        var box = new Grid { Width = BoxWidth, Height = BoxHeight, Cursor = Cursors.Cross, Focusable = true };
        box.Children.Add(Layer(_hueFill));
        box.Children.Add(Layer(new LinearGradientBrush(Colors.White, Color.FromArgb(0, 255, 255, 255), 0)));
        box.Children.Add(Layer(new LinearGradientBrush(Color.FromArgb(0, 0, 0, 0), Colors.Black, 90)));
        box.Children.Add(Overlay(_boxThumb));
        AutomationProperties.SetName(box, "鲜艳和明暗");
        Drag(box, p =>
        {
            _s = Math.Clamp(p.X / BoxWidth, 0, 1);
            _v = 1 - Math.Clamp(p.Y / BoxHeight, 0, 1);
        });
        Keys(box, (dx, dy) => { _s = Math.Clamp(_s + dx * 0.02, 0, 1); _v = Math.Clamp(_v - dy * 0.02, 0, 1); });

        var stops = new GradientStopCollection();
        for (var i = 0; i <= 6; i++) stops.Add(new GradientStop(FromHsv(i * 60 % 360, 1, 1), i / 6d));
        var hue = new Grid { Width = BoxWidth, Height = BarHeight, Margin = new Thickness(0, 12, 0, 12), Cursor = Cursors.Hand, Focusable = true };
        hue.Children.Add(new Border { CornerRadius = new CornerRadius(BarHeight / 2), Background = new LinearGradientBrush(stops, 0) });
        hue.Children.Add(Overlay(_hueThumb));
        AutomationProperties.SetName(hue, "颜色");
        Drag(hue, p => _h = Math.Clamp(p.X / BoxWidth, 0, 0.9999) * 360);
        Keys(hue, (dx, _) => _h = Math.Clamp(_h + dx * 4, 0, 359.9));

        _hex = new TextBox { Width = 110, HorizontalAlignment = HorizontalAlignment.Left, MaxLength = 7 };
        _hex.SetResourceReference(StyleProperty, "WarmTextBoxStyle");
        AutomationProperties.SetName(_hex, "色号");
        _hex.TextChanged += (_, _) =>
        {
            if (_syncing || Accent.TryParse(_hex.Text) is not { } c) return;
            (_h, _s, _v) = ToHsv(c);
            Show(updateHex: false);
            ColorChanged?.Invoke(c);
            Committed?.Invoke();
        };

        Children.Add(box);
        Children.Add(hue);
        Children.Add(_hex);
        Show(updateHex: true);
    }

    private static Border Layer(Brush fill) => new() { CornerRadius = new CornerRadius(12), Background = fill };

    private static Canvas Overlay(UIElement thumb)
    {
        var c = new Canvas { IsHitTestVisible = false };
        c.Children.Add(thumb);
        return c;
    }

    private static Ellipse Thumb() => new() { Width = 18, Height = 18, Stroke = Brushes.White, StrokeThickness = 3 };

    private void Drag(FrameworkElement area, Action<Point> move)
    {
        void Update(MouseEventArgs e)
        {
            move(e.GetPosition(area));
            Raise();
        }
        area.MouseLeftButtonDown += (_, e) => { area.Focus(); area.CaptureMouse(); Update(e); e.Handled = true; };
        area.MouseMove += (_, e) => { if (area.IsMouseCaptured) Update(e); };
        area.MouseLeftButtonUp += (_, _) => area.ReleaseMouseCapture();
        area.LostMouseCapture += (_, _) => Committed?.Invoke();
    }

    private void Keys(UIElement area, Action<int, int> move) => area.KeyDown += (_, e) =>
    {
        var (dx, dy) = e.Key switch { Key.Left => (-1, 0), Key.Right => (1, 0), Key.Up => (0, -1), Key.Down => (0, 1), _ => (0, 0) };
        if (dx == 0 && dy == 0) return;
        move(dx, dy);
        Raise();
        Committed?.Invoke();
        e.Handled = true;
    };

    private void Raise()
    {
        Show(updateHex: true);
        ColorChanged?.Invoke(FromHsv(_h, _s, _v));
    }

    private void Show(bool updateHex)
    {
        var color = FromHsv(_h, _s, _v);
        _hueFill.Color = FromHsv(_h, 1, 1);
        _boxThumb.Fill = new SolidColorBrush(color);
        _hueThumb.Fill = new SolidColorBrush(_hueFill.Color);
        Canvas.SetLeft(_boxThumb, _s * BoxWidth - 9);
        Canvas.SetTop(_boxThumb, (1 - _v) * BoxHeight - 9);
        Canvas.SetLeft(_hueThumb, _h / 360 * BoxWidth - 9);
        Canvas.SetTop(_hueThumb, BarHeight / 2 - 9);
        if (!updateHex) return;
        _syncing = true;
        _hex.Text = Accent.Hex(color);
        _syncing = false;
    }

    internal static (double H, double S, double V) ToHsv(Color c)
    {
        double r = c.R / 255d, g = c.G / 255d, b = c.B / 255d;
        var max = Math.Max(r, Math.Max(g, b));
        var d = max - Math.Min(r, Math.Min(g, b));
        var h = d == 0 ? 0 : max == r ? (g - b) / d % 6 : max == g ? (b - r) / d + 2 : (r - g) / d + 4;
        return ((h * 60 + 360) % 360, max == 0 ? 0 : d / max, max);
    }

    internal static Color FromHsv(double h, double s, double v)
    {
        double F(double n)
        {
            var k = (n + h / 60) % 6;
            return v - v * s * Math.Max(0, Math.Min(Math.Min(k, 4 - k), 1));
        }
        return Color.FromRgb((byte)Math.Round(F(5) * 255), (byte)Math.Round(F(3) * 255), (byte)Math.Round(F(1) * 255));
    }
}
